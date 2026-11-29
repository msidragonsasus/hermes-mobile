package com.m57.hermescontrol.botscreen

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonPrimitive
import okio.ByteString.Companion.decodeBase64
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.coroutines.resume

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
private class BotScreenWebView(
    context: Context,
    scope: CoroutineScope,
    private val stream: BotScreenStream,
    private val onConnected: () -> Unit,
) : WebView(context) {
    private val ready = CompletableDeferred<Unit>()
    private var reading: Job? = null
    private var canControl = false
    private var background = ""
    private var released = false
    private val ime = context.getSystemService(InputMethodManager::class.java)

    init {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        isFocusableInTouchMode = true
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setDownloadListener { _, _, _, _, _ -> }
        setOnLongClickListener { true }
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            domStorageEnabled = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setGeolocationEnabled(false)
        }
        webChromeClient =
            object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()

                // The bundled client has no diagnostic console in the app.
                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
            }
        webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean = true

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse = localAsset(request)

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    stream.fail()
                    return true
                }
            }
        addJavascriptInterface(Host(), "BotScreenHost")
        loadUrl("https://$HOST/index.html")
        reading =
            scope.launch {
                ready.await()
                while (true) {
                    val first = stream.frames.receiveCatching().getOrNull() ?: break
                    val frames =
                        buildList {
                            add(first.base64())
                            repeat(3) {
                                val next = stream.frames.tryReceive().getOrNull() ?: return@buildList
                                add(next.base64())
                            }
                        }
                    val payload = frames.joinToString(prefix = "[", postfix = "]") { JsonPrimitive(it).toString() }
                    // Wait for the renderer before posting another batch to the WebView.
                    val delivered =
                        suspendCancellableCoroutine { continuation ->
                            evaluateJavascript("window.hermesBotScreen.receive($payload)") {
                                continuation.resume(it == "true")
                            }
                        }
                    if (!delivered) {
                        stream.fail()
                        break
                    }
                }
            }
    }

    private inner class Host {
        @JavascriptInterface
        fun ready() {
            post {
                if (!released && ready.complete(Unit)) applyAppearance()
            }
        }

        @JavascriptInterface
        fun connected() {
            post { if (!released) onConnected() }
        }

        @JavascriptInterface
        fun send(encoded: String) {
            val bytes = encoded.takeIf { it.length <= 16_384 }?.decodeBase64()
            if (bytes == null || !stream.send(bytes)) stream.fail()
        }

        @JavascriptInterface
        fun failed() = stream.fail()
    }

    private fun localAsset(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        val path = uri.encodedPath?.removePrefix("/").orEmpty()
        val mime = botScreenAssetMime(path)
        if (mime != null && uri.scheme == "https" && uri.host == HOST && uri.port == -1 &&
            uri.encodedUserInfo == null && uri.encodedQuery == null && request.method == "GET" &&
            (!request.isForMainFrame || path == "index.html")
        ) {
            try {
                return WebResourceResponse(mime, "UTF-8", context.assets.open("botscreen/$path"))
            } catch (_: IOException) {
                // Missing local file, never fall through to a network fetch.
            }
        }
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not Found",
            emptyMap(),
            ByteArrayInputStream(byteArrayOf()),
        )
    }

    fun update(
        canControl: Boolean,
        backgroundArgb: Int,
    ) {
        val css = "#%06x".format(backgroundArgb and 0xffffff)
        if (css == background && this.canControl == canControl) return
        if (!canControl && this.canControl) ime?.hideSoftInputFromWindow(windowToken, 0)
        this.canControl = canControl
        background = css
        setBackgroundColor(backgroundArgb)
        if (ready.isCompleted) applyAppearance()
    }

    private fun applyAppearance() {
        evaluateJavascript(
            "window.hermesBotScreen.control($canControl);window.hermesBotScreen.background(${JsonPrimitive(
                background,
            )})",
            null,
        )
    }

    fun openKeyboard() {
        if (!canControl || !ready.isCompleted) return
        requestFocus()
        evaluateJavascript("window.hermesBotScreen.focusKeyboard()") {
            if (!released && canControl && it == "true") ime?.showSoftInput(this, 0)
        }
    }

    fun release() {
        released = true
        reading?.cancel()
        if (canControl) ime?.hideSoftInputFromWindow(windowToken, 0)
        removeJavascriptInterface("BotScreenHost")
        stopLoading()
        destroy()
    }

    private companion object {
        const val HOST = "botscreen.hermes.invalid"
    }
}

private val MODULE = Regex("(?:core|vendor/pako)/(?:[\\w-]+/)*[\\w-]+\\.js")

internal fun botScreenAssetMime(path: String): String? =
    when {
        path == "index.html" -> "text/html"
        path == "viewer.css" -> "text/css"
        path == "init.js" || path == "viewer.js" || MODULE.matches(path) -> "application/javascript"
        else -> null
    }

@Composable
internal fun BotScreenDisplay(
    stream: BotScreenStream,
    canControl: Boolean,
    modifier: Modifier = Modifier,
    onKeyboard: ((() -> Unit)?) -> Unit,
    onConnected: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val latestConnected = rememberUpdatedState(onConnected)
    val background = MaterialTheme.colorScheme.surface.toArgb()
    val context = LocalContext.current
    AndroidView(
        modifier = modifier.clipToBounds(),
        factory = {
            BotScreenWebView(context, scope, stream) { latestConnected.value() }
                .also { view -> onKeyboard(view::openKeyboard) }
        },
        update = { it.update(canControl, background) },
        onRelease = {
            onKeyboard(null)
            it.release()
        },
    )
}
