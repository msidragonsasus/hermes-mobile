package com.m57.hermescontrol.openresearch

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.ClientCertRequest
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient

internal enum class OpenResearchLoadErrorKind {
    UNREACHABLE,
    UPSTREAM_GATEWAY,
    TLS_ERROR,
    RENDERER_CRASHED,
}

internal data class OpenResearchWebState(
    val currentUrl: String? = null,
    val title: String? = null,
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val inCloudflareAuth: Boolean = false,
)

@SuppressLint("SetJavaScriptEnabled")
internal class OpenResearchWebView(
    context: Context,
    private val policy: OpenResearchPolicy,
    private val onStateChanged: (OpenResearchWebState) -> Unit,
    private val onError: (OpenResearchLoadErrorKind) -> Unit,
    private val onOpenExternalUrl: (String) -> Unit,
    private val onChooseFile: (
        ValueCallback<Array<Uri>>,
        WebChromeClient.FileChooserParams,
    ) -> Boolean,
) : WebView(context) {
    @Volatile
    private var disposed = false
    private val defaultUserAgent: String = settings.userAgentString.orEmpty()
    private var desktopModeEnabled: Boolean = false
    private var currentProgress: Int = 0
    private var loading: Boolean = false

    init {
        layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        WebView.setWebContentsDebuggingEnabled(false)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        filterTouchesWhenObscured = true
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            @Suppress("DEPRECATION")
            databaseEnabled = false
            @Suppress("DEPRECATION")
            saveFormData = false
            cacheMode = WebSettings.LOAD_DEFAULT
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
        }
        runCatching {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(this@OpenResearchWebView, false)
            }
        }
        webChromeClient =
            object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

                override fun onProgressChanged(
                    view: WebView,
                    newProgress: Int,
                ) {
                    if (disposed) return
                    currentProgress = newProgress
                    loading = newProgress < 100
                    emitState()
                }

                override fun onReceivedTitle(
                    view: WebView,
                    title: String?,
                ) {
                    if (!disposed) emitState()
                }

                override fun onPermissionRequest(request: PermissionRequest) {
                    request.deny()
                }

                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams,
                ): Boolean {
                    if (disposed) return false
                    return onChooseFile(filePathCallback, fileChooserParams)
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    if (disposed || !isUserGesture) return false
                    val href =
                        hitTestResult.extra?.takeIf { policy.isExternalHttpUrl(it) }
                    if (href != null) {
                        onOpenExternalUrl(href)
                    }
                    return false
                }
            }
        webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    if (disposed) return true
                    val target = request.url?.toString() ?: return true
                    if (policy.allowsInWebView(target)) {
                        return false
                    }
                    if (policy.isExternalHttpUrl(target)) {
                        onOpenExternalUrl(target)
                    }
                    return true
                }

                override fun onPageStarted(
                    view: WebView,
                    url: String?,
                    favicon: Bitmap?,
                ) {
                    if (disposed) return
                    loading = true
                    emitState(overrideUrl = url)
                }

                override fun onPageFinished(
                    view: WebView,
                    url: String?,
                ) {
                    if (disposed) return
                    loading = false
                    currentProgress = 100
                    runCatching { CookieManager.getInstance().flush() }
                    if (policy.isOpenResearchOrigin(url)) {
                        evaluateJavascript(ANDROID_IME_STABILIZER_JS, null)
                    }
                    emitState(overrideUrl = url)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (disposed || !request.isForMainFrame) return
                    loading = false
                    emitState()
                    onError(OpenResearchLoadErrorKind.UNREACHABLE)
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    errorResponse: WebResourceResponse,
                ) {
                    if (disposed || !request.isForMainFrame) return
                    val code = errorResponse.statusCode
                    if (code == 502 || code == 503 || code == 504) {
                        loading = false
                        emitState()
                        onError(OpenResearchLoadErrorKind.UPSTREAM_GATEWAY)
                    }
                }

                override fun onReceivedSslError(
                    view: WebView,
                    handler: SslErrorHandler,
                    error: SslError,
                ) {
                    handler.cancel()
                    if (!disposed) {
                        loading = false
                        emitState()
                        onError(OpenResearchLoadErrorKind.TLS_ERROR)
                    }
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView,
                    handler: HttpAuthHandler,
                    host: String,
                    realm: String,
                ) {
                    handler.cancel()
                }

                override fun onReceivedClientCertRequest(
                    view: WebView,
                    request: ClientCertRequest,
                ) {
                    request.cancel()
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    if (!disposed) {
                        dispose()
                        onError(OpenResearchLoadErrorKind.RENDERER_CRASHED)
                    }
                    return true
                }
            }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? =
        super.onCreateInputConnection(outAttrs)?.also {
            outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }

    fun applyDesktopMode(
        enabled: Boolean,
        reloadAfter: Boolean = false,
    ) {
        if (disposed) return
        if (desktopModeEnabled == enabled && !reloadAfter) return
        desktopModeEnabled = enabled
        settings.userAgentString =
            if (enabled) {
                buildDesktopUserAgent(defaultUserAgent)
            } else {
                defaultUserAgent
            }
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = enabled
        if (reloadAfter && !url.isNullOrBlank()) {
            reload()
        }
    }

    fun loadEntry(desktopMode: Boolean) {
        if (disposed) return
        applyDesktopMode(desktopMode, reloadAfter = false)
        loadUrl(policy.baseUrl.toString())
    }

    fun clearSessionAndReload() {
        if (disposed) return
        runCatching { clearCache(true) }
        runCatching { WebStorage.getInstance().deleteAllData() }
        val cookies = CookieManager.getInstance()
        cookies.removeAllCookies {
            runCatching { cookies.flush() }
            if (!disposed) {
                loadUrl(policy.baseUrl.toString())
            }
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        runCatching { stopLoading() }
        runCatching { (parent as? ViewGroup)?.removeView(this) }
        runCatching { destroy() }
    }

    private fun emitState(overrideUrl: String? = null) {
        val activeUrl = overrideUrl ?: url
        onStateChanged(
            OpenResearchWebState(
                currentUrl = activeUrl,
                title = title,
                progress = currentProgress,
                isLoading = loading,
                canGoBack = canGoBack(),
                canGoForward = canGoForward(),
                inCloudflareAuth = policy.isCloudflareAccess(activeUrl),
            ),
        )
    }

    companion object {
        private fun buildDesktopUserAgent(base: String): String =
            base
                .replace(Regex("\\(Linux; Android [^)]*\\)"), "(X11; Linux x86_64)")
                .replace(" Mobile ", " ")

        /**
         * Workaround for Android WebView + Japanese IME getting trapped behind CodeMirror 6's
         * inline `.cm-widgetBuffer` and `contenteditable="false"` `.cm-placeholder` nodes in an
         * empty composer line. Scoped strictly to the configured OpenResearch origin.
         */
        private val ANDROID_IME_STABILIZER_JS =
            """
            (function() {
              if (window.__hermesOrxImeFixInstalled) return;
              window.__hermesOrxImeFixInstalled = true;
              var styleId = 'hermes-orx-ime-fix';
              if (!document.getElementById(styleId)) {
                var style = document.createElement('style');
                style.id = styleId;
                style.textContent = [
                  '.cm-content { user-select: text !important; -webkit-user-select: text !important; }',
                  '.cm-content { position: relative; }',
                  '.cm-line:has(> .cm-placeholder) > .cm-placeholder,',
                  '.cm-line:has(> .cm-placeholder) > .cm-widgetBuffer { display: none !important; }',
                  '.cm-content:has(> .cm-line:only-child > .cm-placeholder)::before {',
                  '  content: attr(aria-placeholder);',
                  '  position: absolute;',
                  '  inset-inline: var(--editor-pad-x, 12px);',
                  '  top: var(--editor-pad-y, 10px);',
                  '  color: var(--subtext, currentColor);',
                  '  opacity: 0.55;',
                  '  pointer-events: none;',
                  '  user-select: none;',
                  '  -webkit-user-select: none;',
                  '  white-space: nowrap;',
                  '  overflow: hidden;',
                  '  text-overflow: ellipsis;',
                  '}'
                ].join('\n');
                (document.head || document.documentElement).appendChild(style);
              }
              function snapEmptyCaret(cm) {
                if (!cm || !cm.querySelector('.cm-placeholder')) return;
                var line = cm.querySelector('.cm-line');
                if (!line) return;
                var sel = window.getSelection();
                if (!sel) return;
                if (sel.rangeCount === 0 || !cm.contains(sel.anchorNode) || sel.anchorNode !== line || sel.anchorOffset !== 0) {
                  try {
                    var range = document.createRange();
                    range.setStart(line, 0);
                    range.collapse(true);
                    sel.removeAllRanges();
                    sel.addRange(range);
                  } catch (e) {}
                }
              }
              function patchEditor(cm) {
                if (!cm || cm.dataset.hermesImePatched) return;
                cm.dataset.hermesImePatched = '1';
                cm.setAttribute('spellcheck', 'false');
                cm.setAttribute('autocomplete', 'off');
                cm.setAttribute('autocorrect', 'off');
                cm.addEventListener('focus', function() {
                  requestAnimationFrame(function() { snapEmptyCaret(cm); });
                });
                cm.addEventListener('pointerup', function() {
                  requestAnimationFrame(function() { snapEmptyCaret(cm); });
                });
              }
              function scan(root) {
                if (!root || !root.querySelectorAll) return;
                if (root.matches && root.matches('.cm-content')) patchEditor(root);
                var nodes = root.querySelectorAll('.cm-content');
                for (var i = 0; i < nodes.length; i++) patchEditor(nodes[i]);
              }
              scan(document);
              new MutationObserver(function(muts) {
                for (var i = 0; i < muts.length; i++) {
                  var added = muts[i].addedNodes;
                  for (var j = 0; j < added.length; j++) {
                    if (added[j].nodeType === 1) scan(added[j]);
                  }
                }
              }).observe(document.documentElement, { childList: true, subtree: true });
            })();
            """.trimIndent()
    }
}
