package com.m57.hermescontrol.career

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.resume

/** Extract a reviewable Markdown excerpt from the active document. There is no JS bridge or network call. */
internal suspend fun CareerBrowserWebView.captureCompanyPage(
    sourceUrlOverride: String? = null,
    isCurrent: () -> Boolean,
): CareerCompanyDataDraft? {
    val currentUrl = url ?: return null
    val source = sourceUrlOverride ?: currentUrl
    val safeUrl = careerCompanyDataSourceUrl(source, excerpt = true) ?: return null
    val sequence = documentSequence
    return withTimeoutOrNull(4_000) {
        suspendCancellableCoroutine { continuation ->
            evaluateJavascript(CAPTURE_PAGE) { raw ->
                if (!continuation.isActive) return@evaluateJavascript
                val draft =
                    if (isCurrent() && !isDisposed && sequence == documentSequence && currentUrl == url) {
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
        if (!document.body && document.documentElement?.tagName !== 'HTML') return null;
        const limit = ${CAREER_BROWSER_PAGE_MARKDOWN_LIMIT};
        const excluded = 'script, style, template, noscript, svg, canvas, nav, footer, ' +
            'input, textarea, select, option, button, [contenteditable], [hidden], [aria-hidden="true"]';
        const visible = new WeakMap();
        function styleOf(element) {
            const win = element.ownerDocument?.defaultView || window;
            return win.getComputedStyle(element);
        }
        function isVisible(element) {
            if (visible.has(element)) return visible.get(element);
            const style = styleOf(element);
            const allowed = !element.matches(excluded) &&
                !(element.matches('form') && element.querySelector('input[type="password"]')) &&
                style.visibility === 'visible' && style.display !== 'none' &&
                style.opacity !== '0' && style.contentVisibility !== 'hidden' &&
                (style.display === 'contents' ||
                    element.tagName === 'FRAMESET' ||
                    element.tagName === 'FRAME' ||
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
        function cleanUrl(value, baseUri) {
            if (!value) return '';
            try {
                const url = new URL(value, baseUri || document.baseURI);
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
            const baseUri = element.ownerDocument?.baseURI || document.baseURI;
            const wrapped = value => (content.startsWith(' ') ? ' ' : '') + value + (content.endsWith(' ') ? ' ' : '');
            const labelUrl = /^https?:\/\/\S+$/i.test(label) ? cleanUrl(label, baseUri) : '';
            if (labelUrl) return wrapped(labelUrl);
            const href = element.getAttribute('href')?.trim();
            const url = cleanUrl(href, baseUri);
            if (!url) return label === href ? '' : content;
            if (label === href) return wrapped(url);
            if (!markdown) return content;
            const escaped = label.replace(/[\\\[\]]/g, '\\$&').replace(/\s+/g, ' ');
            return wrapped('[' + escaped + '](' + url.replace(/[()|]/g, char =>
                '%' + char.charCodeAt(0).toString(16)) + ')');
        }
        function sameOriginDoc(frame) {
            try {
                const child = frame.contentDocument;
                if (!child || !child.documentElement) return null;
                const sameOrigin = child.location.origin === window.location.origin ||
                    child.URL === 'about:blank' || child.URL === 'about:srcdoc';
                return sameOrigin ? child : null;
            } catch (_) {
                return null;
            }
        }
        const block = content => content.trim() ? '\n\n' + content.trim() + '\n\n' : '';
        let visited = 0;
        function children(element, range, depth, seenDocs) {
            let content = '';
            for (const child of element.childNodes) {
                content += render(child, range, depth + 1, seenDocs);
                if (content.length >= limit || visited >= 16000) break;
            }
            return content.slice(0, limit);
        }
        function list(element, range, depth, seenDocs) {
            const marker = element.tagName === 'OL' ? '1. ' : '- ';
            const items = [];
            let length = 0;
            for (const item of element.children) {
                if (++visited >= 16000 || length >= limit) break;
                if (item.tagName !== 'LI' || !isVisible(item) || (range && !range.intersectsNode(item))) continue;
                const content = children(item, range, depth, seenDocs).trim().replace(/\n+/g, '\n');
                if (content) {
                    const line = marker + content.replace(/\n/g, '\n    ');
                    items.push(line);
                    length += line.length + 1;
                }
            }
            return block(items.join('\n'));
        }
        function table(element, range, depth, seenDocs) {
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
                        normalizeInline(children(cell, range, depth, seenDocs)).trim().replace(/\|/g, '\\|');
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
        function renderFrame(frame, depth, seenDocs) {
            if (depth > 8) return '';
            const childDoc = sameOriginDoc(frame);
            if (!childDoc || seenDocs.has(childDoc) || !isVisible(childDoc.documentElement)) return '';
            const root = childDoc.body || childDoc.documentElement;
            if (!root) return '';
            seenDocs.add(childDoc);
            return block(render(root, null, depth + 1, seenDocs));
        }
        function render(node, range, depth, seenDocs) {
            if (++visited >= 16000 || depth > 100 || (range && !range.intersectsNode(node))) return '';
            if (node.nodeType === Node.TEXT_NODE) return textOf(node, range);
            if (node.nodeType !== Node.ELEMENT_NODE || !isVisible(node)) return '';
            const tag = node.tagName;
            if (tag === 'BR') return '\n';
            if (tag === 'IFRAME' || tag === 'FRAME') return range ? '' : renderFrame(node, depth, seenDocs);
            if (tag === 'UL' || tag === 'OL') return list(node, range, depth, seenDocs);
            if (tag === 'TABLE') return table(node, range, depth, seenDocs);
            const content = children(node, range, depth, seenDocs);
            if (tag === 'A') return link(node, content);
            if (/^H[1-6]$/.test(tag)) {
                return content.trim() ? block('#'.repeat(Number(tag[1])) + ' ' + normalizeInline(content).trim()) : '';
            }
            const display = styleOf(node).display;
            return /^(block|flow-root|flex|grid|list-item|table)$/.test(display) ? block(content) : content;
        }
        function visibleText(doc, range) {
            const root = doc.body;
            if (!root) return '';
            const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT);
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
        function selectionRanges(doc, seenDocs) {
            if (!doc || seenDocs.has(doc)) return null;
            seenDocs.add(doc);
            const win = doc.defaultView;
            const selection = win && win.getSelection ? win.getSelection() : null;
            if (selection && !selection.isCollapsed && selection.toString().trim()) {
                const ranges = Array.from({length: selection.rangeCount}, (_, i) => selection.getRangeAt(i));
                if (ranges.length) return {doc, ranges};
            }
            for (const frame of doc.querySelectorAll('iframe, frame')) {
                const childDoc = sameOriginDoc(frame);
                if (!childDoc || !isVisible(frame)) continue;
                const nested = selectionRanges(childDoc, seenDocs);
                if (nested) return nested;
            }
            return null;
        }
        function capture(doc, range) {
            visited = 0;
            const root = doc.body || doc.documentElement;
            if (!root) return '';
            const seenDocs = new Set([doc]);
            const structured = tidy(render(root, range, 0, seenDocs));
            return structured || tidy(visibleText(doc, range));
        }
        if (!isVisible(document.documentElement)) return null;
        const selected = selectionRanges(document, new Set());
        const body = (selected
            ? selected.ranges.map(r => capture(selected.doc, r)).filter(Boolean).join('\n\n')
            : capture(document, null)
        ).slice(0, limit).replace(/[\uD800-\uDBFF]$/, '').trimEnd();
        return {title: document.title.slice(0, 160), body};
    })()
    """.trimIndent()
