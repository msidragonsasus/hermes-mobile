package com.m57.hermescontrol.career

internal const val CAREER_BROWSER_PAGE_MARKDOWN_LIMIT = 24_000

/** Validate the WebView result while preserving Markdown whitespace and line breaks. */
internal fun careerBrowserPageMarkdown(body: String?): String? =
    body
        ?.trim()
        ?.takeIf { it.isNotBlank() && it.length <= CAREER_BROWSER_PAGE_MARKDOWN_LIMIT }
        ?.trimEnd { it.isHighSurrogate() }
        ?.takeIf { it.isNotBlank() }
