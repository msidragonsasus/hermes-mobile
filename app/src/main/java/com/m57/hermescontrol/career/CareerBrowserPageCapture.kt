package com.m57.hermescontrol.career

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.resume

/** Extract a reviewable text excerpt from the active document. There is no JS bridge or network call. */
internal suspend fun CareerBrowserWebView.captureCompanyPage(isCurrent: () -> Boolean): CareerCompanyDataDraft? {
    val source = url ?: return null
    val safeUrl = careerCompanyDataSourceUrl(source, excerpt = true) ?: return null
    val sequence = documentSequence
    return withTimeoutOrNull(4_000) {
        suspendCancellableCoroutine { continuation ->
            evaluateJavascript(CAPTURE_PAGE) { raw ->
                if (!continuation.isActive) return@evaluateJavascript
                val draft =
                    if (isCurrent() && !isDisposed && sequence == documentSequence && source == url) {
                        careerCapturedPage(raw, safeUrl)
                    } else {
                        null
                    }
                continuation.resume(draft)
            }
        }
    }
}

internal fun careerCapturedPage(
    raw: String?,
    url: String,
): CareerCompanyDataDraft? {
    if (raw == null || raw.length > 150_000) return null
    val safeUrl = careerCompanyDataSourceUrl(url, excerpt = true) ?: return null
    val result = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
    val body = result.text("body")?.trim()?.takeIf { it.isNotBlank() && it.length <= 24_000 } ?: return null
    val title =
        result
            .text("title")
            .orEmpty()
            .trim()
            .take(160)
            .trimEnd { it.isHighSurrogate() }
    return CareerCompanyDataDraft(
        title = title.ifBlank { "マイページの抜粋" },
        sourceUrl = safeUrl,
        body = body,
        excerpt = true,
    )
}

private val CAPTURE_PAGE =
    """
    (() => {
        if (!document.body) return null;
        const excluded = 'input, textarea, select, option, button, script, style, template, noscript, ' +
            '[contenteditable], [hidden], [aria-hidden="true"]';
        const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
        const parts = [];
        let remaining = 24000;
        for (let i = 0; i < 8000 && remaining > 0; i++) {
            const node = walker.nextNode();
            if (!node) break;
            const parent = node.parentElement;
            if (!parent || parent.closest(excluded) || parent.closest('form')?.querySelector('input[type="password"]')) continue;
            const style = getComputedStyle(parent);
            if (style.visibility !== 'visible' || !parent.getClientRects().length) continue;
            const value = node.textContent.trim().slice(0, remaining).replace(/[\uD800-\uDBFF]$/, '');
            if (!value) continue;
            parts.push(value);
            remaining -= value.length + 1;
        }
        return {title: document.title.slice(0, 160), body: parts.join('\n')};
    })()
    """.trimIndent()
