package com.m57.hermescontrol.career

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CareerBrowserPageTest {
    @Test
    fun whitespaceNormalizesAndCharacterLimitAvoidsSplittingSurrogatePairs() {
        assertEquals("説明 本文", careerBrowserPageText("  説明 \n\t　\u00A0本文  "))
        assertEquals("", careerBrowserPageText(" \t\n　\u00A0 "))
        assertEquals("あ…", careerBrowserPageText("あ😀続き", limit = 3))
        val capped = careerBrowserPageText("あ".repeat(12_001))
        assertEquals(12_000, capped.length)
        assertTrue(capped.endsWith("…"))
    }

    @Test
    fun draftIncludesTitleAndExcerptButOmitsQueryAndFragment() {
        val page = "https://portal.example.test/company?token=hidden#secret".toHttpUrl()
        val draft = checkNotNull(careerBrowserPageDraft("採用案内", page, "\"選択した本文\""))
        assertTrue(draft.contains("採用案内\nhttps://portal.example.test/company"))
        assertTrue(draft.contains("選択した本文"))
        assertFalse(draft.contains("token") || draft.contains("secret"))
        assertTrue(draft.endsWith("相談したいこと\n"))
        assertNull(careerBrowserPageDraft(null, page, "null"))
        assertNull(careerBrowserPageDraft(null, page, "\"  \""))
    }
}
