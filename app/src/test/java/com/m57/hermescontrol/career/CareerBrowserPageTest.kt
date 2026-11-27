package com.m57.hermescontrol.career

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CareerBrowserPageTest {
    private val url = "https://portal.test/career?token=fixture#private"

    @Test
    fun preservesMarkdownStructureInTheEditableDraft() {
        val markdown =
            """
            # 採用案内

            応募の流れ
            面接を予約してください。

            - エントリー
                1. 書類提出

            | 日程 | 内容 |
            | --- | --- |
            | 12月1日 | [詳細](https://portal.test/interview) |
            """.trimIndent()
        val draft =
            checkNotNull(
                careerCapturedPage(
                    buildJsonObject {
                        put("title", "採用案内")
                        put("body", "\n$markdown\n\n")
                    }.toString(),
                    url,
                ),
            )
        assertEquals(markdown, draft.body)
        assertEquals("https://portal.test/career", draft.sourceUrl)
        assertNull(draft.validation())
    }

    @Test
    fun rejectsBlankOversizedAndMalformedResults() {
        assertNull(careerCapturedPage("""{"body":"\t\n　\u00a0"}""", url))
        assertNull(careerCapturedPage("""{"body":"${"あ".repeat(24_001)}"}""", url))
        assertNull(careerCapturedPage("""{"body":[]}""", url))
        assertNull(careerCapturedPage("""{"body":null}""", url))
        assertNull(careerCapturedPage("""{"body":42}""", url))
        assertNull(careerCapturedPage("{", url))
    }

    @Test
    fun acceptsTheExactLimitAndRemovesATrailingSplitSurrogate() {
        assertEquals("あ".repeat(24_000), careerBrowserPageMarkdown("あ".repeat(24_000)))
        assertEquals("応募", careerBrowserPageMarkdown("応募\uD83D"))
    }
}
