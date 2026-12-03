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
        const maxVisited = 40000;
        const excluded = 'script, style, template, noscript, svg, canvas, nav, footer, ' +
            'option, button, [hidden], [aria-hidden="true"]';
        const sensitiveAuto = /(?:^|\s)(?:current-password|new-password|one-time-code|cc-[\w-]+)(?:\s|$)/i;
        const visible = new WeakMap();
        const traversable = new WeakMap();
        function styleOf(element) {
            const win = element.ownerDocument?.defaultView || window;
            return win.getComputedStyle(element);
        }
        function isHiddenInput(element) {
            const type = (element.getAttribute('type') || element.type || 'text').toLowerCase();
            return type === 'password' || type === 'hidden' || type === 'file' ||
                type === 'submit' || type === 'reset' || type === 'button' || type === 'image';
        }
        function isSensitiveField(element) {
            if (element.tagName === 'INPUT' && isHiddenInput(element)) return true;
            const auto = element.getAttribute('autocomplete') || '';
            return sensitiveAuto.test(auto);
        }
        function isVisiblePasswordInput(input) {
            if (input.matches('[hidden], [aria-hidden="true"]')) return false;
            const style = styleOf(input);
            return style.display !== 'none' && style.visibility !== 'hidden' &&
                style.opacity !== '0' && style.contentVisibility !== 'hidden';
        }
        function isPasswordForm(element) {
            if (element.tagName !== 'FORM') return false;
            return Array.from(element.querySelectorAll('input[type="password"]')).some(isVisiblePasswordInput);
        }
        function hasRenderBox(element, style) {
            if (style.display === 'contents' || element.tagName === 'FRAMESET' || element.tagName === 'FRAME') {
                return true;
            }
            return Array.from(element.getClientRects()).some(rect =>
                rect.height > 0 && (rect.width > 0 || element.tagName === 'BR'));
        }
        function isDirectlyVisible(element) {
            if (visible.has(element)) return visible.get(element);
            const style = styleOf(element);
            const allowed = !element.matches(excluded) &&
                !isPasswordForm(element) &&
                !isSensitiveField(element) &&
                style.visibility === 'visible' && style.display !== 'none' &&
                style.opacity !== '0' && style.contentVisibility !== 'hidden' &&
                hasRenderBox(element, style);
            visible.set(element, allowed);
            return allowed;
        }
        function canTraverse(element) {
            if (traversable.has(element)) return traversable.get(element);
            if (isDirectlyVisible(element)) {
                traversable.set(element, true);
                return true;
            }
            const style = styleOf(element);
            const clipped = style.overflow === 'hidden' || style.overflow === 'clip' ||
                style.overflowY === 'hidden' || style.overflowY === 'clip' ||
                style.overflowX === 'hidden' || style.overflowX === 'clip';
            const hasSubtree = element.children.length > 0 || !!element.shadowRoot;
            const ok = !element.matches(excluded) &&
                !isPasswordForm(element) &&
                !isSensitiveField(element) &&
                style.display !== 'none' &&
                style.opacity !== '0' &&
                style.contentVisibility !== 'hidden' &&
                !clipped &&
                hasSubtree;
            traversable.set(element, ok);
            return ok;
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
                void child.location.href;
                return child;
            } catch (_) {
                return null;
            }
        }
        const block = content => content.trim() ? '\n\n' + content.trim() + '\n\n' : '';
        let visited = 0;
        function childNodesOf(element) {
            if (element.shadowRoot) return element.shadowRoot.childNodes;
            if (element.tagName === 'SLOT' && typeof element.assignedNodes === 'function') {
                const assigned = element.assignedNodes({flatten: true});
                if (assigned.length) return assigned;
            }
            return element.childNodes;
        }
        function children(element, range, depth, frameDepth, seenDocs) {
            let content = '';
            const textAllowed = isDirectlyVisible(element);
            for (const child of childNodesOf(element)) {
                if (child.nodeType === Node.TEXT_NODE && !textAllowed) continue;
                content += render(child, range, depth + 1, frameDepth, seenDocs);
                if (content.length >= limit || visited >= maxVisited) break;
            }
            return content.slice(0, limit);
        }
        function renderControl(element) {
            if (!isDirectlyVisible(element)) return '';
            const tag = element.tagName;
            if (tag === 'TEXTAREA') {
                const raw = (element.value ?? '').replace(/\r\n?/g, '\n').trim();
                if (raw) return block(raw);
                const max = element.maxLength > 0 ? '・最大' + element.maxLength + '文字' : '';
                return block('（未入力' + max + '）');
            }
            if (tag === 'SELECT') {
                const selected = Array.from(element.selectedOptions || [])
                    .map(option => normalizeInline(option.textContent || '').trim())
                    .filter(Boolean);
                return selected.length ? ' ' + selected.join(' / ') + ' ' : '';
            }
            if (tag === 'INPUT') {
                const type = (element.getAttribute('type') || element.type || 'text').toLowerCase();
                if (type === 'checkbox' || type === 'radio') {
                    return element.checked ? '[x] ' : '[ ] ';
                }
                const raw = normalizeInline(element.value || '').trim();
                return raw ? ' ' + raw + ' ' : '';
            }
            return '';
        }
        function list(element, range, depth, frameDepth, seenDocs) {
            const marker = element.tagName === 'OL' ? '1. ' : '- ';
            const items = [];
            let length = 0;
            for (const item of element.children) {
                if (++visited >= maxVisited || length >= limit) break;
                if (item.tagName !== 'LI' || !canTraverse(item) || (range && !range.intersectsNode(item))) continue;
                const content = children(item, range, depth, frameDepth, seenDocs).trim().replace(/\n+/g, '\n');
                if (content) {
                    const line = marker + content.replace(/\n/g, '\n    ');
                    items.push(line);
                    length += line.length + 1;
                }
            }
            return block(items.join('\n'));
        }
        function isLayoutTable(element) {
            if (element.querySelector('table, iframe, frame, form, textarea, h1, h2, h3, h4, h5, h6, ul, ol')) {
                return true;
            }
            let maxCells = 0;
            for (const row of element.rows) {
                if (row.cells.length > maxCells) maxCells = row.cells.length;
            }
            return maxCells <= 1;
        }
        function layoutTable(element, range, depth, frameDepth, seenDocs) {
            const parts = [];
            let length = 0;
            for (const row of element.rows) {
                if (++visited >= maxVisited || length >= limit) break;
                if (!canTraverse(row) || (row.parentElement && !canTraverse(row.parentElement)) ||
                    (range && !range.intersectsNode(row))) continue;
                const cellParts = [];
                for (const cell of row.cells) {
                    if (++visited >= maxVisited || length >= limit) break;
                    if (!canTraverse(cell) || (range && !range.intersectsNode(cell))) continue;
                    const value = children(cell, range, depth + 1, frameDepth, seenDocs).trim();
                    if (value) {
                        cellParts.push(value);
                        length += value.length + 2;
                    }
                }
                if (cellParts.length) parts.push(cellParts.join('\n\n'));
            }
            return block(parts.join('\n\n'));
        }
        function table(element, range, depth, frameDepth, seenDocs) {
            if (isLayoutTable(element)) return layoutTable(element, range, depth, frameDepth, seenDocs);
            const rows = [];
            let length = 0;
            for (const row of element.rows) {
                if (++visited >= maxVisited || length >= limit) break;
                if (!canTraverse(row) || (row.parentElement && !canTraverse(row.parentElement)) ||
                    (range && !range.intersectsNode(row))) continue;
                const values = [];
                for (const cell of row.cells) {
                    if (++visited >= maxVisited || length >= limit) break;
                    if (!canTraverse(cell)) continue;
                    const value = range && !range.intersectsNode(cell) ? '' :
                        normalizeInline(children(cell, range, depth, frameDepth, seenDocs)).trim().replace(/\|/g, '\\|');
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
        function renderFrame(frame, frameDepth, seenDocs) {
            if (frameDepth > 8) return '';
            const childDoc = sameOriginDoc(frame);
            if (!childDoc || seenDocs.has(childDoc) || !canTraverse(childDoc.documentElement)) return '';
            const root = childDoc.body || childDoc.documentElement;
            if (!root) return '';
            seenDocs.add(childDoc);
            return block(render(root, null, 0, frameDepth + 1, seenDocs));
        }
        function render(node, range, depth, frameDepth, seenDocs) {
            if (visited >= maxVisited || depth > 120 || (range && !range.intersectsNode(node))) return '';
            if (node.nodeType === Node.TEXT_NODE) {
                if (!node.data.trim()) return node.data ? ' ' : '';
                ++visited;
                return textOf(node, range);
            }
            if (node.nodeType !== Node.ELEMENT_NODE) return '';
            ++visited;
            if (!canTraverse(node)) return '';
            const tag = node.tagName;
            if (tag === 'BR') return isDirectlyVisible(node) ? '\n' : '';
            if (tag === 'TEXTAREA' || tag === 'SELECT' || tag === 'INPUT') return renderControl(node);
            if (tag === 'IFRAME' || tag === 'FRAME') return range ? '' : renderFrame(node, frameDepth, seenDocs);
            if (tag === 'UL' || tag === 'OL') return list(node, range, depth, frameDepth, seenDocs);
            if (tag === 'TABLE') return table(node, range, depth, frameDepth, seenDocs);
            if (tag === 'LABEL') {
                const control = node.control;
                let prefix = '';
                if (control && control.tagName === 'INPUT' &&
                    (control.type === 'radio' || control.type === 'checkbox') &&
                    !isDirectlyVisible(control) && !isSensitiveField(control) &&
                    !(control.form && isPasswordForm(control.form))) {
                    prefix = control.checked ? '[x] ' : '[ ] ';
                }
                const content = children(node, range, depth, frameDepth, seenDocs);
                return content.trim() ? prefix + content : '';
            }
            const content = children(node, range, depth, frameDepth, seenDocs);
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
            for (let i = 0; i < maxVisited && length < limit; i++) {
                const node = walker.nextNode();
                if (!node) break;
                if (range && !range.intersectsNode(node)) continue;
                let parent = node.parentElement;
                if (!parent || !isDirectlyVisible(parent)) continue;
                let ancestor = parent.parentElement;
                while (ancestor && canTraverse(ancestor)) ancestor = ancestor.parentElement;
                if (ancestor) continue;
                const anchor = parent.closest('a');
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
                if (!childDoc || !canTraverse(frame)) continue;
                const nested = selectionRanges(childDoc, seenDocs);
                if (nested) return nested;
            }
            return null;
        }
        function pageTitle(doc, seenDocs) {
            if (!doc || seenDocs.has(doc)) return '';
            seenDocs.add(doc);
            const direct = normalizeInline(doc.title || '').trim();
            if (direct) return direct;
            for (const frame of doc.querySelectorAll('iframe, frame')) {
                const childDoc = sameOriginDoc(frame);
                if (!childDoc || !canTraverse(frame)) continue;
                const nested = pageTitle(childDoc, seenDocs);
                if (nested) return nested;
            }
            for (const heading of doc.querySelectorAll('h1, h2, h3')) {
                if (!isDirectlyVisible(heading)) continue;
                const text = normalizeInline(heading.textContent || '').trim();
                if (text) return text;
            }
            return '';
        }
        function capture(doc, range) {
            visited = 0;
            const root = doc.body || doc.documentElement;
            if (!root) return '';
            const seenDocs = new Set([doc]);
            const structured = tidy(render(root, range, 0, 0, seenDocs));
            return structured || tidy(visibleText(doc, range));
        }
        if (!canTraverse(document.documentElement)) return null;
        const selected = selectionRanges(document, new Set());
        const body = (selected
            ? selected.ranges.map(r => capture(selected.doc, r)).filter(Boolean).join('\n\n')
            : capture(document, null)
        ).slice(0, limit).replace(/[\uD800-\uDBFF]$/, '').trimEnd();
        return {title: pageTitle(document, new Set()).slice(0, 160), body};
    })()
    """.trimIndent()
