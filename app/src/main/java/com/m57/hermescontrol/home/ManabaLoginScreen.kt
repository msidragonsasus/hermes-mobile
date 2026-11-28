package com.m57.hermescontrol.home

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation3.runtime.NavKey
import com.m57.hermescontrol.HermesControlApp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.career.CareerBrowserLease
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.PrimaryPillButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.net.URI

internal const val MANABA_DEFAULT_URL = "https://manaba.hit-u.ac.jp/ct/home"

/** In-app manaba sign-in. [url] is the configured manaba home; only https is ever loaded. */
@Serializable
data class ManabaLoginKey(
    val url: String? = null,
) : NavKey

/**
 * The first check after sign-in must outlive this screen, which closes on success. Lazy so the
 * file's pure helpers load without an Android main dispatcher (JVM unit tests).
 */
private val manabaSyncScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

internal fun manabaStartUrl(value: String?): String =
    value
        ?.trim()
        ?.takeIf { raw ->
            runCatching { URI(raw).let { it.scheme == "https" && it.host != null && it.userInfo == null } }
                .getOrDefault(false)
        }
        ?: MANABA_DEFAULT_URL

/**
 * Whether [currentUrl] is a signed-in manaba page: same host as the configured manaba,
 * under `/ct/`, with no password field on the page (an SSO form is not a manaba page).
 */
internal fun manabaLooksLoggedIn(
    manabaHost: String,
    currentUrl: String?,
    hasPasswordInput: Boolean,
): Boolean {
    val uri = currentUrl?.let { runCatching { URI(it) }.getOrNull() } ?: return false
    return uri.scheme == "https" && uri.host.equals(manabaHost, ignoreCase = true) &&
        uri.path.orEmpty().startsWith("/ct/") && !hasPasswordInput
}

/** `Cookie` header strings → one payload per name, scoped to the manaba host. Values never logged. */
internal fun manabaCookiesFromHeaders(
    manabaHost: String,
    headers: List<String?>,
): List<ManabaCookiePayload> {
    val byName = LinkedHashMap<String, ManabaCookiePayload>()
    headers.filterNotNull().forEach { header ->
        header.split(';').forEach { part ->
            val index = part.indexOf('=')
            if (index <= 0) return@forEach
            val name = part.substring(0, index).trim()
            val value = part.substring(index + 1).trim()
            if (name.isEmpty() || name in byName) return@forEach
            byName[name] = ManabaCookiePayload(name = name, value = value, domain = manabaHost, path = "/", secure = true)
        }
    }
    return byName.values.toList()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ManabaLoginScreen(key: ManabaLoginKey) {
    val context = LocalContext.current
    val app = context.applicationContext as HermesControlApp
    val auth by AuthManager.contextFlow.collectAsState()
    val epoch by AuthManager.connectionEpoch.collectAsState()
    val scope = remember(auth, epoch) { AppScope.connectionKey() }
    val todayPlan = rememberTodayPlanState(scope, app.homeRepository)
    val spacing = LocalSpacing.current
    val coroutine = rememberCoroutineScope()
    val startUrl = remember(key) { manabaStartUrl(key.url) }
    val manabaHost = remember(startUrl) { URI(startUrl).host }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf<String?>(null) }
    var hasPasswordInput by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(false) }
    val looksLoggedIn = manabaLooksLoggedIn(manabaHost, currentUrl, hasPasswordInput)

    fun complete() {
        val url = currentUrl ?: startUrl
        busy = true
        error = null
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val cookies =
            manabaCookiesFromHeaders(
                manabaHost,
                listOf(
                    cookieManager.getCookie(url),
                    cookieManager.getCookie("https://$manabaHost/ct/home_library_query"),
                    cookieManager.getCookie("https://$manabaHost/"),
                ),
            )
        coroutine.launch {
            val result =
                if (cookies.isEmpty()) {
                    Result.failure(IllegalStateException("no_cookies"))
                } else {
                    todayPlan.saveManabaSession(url, cookies)
                }
            busy = false
            result
                .onSuccess {
                    manabaSyncScope.launch { todayPlan.refresh() }
                    NavigationController.goBack()
                }.onFailure {
                    error = "まだ manaba のホームに到達できていません。大学ログインを完了してからもう一度お試しください。"
                }
        }
    }

    HermesScaffold(
        title = { Text("manaba ログイン") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        pinTopBar = true,
        showRefreshAction = false,
        actions = {
            IconButton(onClick = { webView?.reload() }, enabled = webView != null && !busy) {
                Icon(Icons.Outlined.Refresh, contentDescription = "再読み込み")
            }
        },
    ) {
        Column(Modifier.fillMaxSize().testTag("manaba_login")) {
            if (progress) LinearProgressIndicator(Modifier.fillMaxWidth())
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    WebView.setWebContentsDebuggingEnabled(false)
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.safeBrowsingEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        webViewClient =
                            object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val allowed = request.url.scheme == "https"
                                    if (!allowed) blocked = true
                                    return !allowed
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String?,
                                    favicon: Bitmap?,
                                ) {
                                    progress = true
                                    currentUrl = url
                                    hasPasswordInput = true
                                }

                                override fun onPageFinished(
                                    view: WebView,
                                    url: String?,
                                ) {
                                    progress = false
                                    currentUrl = url
                                    view.evaluateJavascript(
                                        "(function(){ return !document.querySelector('input[type=\"password\"]'); })()",
                                    ) { value -> hasPasswordInput = value != "true" }
                                }
                            }
                        val view = this
                        webView = view
                        CareerBrowserLease.acquire(view) {
                            view.tag = MANABA_LEASED
                            // A fresh session: never inherit another browser's cookies.
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(view, true)
                                removeAllCookies {
                                    flush()
                                    if (webView === view) view.loadUrl(startUrl)
                                }
                            }
                        }
                    }
                },
                onRelease = { view ->
                    if (webView === view) webView = null
                    runCatching { view.stopLoading() }
                    runCatching { view.destroy() }
                    CareerBrowserLease.cancel(view)
                    if (view.tag == MANABA_LEASED) {
                        // The server keeps the session; the device WebView does not.
                        val cookies = CookieManager.getInstance()
                        cookies.removeAllCookies {
                            runCatching { cookies.flush() }
                            CareerBrowserLease.release(view)
                        }
                    }
                },
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    // HermesScaffold already insets its content above the navigation bar.
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = spacing.lg, vertical = spacing.md),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                error?.let { InlineNotice(text = it, tone = NoticeTone.Error) }
                if (blocked && error == null) {
                    InlineNotice(text = "https 以外のページは開きません。", tone = NoticeTone.Info)
                }
                Text(
                    text =
                        when {
                            busy -> "サーバー側でセッションを確認しています…"
                            looksLoggedIn -> "manaba の画面を確認しました。連携を完了できます"
                            else -> "ログインして manaba のホーム画面が表示されたら下のボタンを押してください"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (looksLoggedIn) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
                PrimaryPillButton(
                    onClick = ::complete,
                    enabled = !busy && currentUrl != null,
                    modifier = Modifier.fillMaxWidth().testTag("manaba_login_complete"),
                ) {
                    Text(if (busy) "確認中…" else "ログイン完了して連携")
                }
            }
        }
    }
}

private const val MANABA_LEASED = "manaba_leased"
