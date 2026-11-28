package com.m57.hermescontrol.home

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation3.runtime.NavKey
import com.m57.hermescontrol.HermesControlApp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.career.CareerBrowserLease
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.PrimaryPillButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import retrofit2.HttpException
import java.io.IOException
import java.net.URI

internal const val MANABA_DEFAULT_URL = "https://manaba.hit-u.ac.jp/ct/home"

private enum class ManabaLoginMode { AUTO, BROWSER }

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

internal fun manabaPageOrigin(value: String?): String? {
    val uri = value?.let { runCatching { URI(it) }.getOrNull() } ?: return null
    val host = uri.host ?: return null
    if (uri.scheme != "https") return null
    return if (uri.port > 0 && uri.port != 443) "https://$host:${uri.port}" else "https://$host"
}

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

internal fun manabaErrorMessage(
    error: Throwable,
    looksLoggedIn: Boolean,
): String {
    if (error.message == "no_cookies") {
        return "ログイン情報（Cookie）を取得できませんでした。再読み込みしてログインし直してください。"
    }
    if (error is IOException) {
        return "Hermesサーバーに接続できませんでした。通信状態を確認してください。"
    }
    if (error is HttpException) {
        val status = error.code()
        val code = error.errorCode()
        return when {
            code == "manaba_auto_login_failed" -> {
                "自動ログインに失敗しました。ID・パスワードを確認するか、ブラウザ画面でログインしてください。"
            }

            code == "manaba_mfa_required" -> {
                "追加認証（多要素認証）が必要なため自動ログインを完了できませんでした。ブラウザ画面でログインしてください。"
            }

            code == "manaba_login_not_confirmed" -> {
                if (looksLoggedIn) {
                    "サーバー側でmanabaのログイン状態を確認できませんでした。時間をおいて再試行するか、自動ログイン設定をお試しください。"
                } else {
                    "まだ manaba のホームに到達できていません。大学ログインを完了してからもう一度お試しください。"
                }
            }

            code in setOf("setup_required", "setup_changed") -> {
                "manabaのURL設定が未保存または変更されました。ホーム設定を確認してください。"
            }

            code == "credentials_required" -> {
                "自動ログイン用のID・パスワードが未保存です。下から入力して保存してください。"
            }

            code in setOf("invalid_manaba_session", "invalid_manaba_credentials") -> {
                "入力またはログイン情報の形式を確認してください。"
            }

            status in setOf(401, 403) -> {
                "Hermesサーバーへのログインを確認してください。"
            }

            status in setOf(500, 503) ||
                code in
                setOf(
                    "manaba_verify_unavailable",
                    "manaba_browser_unavailable",
                    "secret_store_unavailable",
                    "secret_unavailable",
                    "secret_save_failed",
                ) -> {
                "サーバー側でmanabaの確認・ログイン処理を実行できませんでした。時間をおいて再試行してください。"
            }

            else -> {
                "manabaの連携に失敗しました。もう一度お試しください。"
            }
        }
    }
    return "manabaの連携に失敗しました。もう一度お試しください。"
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
    val credentialStore = remember(context, scope) { ManabaCredentialStore(context, scope) }
    val spacing = LocalSpacing.current
    val coroutine = rememberCoroutineScope()
    val startUrl = remember(key) { manabaStartUrl(key.url) }
    val manabaHost = remember(startUrl) { URI(startUrl).host }

    var mode by remember { mutableStateOf(ManabaLoginMode.AUTO) }
    var loginId by rememberSaveable(startUrl) { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var statusLoaded by remember(scope, startUrl) { mutableStateOf(false) }
    var credentialsSaved by remember(scope, startUrl) { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var autoLoginRan by remember(scope, startUrl) { mutableStateOf(false) }

    var webView by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf<String?>(null) }
    var hasPasswordInput by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(false) }
    var lastAutoFilledPage by remember { mutableStateOf<String?>(null) }
    var lastAutoCompletedPage by remember { mutableStateOf<String?>(null) }
    val looksLoggedIn = manabaLooksLoggedIn(manabaHost, currentUrl, hasPasswordInput)

    fun finishSuccess() {
        manabaSyncScope.launch { todayPlan.refresh() }
        NavigationController.goBack()
    }

    fun autoLoginWithSaved() {
        if (busy) return
        busy = true
        error = null
        statusMessage = "保存済みのID・パスワードで自動ログインしています…"
        coroutine.launch {
            val result = todayPlan.autoLoginManaba()
            busy = false
            result
                .onSuccess { finishSuccess() }
                .onFailure {
                    statusMessage = null
                    error = manabaErrorMessage(it, looksLoggedIn = false)
                }
        }
    }

    fun submitCredentials() {
        val submittedId = loginId.trim()
        val submittedPassword = password
        if (busy || submittedId.isEmpty() || submittedPassword.isEmpty()) return
        busy = true
        error = null
        statusMessage = "ログインしてセッションを確認しています…"
        coroutine.launch {
            val result = todayPlan.saveManabaCredentials(submittedId, submittedPassword)
            if (result.isSuccess) {
                runCatching { credentialStore.save(manabaHost, submittedId, submittedPassword) }
                password = ""
                busy = false
                finishSuccess()
            } else {
                busy = false
                statusMessage = null
                error = result.exceptionOrNull()?.let { manabaErrorMessage(it, looksLoggedIn = false) }
            }
        }
    }

    fun clearSavedCredentials() {
        if (busy) return
        busy = true
        error = null
        statusMessage = "保存したログイン情報を削除しています…"
        coroutine.launch {
            val result = todayPlan.deleteManabaCredentials()
            busy = false
            result
                .onSuccess {
                    runCatching { credentialStore.clear(manabaHost) }
                    credentialsSaved = false
                    password = ""
                    statusMessage = "保存したログイン情報を削除しました。"
                }.onFailure {
                    statusMessage = null
                    error = manabaErrorMessage(it, looksLoggedIn = false)
                }
        }
    }

    fun completeBrowserSession() {
        val url = currentUrl ?: startUrl
        if (busy) return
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
                .onSuccess { finishSuccess() }
                .onFailure {
                    error = manabaErrorMessage(it, looksLoggedIn = looksLoggedIn)
                }
        }
    }

    LaunchedEffect(scope, startUrl) {
        val localId = runCatching { credentialStore.savedLoginId(manabaHost) }.getOrNull()
        if (!localId.isNullOrBlank() && loginId.isBlank()) {
            loginId = localId
        }
        todayPlan.loadManabaStatus().onSuccess { st ->
            credentialsSaved = st.credentials_saved
            statusLoaded = true
            if (st.credentials_saved && !autoLoginRan && mode == ManabaLoginMode.AUTO) {
                autoLoginRan = true
                busy = true
                statusMessage = "保存済みのID・パスワードで自動ログインしています…"
                val result = todayPlan.autoLoginManaba()
                busy = false
                result
                    .onSuccess { finishSuccess() }
                    .onFailure {
                        statusMessage = null
                        error = manabaErrorMessage(it, looksLoggedIn = false)
                    }
            }
        }.onFailure {
            statusLoaded = true
        }
    }

    LaunchedEffect(mode, currentUrl, hasPasswordInput) {
        val pageUrl = currentUrl
        if (mode == ManabaLoginMode.BROWSER && pageUrl != null && hasPasswordInput && pageUrl != lastAutoFilledPage) {
            val pageOrigin = manabaPageOrigin(pageUrl) ?: return@LaunchedEffect
            lastAutoFilledPage = pageUrl
            runCatching {
                credentialStore.read(manabaHost)?.use { creds ->
                    webView?.evaluateJavascript(manabaFillScript(pageOrigin, creds, autoSubmit = true), null)
                }
            }
        }
    }

    LaunchedEffect(mode, looksLoggedIn, currentUrl) {
        val pageUrl = currentUrl
        if (mode == ManabaLoginMode.BROWSER && looksLoggedIn && !busy && pageUrl != null && pageUrl != lastAutoCompletedPage) {
            lastAutoCompletedPage = pageUrl
            completeBrowserSession()
        }
    }

    HermesScaffold(
        title = { Text("manaba ログイン") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        pinTopBar = true,
        showRefreshAction = false,
        actions = {
            if (mode == ManabaLoginMode.BROWSER) {
                IconButton(onClick = { webView?.reload() }, enabled = webView != null && !busy) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "再読み込み")
                }
            }
        },
    ) {
        if (mode == ManabaLoginMode.AUTO) {
            Column(
                Modifier
                    .fillMaxSize()
                    .testTag("manaba_login"),
            ) {
                if (!statusLoaded || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .padding(horizontal = spacing.lg, vertical = spacing.md),
                    verticalArrangement = Arrangement.spacedBy(spacing.md),
                ) {
                    Text(
                        text = "大学ID・パスワードを暗号化して保存すると、セッション切れ時も自動で再ログインします。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    error?.let { InlineNotice(text = it, tone = NoticeTone.Error) }
                    statusMessage?.takeIf { error == null }?.let {
                        InlineNotice(text = it, tone = NoticeTone.Info)
                    }
                    HermesTextField(
                        value = loginId,
                        onValueChange = {
                            loginId = it
                            error = null
                        },
                        label = { Text("ログインID") },
                        placeholder = { Text("一橋認証ID") },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                    )
                    HermesTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            error = null
                        },
                        label = { Text("パスワード") },
                        supportingText =
                            if (credentialsSaved && password.isEmpty()) {
                                { Text("サーバーに暗号化保存済みです（変更するときのみ入力）") }
                            } else {
                                null
                            },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                    )
                    PrimaryPillButton(
                        onClick = ::submitCredentials,
                        enabled = !busy && loginId.isNotBlank() && password.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().testTag("manaba_auto_login_submit"),
                    ) {
                        Text(if (busy) "ログイン確認中…" else "保存して自動ログイン")
                    }
                    if (credentialsSaved) {
                        TextButton(
                            onClick = ::autoLoginWithSaved,
                            enabled = !busy,
                            shapes = ButtonDefaults.shapes(),
                        ) { Text("保存済み情報で今すぐログイン") }
                        TextButton(
                            onClick = ::clearSavedCredentials,
                            enabled = !busy,
                            shapes = ButtonDefaults.shapes(),
                        ) { Text("保存したID・パスワードを削除") }
                    }
                    TextButton(
                        onClick = {
                            error = null
                            statusMessage = null
                            mode = ManabaLoginMode.BROWSER
                        },
                        enabled = !busy,
                        shapes = ButtonDefaults.shapes(),
                    ) { Text("ブラウザ画面で手動ログインする") }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().testTag("manaba_login")) {
                if (progress) LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { ctx ->
                        WebView.setWebContentsDebuggingEnabled(false)
                        WebView(ctx).apply {
                            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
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
                    val statusText =
                        when {
                            busy -> "サーバー側でセッションを確認しています…"
                            error != null -> null
                            looksLoggedIn -> "manaba の画面を確認しました。自動で連携しています…"
                            else -> "ログインして manaba のホーム画面が表示されると自動で連携します"
                        }
                    statusText?.let { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                if (looksLoggedIn) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                    PrimaryPillButton(
                        onClick = ::completeBrowserSession,
                        enabled = !busy && currentUrl != null,
                        modifier = Modifier.fillMaxWidth().testTag("manaba_login_complete"),
                    ) {
                        Text(
                            when {
                                busy -> "確認中…"
                                error != null -> "もう一度連携する"
                                else -> "ログイン完了して連携"
                            },
                        )
                    }
                    TextButton(
                        onClick = {
                            error = null
                            mode = ManabaLoginMode.AUTO
                        },
                        enabled = !busy,
                        shapes = ButtonDefaults.shapes(),
                    ) { Text("ID・パスワードで自動ログインする") }
                }
            }
        }
    }
}

private const val MANABA_LEASED = "manaba_leased"
