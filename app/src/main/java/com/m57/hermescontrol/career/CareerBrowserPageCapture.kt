package com.m57.hermescontrol.career

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.resume

/** Extract a reviewable Markdown excerpt from the active document. There is no JS bridge or network call. */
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
    val rawBody = (result["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val body = careerBrowserPageMarkdown(rawBody) ?: return null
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

internal val CAPTURE_PAGE =
    """
    (() => {
        if (!document.body) return null;
        const limit = ${CAREER_BROWSER_PAGE_MARKDOWN_LIMIT};
        const excluded = 'script, style, template, noscript, svg, canvas, nav, footer, ' +
            'input, textarea, select, option, button, [contenteditable], [hidden], [aria-hidden="true"]';
        const selection = window.getSelection();
        const ranges = selection && !selection.isCollapsed && selection.toString().trim()
            ? Array.from({length: selection.rangeCount}, (_, i) => selection.getRangeAt(i)) : [];
        const visible = new WeakMap();
        function isVisible(element) {
            if (visible.has(element)) return visible.get(element);
            const style = getComputedStyle(element);
            const allowed = !element.matches(excluded) &&
                !(element.matches('form') && element.querySelector('input[type="password"]')) &&
                style.visibility === 'visible' && style.display !== 'none' &&
                style.opacity !== '0' && style.contentVisibility !== 'hidden' &&
                (style.display === 'contents' ||
                    Array.from(element.getClientRects()).some(rect =>
                        rect.height > 0 && (rect.width > 0 || element.tagName === 'BR')));
            visible.set(element, allowed);
            return allowed;
        }
        const normalizeInline = value => value.replace(/\s+/g, ' ');
        function textOf(node, range) {
            if (!range) return normalizeInline(node.data.slice(0, limit));
            const start = range.startContainer === node ? range.startOffset : 0;
            const end = range.endContainer === node ? range.endOffset : node.length;
            return normalizeInline(node.data.slice(start, Math.min(end, start + limit)));
        }
        function cleanUrl(value) {
            if (!value) return '';
            try {
                const url = new URL(value, document.baseURI);
                if (!/^https?:$/.test(url.protocol) || url.username || url.password) return '';
                url.search = '';
                url.hash = '';
                return url.href;
            } catch (_) {
                return '';
            }
        }
        function link(element, content, markdown = true) {
            const label = content.trim();
            if (!label) return '';
            const wrapped = value => (content.startsWith(' ') ? ' ' : '') + value + (content.endsWith(' ') ? ' ' : '');
            const labelUrl = /^https?:\/\/\S+$/i.test(label) ? cleanUrl(label) : '';
            if (labelUrl) return wrapped(labelUrl);
            const href = element.getAttribute('href')?.trim();
            const url = cleanUrl(href);
            if (!url) return label === href ? '' : content;
            if (label === href) return wrapped(url);
            if (!markdown) return content;
            const escaped = label.replace(/[\\\[\]]/g, '\\$&').replace(/\s+/g, ' ');
            return wrapped('[' + escaped + '](' + url.replace(/[()|]/g, char =>
                '%' + char.charCodeAt(0).toString(16)) + ')');
        }
        const block = content => content.trim() ? '\n\n' + content.trim() + '\n\n' : '';
        let visited = 0;
        function children(element, range, depth) {
            let content = '';
            for (const child of element.childNodes) {
                content += render(child, range, depth + 1);
                if (content.length >= limit || visited >= 16000) break;
            }
            return content.slice(0, limit);
        }
        function list(element, range, depth) {
            const marker = element.tagName === 'OL' ? '1. ' : '- ';
            const items = [];
            let length = 0;
            for (const item of element.children) {
                if (++visited >= 16000 || length >= limit) break;
                if (item.tagName !== 'LI' || !isVisible(item) || (range && !range.intersectsNode(item))) continue;
                const content = children(item, range, depth).trim().replace(/\n+/g, '\n');
                if (content) {
                    const line = marker + content.replace(/\n/g, '\n    ');
                    items.push(line);
                    length += line.length + 1;
                }
            }
            return block(items.join('\n'));
        }
        function table(element, range, depth) {
            const rows = [];
            let length = 0;
            for (const row of element.rows) {
                if (++visited >= 16000 || length >= limit) break;
                if (!isVisible(row) || !isVisible(row.parentElement) || (range && !range.intersectsNode(row))) continue;
                const values = [];
                for (const cell of row.cells) {
                    if (++visited >= 16000 || length >= limit) break;
                    if (!isVisible(cell)) continue;
                    const value = range && !range.intersectsNode(cell) ? '' :
                        normalizeInline(children(cell, range, depth)).trim().replace(/\|/g, '\\|');
                    values.push(value);
                    length += value.length + 3;
                }
                if (values.some(Boolean)) rows.push(values);
            }
            if (!rows.length) return '';
            const width = rows.reduce((max, row) => Math.max(max, row.length), 0);
            const format = row => '| ' + Array.from({length: width}, (_, i) => row[i] || '').join(' | ') + ' |';
            const lines = [format(rows[0]), format(Array(width).fill('---'))];
            let size = lines[0].length + lines[1].length;
            for (let i = 1; i < rows.length && size < limit; i++) {
                const line = format(rows[i]);
                lines.push(line);
                size += line.length + 1;
            }
            return block(lines.join('\n'));
        }
        function render(node, range, depth) {
            if (++visited >= 16000 || depth > 100 || (range && !range.intersectsNode(node))) return '';
            if (node.nodeType === Node.TEXT_NODE) return textOf(node, range);
            if (node.nodeType !== Node.ELEMENT_NODE || !isVisible(node)) return '';
            const tag = node.tagName;
            if (tag === 'BR') return '\n';
            if (tag === 'UL' || tag === 'OL') return list(node, range, depth);
            if (tag === 'TABLE') return table(node, range, depth);
            const content = children(node, range, depth);
            if (tag === 'A') return link(node, content);
            if (/^H[1-6]$/.test(tag)) {
                return content.trim() ? block('#'.repeat(Number(tag[1])) + ' ' + normalizeInline(content).trim()) : '';
            }
            const display = getComputedStyle(node).display;
            return /^(block|flow-root|flex|grid|list-item|table)$/.test(display) ? block(content) : content;
        }
        function visibleText(range) {
            const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
            const parts = [];
            let length = 0;
            for (let i = 0; i < 16000 && length < limit; i++) {
                const node = walker.nextNode();
                if (!node) break;
                if (range && !range.intersectsNode(node)) continue;
                let parent = node.parentElement;
                while (parent && isVisible(parent)) parent = parent.parentElement;
                if (parent) continue;
                const anchor = node.parentElement.closest('a');
                const text = textOf(node, range);
                const value = (anchor ? link(anchor, text, false) : text).trim();
                if (value) {
                    parts.push(value);
                    length += value.length + 1;
                }
            }
            return parts.join('\n');
        }
        const tidy = value => value.replace(/[ \t]+(?=\n)/g, '').replace(/\n(?:[ \t]*\n){2,}/g, '\n\n').trim();
        function capture(range) {
            visited = 0;
            const structured = tidy(render(document.body, range, 0));
            return structured || tidy(visibleText(range));
        }
        if (!isVisible(document.documentElement)) return null;
        const body = (ranges.length ? ranges.map(capture).filter(Boolean).join('\n\n') : capture(null))
            .slice(0, limit).replace(/[\uD800-\uDBFF]$/, '').trimEnd();
        return {title: document.title.slice(0, 160), body};
    })()
    """.trimIndent()
