package com.m57.hermescontrol.career

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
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
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient

/** One root session owns the WebView jar; children share it without acquiring or releasing this lease. */
internal object CareerBrowserLease {
    private var owner: WebView? = null
    private val waiting = ArrayDeque<Pair<WebView, () -> Unit>>()

    @Synchronized
    fun acquire(
        view: WebView,
        ready: () -> Unit,
    ) {
        if (owner != null) {
            waiting.addLast(view to ready)
        } else {
            owner = view
            ready()
        }
    }

    @Synchronized
    fun cancel(view: WebView) {
        waiting.removeAll { it.first === view }
    }

    @Synchronized
    fun release(view: WebView) {
        if (owner !== view) return
        owner = null
        if (waiting.isNotEmpty()) {
            val next = waiting.removeFirst()
            owner = next.first
            next.second()
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal class CareerBrowserWebView(
    context: Context,
    private val policy: CareerBrowserPolicy,
    private val onStarted: () -> Unit,
    private val onFinished: (CareerBrowserWebView, String?) -> Unit,
    private val onBlocked: () -> Unit,
    private val onGone: (CareerBrowserWebView) -> Unit,
    private val onResubmissionRequired: () -> Unit = onBlocked,
    private val onStateChanged: (CareerBrowserWebView) -> Unit = {},
    private val onCreateTab: (CareerBrowserWebView, Message) -> Boolean = { _, _ -> false },
    private val onCloseTab: (CareerBrowserWebView) -> Unit = {},
    private val onChooseFile: (
        CareerBrowserWebView,
        ValueCallback<Array<Uri>>,
        WebChromeClient.FileChooserParams,
    ) -> Boolean = { _, _, _ -> false },
    private val onDocumentChanged: (CareerBrowserWebView) -> Unit = {},
    private val onDownload: (CareerBrowserDownloadRequest) -> Unit = { onBlocked() },
) : WebView(context) {
    @Volatile
    private var disposed = false
    internal val isDisposed: Boolean
        get() = disposed
    internal var documentSequence: Long = 0
        private set
    private var sessionChild = false
    private var leased = false
    private var started = false
    internal var lastPageUrl: String? = null
        private set
    internal var openerUrl: String? = null
    internal var pageFailed = false
        private set
    internal var pageReady = false
        private set
    private var finishedSequence: Long = -1L
    private var awaitingLoadStart = false

    internal val isCapturableBlankPopup: Boolean
        get() =
            !disposed && !pageFailed && sessionChild &&
                (url == "about:blank" || url == "about:srcdoc") &&
                openerUrl?.let { policy.allowsNavigation(it) } == true

    internal val isCapturablePageReady: Boolean
        get() =
            !disposed && !pageFailed &&
                (
                    (pageReady && policy.allowsNavigation(url)) ||
                        (!awaitingLoadStart && progress >= 100 && policy.allowsNavigation(url)) ||
                        isCapturableBlankPopup
                )

    internal fun captureSourceUrl(): String? =
        url?.takeIf { policy.allowsNavigation(it) }
            ?: openerUrl?.takeIf { isCapturableBlankPopup && policy.allowsNavigation(it) }

    private fun markFinishedOnce(activeUrl: String?) {
        if (finishedSequence == documentSequence) return
        finishedSequence = documentSequence
        onFinished(this@CareerBrowserWebView, activeUrl)
    }

    private fun promoteLoadedIfReady(candidateUrl: String? = null) {
        if (disposed || awaitingLoadStart || pageFailed) return
        val activeUrl =
            url?.takeIf { policy.allowsNavigation(it) }
                ?: candidateUrl?.takeIf { policy.allowsNavigation(it) }
        if (activeUrl != null && progress >= 100) {
            lastPageUrl = activeUrl
            openerUrl = null
            if (!pageReady) pageReady = true
            onStateChanged(this@CareerBrowserWebView)
            markFinishedOnce(activeUrl)
        }
    }

    init {
        WebView.setWebContentsDebuggingEnabled(false)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        if (Build.VERSION.SDK_INT >=
            30
        ) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        isLongClickable = true
        filterTouchesWhenObscured = true
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            safeBrowsingEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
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
        // Files are selected explicitly through Android. Camera/microphone/location remain denied.
        webChromeClient =
            object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

                override fun onProgressChanged(
                    view: WebView,
                    newProgress: Int,
                ) {
                    if (disposed) return
                    onStateChanged(this@CareerBrowserWebView)
                    if (newProgress >= 100) promoteLoadedIfReady()
                }

                override fun onReceivedTitle(
                    view: WebView,
                    title: String?,
                ) {
                    if (!disposed) onStateChanged(this@CareerBrowserWebView)
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message,
                ): Boolean {
                    if (disposed || !isUserGesture) return false
                    return onCreateTab(this@CareerBrowserWebView, resultMsg)
                }

                override fun onCloseWindow(window: WebView) {
                    if (!disposed) onCloseTab(this@CareerBrowserWebView)
                }

                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: WebChromeClient.FileChooserParams,
                ): Boolean = !disposed && onChooseFile(this@CareerBrowserWebView, filePathCallback, fileChooserParams)

                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.deny()
                }
            }
        setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (!disposed) {
                onDownload(CareerBrowserDownloadRequest(url, userAgent, contentDisposition, mimeType, this.url))
            }
        }
        webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    if (disposed) return true
                    // Ignore external schemes. File chooser content URIs still work for uploads.
                    val blocked = !CareerBrowserPolicy.allowsPage(request.url.toString())
                    if (blocked && request.isForMainFrame) onBlocked()
                    return blocked
                }

                override fun onPageStarted(
                    view: WebView,
                    url: String?,
                    favicon: Bitmap?,
                ) {
                    if (disposed) return
                    awaitingLoadStart = false
                    pageReady = false
                    pageFailed = false
                    documentSequence++
                    onDocumentChanged(this@CareerBrowserWebView)
                    onStarted()
                    onStateChanged(this@CareerBrowserWebView)
                    if (policy.allowsNavigation(url)) {
                        lastPageUrl = url
                        openerUrl = null
                    }
                    if (!CareerBrowserPolicy.allowsPage(url)) {
                        stopLoading()
                        onBlocked()
                    }
                }

                override fun onPageFinished(
                    view: WebView,
                    url: String?,
                ) {
                    if (disposed) return
                    val currentUrl = view.url
                    if (isCapturableBlankPopup && (url == null || url == "about:blank" || url == "about:srcdoc")) {
                        onStateChanged(this@CareerBrowserWebView)
                        markFinishedOnce(currentUrl)
                        return
                    }
                    val activeUrl =
                        url?.takeIf { it == currentUrl && policy.allowsNavigation(it) }
                            ?: currentUrl?.takeIf {
                                val sameDocument =
                                    url == null || url.substringBefore('#') == it.substringBefore('#')
                                policy.allowsNavigation(it) && (sameDocument || progress >= 100)
                            }
                            ?: return
                    // No main-frame interception or HTTP status handler: Chromium renders the response.
                    awaitingLoadStart = false
                    lastPageUrl = activeUrl
                    openerUrl = null
                    pageReady = !pageFailed
                    onStateChanged(this@CareerBrowserWebView)
                    markFinishedOnce(activeUrl)
                }

                override fun doUpdateVisitedHistory(
                    view: WebView,
                    url: String?,
                    isReload: Boolean,
                ) {
                    if (!disposed) {
                        if (policy.allowsNavigation(url)) {
                            lastPageUrl = url
                            openerUrl = null
                        }
                        onStateChanged(this@CareerBrowserWebView)
                        promoteLoadedIfReady(url)
                    }
                }

                override fun onReceivedSslError(
                    view: WebView,
                    handler: SslErrorHandler,
                    error: SslError,
                ) {
                    handler.cancel()
                    if (!disposed && error.url == view.url) {
                        pageFailed = true
                        onBlocked()
                    }
                }

                override fun onFormResubmission(
                    view: WebView,
                    dontResend: Message,
                    resend: Message,
                ) {
                    // Reload must never silently repeat a login, reservation or other submitted form.
                    dontResend.sendToTarget()
                    if (!disposed) onResubmissionRequired()
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (disposed || !request.isForMainFrame) return
                    if (error.errorCode == ERROR_UNKNOWN) return
                    val currentUrl = view.url
                    if (currentUrl == null || request.url?.toString() == currentUrl) {
                        pageFailed = true
                    }
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView,
                    handler: HttpAuthHandler,
                    host: String?,
                    realm: String?,
                ) {
                    handler.cancel()
                    if (!disposed) onBlocked()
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
                        onGone(this@CareerBrowserWebView)
                    }
                    return true
                }
            }
    }

    fun start() {
        if (disposed || started) return
        started = true
        CareerBrowserLease.acquire(this) {
            if (disposed) {
                CareerBrowserLease.release(this)
                return@acquire
            }
            leased = true
            runCatching {
                clearCache(true)
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    setAcceptThirdPartyCookies(this@CareerBrowserWebView, false)
                    removeAllCookies {
                        runCatching {
                            flush()
                            if (!disposed) loadUrl(policy.loginUrl.toString())
                        }.onFailure { if (!disposed) onBlocked() }
                    }
                }
            }.onFailure { if (!disposed) onBlocked() }
        }
    }

    /** A popup joins its root's lease without clearing cookies, storage or cache. */
    internal fun joinSession() {
        check(!started && !disposed)
        started = true
        sessionChild = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
    }

    fun reloadCurrentPage() {
        if (disposed || (!leased && !sessionChild)) return
        awaitingLoadStart = true
        pageReady = false
        finishedSequence = -1L
        reload()
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        pageReady = false
        documentSequence++
        onDocumentChanged(this)
        runCatching { stopLoading() }
        runCatching { clearHistory() }
        if (leased) {
            runCatching { clearCache(true) }
            runCatching { WebStorage.getInstance().deleteAllData() }
        }
        runCatching { (parent as? ViewGroup)?.removeView(this) }
        runCatching { destroy() }
        CareerBrowserLease.cancel(this)
        if (leased) {
            val cookies = CookieManager.getInstance()
            cookies.removeAllCookies {
                // Keep the next session waiting until this session's cookie removal completes.
                runCatching { cookies.flush() }.onSuccess { CareerBrowserLease.release(this) }
            }
        }
    }
}
