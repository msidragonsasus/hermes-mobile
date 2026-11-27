package com.m57.hermescontrol.career

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl

internal const val CAREER_BROWSER_PAGE_TEXT_LIMIT = 12_000

internal fun careerBrowserPageText(
    text: String,
    limit: Int = CAREER_BROWSER_PAGE_TEXT_LIMIT,
): String {
    // Android's ICU regex engine rejects Java's (?U) inline flag; collapse Unicode whitespace directly.
    val normalized =
        buildString(minOf(text.length, limit + 1)) {
            var pendingSpace = false
            for (char in text) {
                if (char.isWhitespace()) {
                    if (isNotEmpty()) pendingSpace = true
                } else {
                    if (pendingSpace) {
                        append(' ')
                        pendingSpace = false
                    }
                    append(char)
                }
            }
        }
    if (normalized.length <= limit) return normalized
    return normalized.take(limit - 1).trimEnd { it.isHighSurrogate() || it.isWhitespace() } + "…"
}

internal fun careerBrowserPageDraft(
    title: String?,
    url: HttpUrl,
    result: String?,
): String? {
    val text = (result?.let { Json.parseToJsonElement(it) } as? JsonPrimitive)?.contentOrNull ?: return null
    val excerpt = careerBrowserPageText(text).takeIf { it.isNotBlank() } ?: return null
    // Portal URLs can carry session identifiers or form values in the query or fragment.
    val address =
        url
            .newBuilder()
            .query(null)
            .fragment(null)
            .build()
            .toString()
    val heading = careerBrowserPageText(title.orEmpty(), 300).ifBlank { "マイページ" }
    return "マイページ資料\n$heading\n${careerBrowserPageText(address, 2000)}\n\n$excerpt\n\n相談したいこと\n"
}

internal fun careerBrowserPageTextScript(origin: String): String =
    """
    ((origin) => {
      if (window.location.origin !== origin || !document.body) return null;
      const controls = Array.from(document.querySelectorAll(
        'input, textarea, select, [contenteditable]:not([contenteditable="false"])'));
      const selection = window.getSelection();
      const selected = selection && !selection.isCollapsed && selection.rangeCount &&
        !controls.some(control => selection.getRangeAt(0).intersectsNode(control))
        ? selection.toString().trim() : '';
      const normalize = value => value.replace(/\s+/gu, ' ').trim();
      let text = normalize(selected || document.body.innerText || '');
      if (!selected) {
        // innerText already excludes live input values. Omit editable text and static control text too.
        for (const control of controls) {
          if (!control.getClientRects().length) continue;
          const controlText = normalize(control.innerText || control.textContent || '');
          if (controlText) text = text.split(controlText).join(' ');
        }
      }
      return normalize(text).slice(0, ${CAREER_BROWSER_PAGE_TEXT_LIMIT + 2});
    })(${careerBrowserJsString(origin)})
    """.trimIndent()
