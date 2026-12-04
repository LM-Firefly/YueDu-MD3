package io.legado.app.help.update

import io.legado.app.help.http.newCallResponse
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.http.text
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 免 GitHub API 配额的更新回落，集中在新文件里，减小与上游的合并面。
 *
 * 两条数据源都由 github.com / 静态分支直接提供，不占 api.github.com 的 60 次/小时配额：
 * - releases.json：CI 发布到 update-manifests 分支的完整列表（含资产）， beta/ALL 渠道优先消费，beta.json 缺失时不再被迫走 API。
 * - releases.atom + expanded_assets：API 限流（403/429）后的兜底。
 *   atom 没有 prerelease 标志与资产列表，渠道靠本仓库 CI 的 `-beta.N` tag 约定推断，资产靠 expanded_assets 片段补齐。
 */
internal object AppUpdateFallback {
    private const val manifestTimeoutMillis = 5000L
    // atom + 资产并发合计 ≤8s，加上清单与 API 耗时仍在调用方 15s 总超时内。
    private const val atomTimeoutMillis = 4000L
    private const val assetsTimeoutMillis = 4000L
    suspend fun manifestReleaseList(repoPath: String, endpoint: AppUpdateEndpoint, variant: AppVariant): FallbackFeed? {
        val direct = githubManifestUrl(repoPath, "releases")
        for (address in endpoint.manifestUrls(repoPath, "releases")) {
            val body = fetchText(address, manifestTimeoutMillis) ?: continue
            val releases = GSON.fromJsonArray<GithubRelease>(body).getOrNull()
                ?.filter { it.assets.orEmpty().any { asset -> asset.isValid } }
                ?: continue
            val filtered = if (variant == AppVariant.BETA_RELEASE) {
                releases.filter { it.isPreRelease }
            } else {
                releases
            }
            // 清单拿到了但没有匹配渠道的发布：换镜像也是同一份内容，直接回落旧链路。
            if (filtered.isEmpty()) return null
            return FallbackFeed(filtered, address != direct)
        }
        return null
    }
    suspend fun atomReleaseFeed(repoPath: String, endpoint: AppUpdateEndpoint, variant: AppVariant): AppReleaseFeed? {
        val feed = atomRelease(repoPath, endpoint) { entries ->
            when (variant) {
                AppVariant.OFFICIAL -> entries.firstOrNull { !it.tag.contains("-beta.", ignoreCase = true) }
                AppVariant.BETA_RELEASE -> entries.firstOrNull { it.tag.contains("-beta.", ignoreCase = true) }
                AppVariant.ALL -> entries.firstOrNull()
                else -> null
            }
        } ?: return null
        val infos = feed.releases.flatMap { it.gitReleaseToAppReleaseInfo() }
        if (infos.isEmpty()) return null
        return AppReleaseFeed(infos, feed.viaMirror)
    }
    suspend fun atomReleaseByTag(repoPath: String, endpoint: AppUpdateEndpoint, tag: String): GithubRelease? =
        atomRelease(repoPath, endpoint) { entries -> entries.firstOrNull { it.tag == tag } }
            ?.releases?.firstOrNull()
    /** ghfast 不代理 .atom（实测 403），atom 只能直连 github.com； expanded_assets 直连失败后可走反代（实测可代理）。 */
    private suspend fun atomRelease(repoPath: String, endpoint: AppUpdateEndpoint, select: (List<AtomEntry>) -> AtomEntry?): FallbackFeed? {
        val body = fetchText("https://github.com/$repoPath/releases.atom", atomTimeoutMillis) ?: return null
        val entry = select(parseAtomEntries(body)) ?: return null
        val expanded = fetchExpandedAssets(repoPath, endpoint, entry.tag, entry.updatedAt) ?: return null
        val release = GithubRelease(
            assets = expanded.assets,
            body = entry.note,
            // atom 没有 prerelease 标志；本仓库 CI 的测试版 tag 固定带 -beta.N 后缀。
            isPreRelease = entry.tag.contains("-beta.", ignoreCase = true),
            tagName = entry.tag,
            name = null,
            createdAt = entry.updatedAt
        )
        return FallbackFeed(listOf(release), expanded.viaMirror)
    }
    private suspend fun fetchExpandedAssets(repoPath: String, endpoint: AppUpdateEndpoint, tag: String, createdAt: String): ExpandedAssets? = coroutineScope {
        val direct = "https://github.com/$repoPath/releases/expanded_assets/$tag"
        val addresses = if (endpoint == AppUpdateEndpoint.GITHUB) {
            listOf(direct)
        } else {
            listOf(direct, mirrorUrl(direct))
        }
        // 直连与反代并发取、按优先级采纳：直连成功走直连，直连挂起时反代已在跑，最坏耗时是单个超时而不是两条串行。
        val tasks = addresses.map { address ->
            async {
                val html = fetchText(address, assetsTimeoutMillis) ?: return@async null
                val assets = parseExpandedAssets(html, tag, createdAt)
                if (assets.isEmpty()) null else ExpandedAssets(assets, address != direct)
            }
        }
        tasks.firstNotNullOfOrNull { it.await() }
    }
    private suspend fun fetchText(address: String, timeoutMillis: Long): String? {
        return try {
            withTimeoutOrNull(timeoutMillis) {
                val response = okHttpClient.newCallResponse {
                    url(address)
                }
                response.use {
                    if (it.isSuccessful) it.body.text() else null
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }
    private data class ExpandedAssets(
        val assets: List<Asset>,
        val viaMirror: Boolean
    )
}

internal data class FallbackFeed(
    val releases: List<GithubRelease>,
    val viaMirror: Boolean
)

internal data class AppReleaseFeed(
    val releases: List<AppReleaseInfo>,
    val viaMirror: Boolean
)

internal data class AtomEntry(
    val tag: String,
    val note: String,
    val updatedAt: String
)

internal fun parseAtomEntries(xml: String): List<AtomEntry> {
    return Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
        .findAll(xml)
        .mapNotNull { match ->
            val block = match.groupValues[1]
            val tag = Regex("""<link[^>]*href="[^"]*/releases/tag/([^"]+)"""")
                .find(block)?.groupValues?.get(1) ?: return@mapNotNull null
            val updatedAt = Regex("<updated>([^<]*)</updated>")
                .find(block)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            if (updatedAt.isBlank()) return@mapNotNull null
            val rawNote = Regex("<content[^>]*>(.*?)</content>", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.get(1).orEmpty()
            AtomEntry(tag, unescapeAtomXml(rawNote), updatedAt)
        }
        .toList()
}

/** atom 的 content 只做一次 XML 还原；结果仍是 HTML（`&amp;amp;` → `&amp;`），剩余的 HTML 实体交给 Markwon HtmlPlugin 在渲染时解码。 */
private fun unescapeAtomXml(value: String): String = value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

/** expanded_assets 片段只有下载链接，没有资产 id/API 地址/上传时间；合成字段仅用于 ABI/产品筛选与下载，[createdAt] 沿用 atom 条目的更新时间，保证 [Asset.assetToAppReleaseInfo] 的 Instant.parse 可用。 */
internal fun parseExpandedAssets(html: String, tag: String, createdAt: String): List<Asset> {
    val marker = "/releases/download/$tag/"
    return Regex("""href="([^"]+)"""").findAll(html).map { it.groupValues[1] }.filter { it.contains(marker) && it.endsWith(".apk", ignoreCase = true) }.map { href ->
        val url = if (href.startsWith("http")) href else "https://github.com$href"
        Asset(
            apkUrl = url,
            contentType = "application/vnd.android.package-archive",
            createdAt = createdAt,
            downloadCount = 0,
            id = 0,
            name = url.substringAfterLast('/'),
            state = "uploaded",
            url = ""
        )
    }
    .distinctBy { it.name }
    .toList()
}
