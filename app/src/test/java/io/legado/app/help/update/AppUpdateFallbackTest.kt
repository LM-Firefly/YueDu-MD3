package io.legado.app.help.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateFallbackTest {

    private val atomXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom">
          <title>Release notes from YueDu-MD3</title>
          <entry>
            <id>tag:github.com,2008:Repository/1/3.26.33</id>
            <updated>2026-12-03T06:55:41Z</updated>
            <link rel="alternate" type="text/html" href="https://github.com/LM-Firefly/YueDu-MD3/releases/tag/3.26.33"/>
            <title>Release 3.26.33</title>
            <content type="html">&lt;p&gt;fix(tts) &amp;amp; more&lt;/p&gt;</content>
          </entry>
          <entry>
            <id>tag:github.com,2008:Repository/1/3.26.33-beta.2</id>
            <updated>2026-12-01T00:00:00Z</updated>
            <link rel="alternate" type="text/html" href="https://github.com/LM-Firefly/YueDu-MD3/releases/tag/3.26.33-beta.2"/>
            <title>Pre-release 3.26.33-beta.2</title>
            <content type="html">&lt;p&gt;beta&lt;/p&gt;</content>
          </entry>
          <entry>
            <title>缺少 link 与 updated 的脏条目</title>
          </entry>
        </feed>
    """.trimIndent()

    @Test
    fun `atom 条目按序解析并还原转义内容`() {
        val entries = parseAtomEntries(atomXml)

        assertEquals(listOf("3.26.33", "3.26.33-beta.2"), entries.map { it.tag })
        // 只做一次 XML 还原：&amp;amp; → &amp;，剩余 HTML 实体由 Markwon 渲染时解码
        assertEquals("<p>fix(tts) &amp; more</p>", entries[0].note)
        assertEquals("2026-12-03T06:55:41Z", entries[0].updatedAt)
    }

    @Test
    fun `atom 空 feed 返回空列表`() {
        assertTrue(parseAtomEntries("<feed></feed>").isEmpty())
    }

    private val expandedAssetsHtml = """
        <div class="Box-body">
          <a href="/LM-Firefly/YueDu-MD3/releases/download/3.26.33/mapping-core.txt" rel="nofollow">mapping-core.txt</a>
          <a href="/LM-Firefly/YueDu-MD3/releases/download/3.26.33/YueDu.MD3-3.26.33-core-arm64-v8a.apk" rel="nofollow">core-arm64</a>
          <a href="/LM-Firefly/YueDu-MD3/releases/download/3.26.33/YueDu.MD3-3.26.33-comic-arm64-v8a.apk" rel="nofollow">comic-arm64</a>
          <a href="/LM-Firefly/YueDu-MD3/releases/download/3.26.33/YueDu.MD3-3.26.33-core-universal.apk" rel="nofollow">core-universal</a>
          <a href="/LM-Firefly/YueDu-MD3/archive/refs/tags/3.26.33.zip" rel="nofollow">Source code</a>
        </div>
    """.trimIndent()

    @Test
    fun `expanded_assets 只保留 APK 并合成可筛选资产`() {
        val assets = parseExpandedAssets(expandedAssetsHtml, "3.26.33", "2026-12-03T06:55:41Z")

        assertEquals(
            listOf(
                "YueDu.MD3-3.26.33-core-arm64-v8a.apk",
                "YueDu.MD3-3.26.33-comic-arm64-v8a.apk",
                "YueDu.MD3-3.26.33-core-universal.apk"
            ),
            assets.map { it.name }
        )
        assertTrue(assets.all { it.isValid })
        assertEquals(
            "https://github.com/LM-Firefly/YueDu-MD3/releases/download/3.26.33/YueDu.MD3-3.26.33-core-arm64-v8a.apk",
            assets[0].apkUrl
        )

        // 合成资产能走既有 ABI/产品筛选：arm64 设备上的 core 包只命中 core-arm64
        val selected = selectCompatibleAssets(
            assets,
            supportedAbis = listOf("arm64-v8a"),
            product = AppProduct.CORE
        )
        assertEquals(listOf("YueDu.MD3-3.26.33-core-arm64-v8a.apk"), selected.map { it.name })
    }

    @Test
    fun `expanded_assets 重复链接去重且空片段返回空`() {
        val doubled = expandedAssetsHtml + expandedAssetsHtml
        assertEquals(3, parseExpandedAssets(doubled, "3.26.33", "2026-12-03T06:55:41Z").size)
        assertTrue(parseExpandedAssets("<div></div>", "3.26.33", "2026-12-03T06:55:41Z").isEmpty())
    }
}
