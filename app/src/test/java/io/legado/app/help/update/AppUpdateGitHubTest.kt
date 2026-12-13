package io.legado.app.help.update

import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

class AppUpdateGitHubTest {

    @Test
    fun `primary rate limit reports reset time`() {
        val error = githubApiException(
            code = 403,
            headers = headers(
                "X-RateLimit-Remaining", "0",
                "X-RateLimit-Reset", "1783936049"
            ),
            body = "",
            zoneId = ZoneOffset.UTC
        )

        assertEquals(
            "GitHub API 请求额度已用完，请在 2026-07-13 09:47 后重试",
            error.message
        )
    }

    @Test
    fun `secondary rate limit honors retry after`() {
        val error = githubApiException(
            code = 429,
            headers = headers("Retry-After", "90"),
            body = ""
        )

        assertEquals("GitHub API 请求受限，请在 90 秒后重试", error.message)
    }

    @Test
    fun `other api errors preserve github message`() {
        val error = githubApiException(
            code = 500,
            headers = headers(),
            body = """{"message":"Internal Server Error"}"""
        )

        assertEquals("获取新版本出错(500): Internal Server Error", error.message)
    }

    @Test
    fun `版本号比较覆盖正式与测试渠道`() = with(AppUpdateGitHub) {
        assertEquals(1, "3.26.33".versionCompare("3.26.32"))
        assertEquals(-1, "3.26.32".versionCompare("3.26.33"))
        assertEquals(0, "3.26.33".versionCompare("3.26.33"))
        // 同版本号的 beta 低于正式版，beta 序号按数值比较
        assertEquals(-1, "3.26.33-beta.2".versionCompare("3.26.33"))
        assertEquals(1, "3.26.33-beta.10".versionCompare("3.26.33-beta.9"))
        // debug 后缀按预发布段处理：同版本号的 debug 包不提示"升级"到正式版
        assertEquals(-1, "3.26.33_debug".versionCompare("3.26.33"))
        assertEquals(1, "3.26.34_debug".versionCompare("3.26.33"))
    }

    private fun headers(vararg namesAndValues: String): Headers {
        return Headers.Builder().apply {
            namesAndValues.asList().chunked(2).forEach { (name, value) ->
                add(name, value)
            }
        }.build()
    }
}
