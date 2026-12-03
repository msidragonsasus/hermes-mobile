package com.m57.hermescontrol.career

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

class CareerGmailContentTest {
    @Test
    fun htmlPreservesLinksLineBreaksAndEntities() {
        val html =
            """
            <h1>Login</h1><div>Login ID: candidate<br>Password: a&amp;b</div>
            <p><a title="Read >" href="https://example.test/?a=1&amp;b=2"><b>Open</b> portal</a></p>
            <ul><li><a href="https://example.test/visible">https://example.test/visible</a></li></ul>
            <p><a href="https://example.test/empty"></a></p>
            <table><tr><td>&lt;&gt;&quot;&#39;&apos;&nbsp;&#65;&#x1f600;</td></tr></table>
            <script>ignore()</script>
            """.trimIndent()
        val expected =
            """
            Login
            Login ID: candidate
            Password: a&b
            Open portal (https://example.test/?a=1&b=2)
            https://example.test/visible
            https://example.test/empty
            <>"'' A😀
            """.trimIndent()
        assertEquals(expected, html.stripHtml())
    }

    @Test
    fun plainAlternativeKeepsCredentialsAndIncludesHtmlOnlyLinkPastOldLimit() =
        runTest {
            val plain = "ログインID: candidate\n\nパスワード: sample\n" + "続".repeat(31_000) + "\n認証コード: 012345"
            val href = "https://example.test/sign-in"
            val html = "<p><a href='$href'>マイページ</a></p>"
            val headers = """[{"name":"From","value":"sender@example.test"},{"name":"Subject","value":"面接のご案内"}]"""
            val payload =
                """
                {"internalDate":"1789347600000","payload":{"mimeType":"multipart/alternative","headers":$headers,"parts":[
                  {"mimeType":"text/plain","body":{"data":"${encoded(plain)}"}},
                  {"mimeType":"text/html","body":{"data":"${encoded(html)}"}}
                ]}}
                """.trimIndent()
            val http =
                OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        val request = chain.request()
                        val body =
                            if (request.url.queryParameter("format") == "metadata") {
                                """{"payload":{"headers":$headers}}"""
                            } else {
                                payload
                            }
                        Response
                            .Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body.toResponseBody())
                            .build()
                    }.build()
            val mail = CareerGmailClient(http).readMessage("test-token", "a1", setOf("sender@example.test"))
            assertEquals("$plain\n$href", mail?.body)
        }

    @Test
    fun linksExcludeJapaneseAndAsciiPunctuationWithoutChangingBody() {
        val body =
            "（https://example.test/a）案内「https://example.test/b」『https://example.test/c』" +
                "【https://example.test/d】《https://example.test/e》<HTTPS://example.test/f>" +
                "https://example.test/g。次へ https://example.test/h、次へ https://example.test/i)]..,"
        val rendered = linkedMailBody(body, SpanStyle()) {}
        val links = rendered.getLinkAnnotations(0, rendered.length)
        assertEquals(body, rendered.text)
        assertEquals(
            ('a'..'i').map { "${if (it == 'f') "HTTPS" else "https"}://example.test/$it" },
            links.map { (it.item as LinkAnnotation.Url).url },
        )
        assertEquals(links.map { (it.item as LinkAnnotation.Url).url }, links.map { body.substring(it.start, it.end) })
    }

    private fun encoded(value: String): String =
        Base64.getUrlEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
}
