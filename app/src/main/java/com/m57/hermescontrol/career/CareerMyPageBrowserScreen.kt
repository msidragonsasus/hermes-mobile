package com.m57.hermescontrol.career

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.EmptyState
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

private enum class BrowserCredentialState { CHECKING, AVAILABLE, FORGOTTEN, UNAVAILABLE }

private class BrowserFillTarget(
    val browser: CareerBrowserWebView,
    val sequence: Long,
    val url: String,
    val origin: String,
)

private class BrowserCaptureTarget(
    val browser: CareerBrowserWebView,
    val sequence: Long,
    val documentUrl: String,
    val sourceUrl: String,
)

/** Navigation holds only entity IDs; neither URLs nor secrets are serialized. */
@Composable
fun CareerMyPageBrowserScreen(key: CareerMyPageBrowserKey) {
    val context = LocalContext.current
    val connectionScope = remember(key) { careerScope() }
    val repository = remember(key) { CareerCompanyRepository(connectionScope) }
    val dataRepository = remember(connectionScope) { CareerCompanyDataRepository(connectionScope) }
    val credentials = remember(key) { CareerBrowserCredentialStore(context, connectionScope) }
    val coroutineScope = rememberCoroutineScope()
    var detail by remember(key) { mutableStateOf<CareerCompanyDetail?>(null) }
    var metadataReady by remember(key) { mutableStateOf(false) }
    var authoritative by remember(key) { mutableStateOf(false) }
    var status by remember(key) { mutableStateOf("マイページを読み込んでいます…") }
    var scopeInvalid by remember(key) { mutableStateOf(false) }
    var view by remember(key) { mutableStateOf<CareerBrowserWebView?>(null) }
    var browserHost by remember(key) { mutableStateOf<CareerBrowserHost?>(null) }
    var tabLabels by remember(key) { mutableStateOf<List<Pair<CareerBrowserWebView, String>>>(emptyList()) }
    var activeOrigin by remember(key) { mutableStateOf<String?>(null) }
    var pageProgress by remember(key) { mutableIntStateOf(100) }
    var pageRevision by remember(key) { mutableIntStateOf(0) }
    var rendererRevision by remember(key) { mutableIntStateOf(0) }
    var restoreUrl by remember(key) { mutableStateOf<String?>(null) }
    var openedUrl by remember(key) { mutableStateOf<String?>(null) }
    var pageCapture by remember(key) { mutableStateOf<CareerCompanyDataDraft?>(null) }
    var pickerPending by rememberSaveable(key) { mutableStateOf(false) }
    var chooserReference by remember(key) { mutableStateOf<CareerBrowserFileChooser?>(null) }
    var deferredPickerResult by remember(key) { mutableStateOf<ActivityResult?>(null) }
    val pickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val chooser = chooserReference
            if (chooser != null) chooser.onResult(it.resultCode, it.data) else deferredPickerResult = it
        }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var foreground by remember(key) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var action by remember(key) { mutableStateOf<Job?>(null) }
    var credentialState by remember(key) { mutableStateOf(BrowserCredentialState.CHECKING) }
    var credentialFailure by remember(key) { mutableStateOf<String?>(null) }
    var confirmation by remember(key) { mutableStateOf<BrowserFillTarget?>(null) }
    var forgetConfirmation by remember(key) { mutableStateOf(false) }
    var statusDetails by remember(key) { mutableStateOf(false) }
    var closing by remember(key) { mutableStateOf(false) }

    fun scopeCurrent(): Boolean = !scopeInvalid && connectionScope == careerScope() && AuthManager.isGatedMode()

    val fileChooser =
        remember(key, context) {
            CareerBrowserFileChooser(
                context = context,
                launch = { pickerLauncher.launch(it) },
                isOwnerCurrent = { owner, sequence ->
                    owner === (browserHost?.activeBrowser ?: view) && !owner.isDisposed &&
                        owner.documentSequence == sequence && scopeCurrent()
                },
                initiallyAwaitingResult = pickerPending,
                onAwaitingResultChanged = { pickerPending = it },
            )
        }
    DisposableEffect(fileChooser) {
        chooserReference = fileChooser
        deferredPickerResult?.let {
            deferredPickerResult = null
            fileChooser.onResult(it.resultCode, it.data)
        }
        onDispose {
            fileChooser.close()
            if (chooserReference === fileChooser) chooserReference = null
        }
    }

    fun cancelAction() {
        action?.cancel()
        action = null
        confirmation = null
    }

    fun disposeBrowser() {
        cancelAction()
        fileChooser.cancel()
        val host = browserHost
        browserHost = null
        view = null
        tabLabels = emptyList()
        activeOrigin = null
        pageProgress = 100
        pageCapture = null
        host?.disposeBrowser()
    }

    fun validateScope(): Boolean {
        if (scopeCurrent()) return true
        if (!scopeInvalid) {
            scopeInvalid = true
            status = "接続先またはプロフィールが変わりました。"
            disposeBrowser()
        }
        return false
    }

    fun openUrl(value: CareerCompanyDetail): String? =
        if (key.linkId == null) {
            value.mypage?.portal_url
        } else {
            value.links
                .firstOrNull { it.id == key.linkId && it.data.text("type") == "MyPage" }
                ?.data
                ?.text("url")
        }

    LaunchedEffect(key) {
        // Render a cached portal immediately. Refresh only metadata to detect server-side credential changes.
        val local = CareerLocalStore(context, connectionScope)
        val json = Json { ignoreUnknownKeys = true }
        try {
            detail = local.companyCache(key.companyId)?.let { json.decodeFromString<CareerCompanyDetail>(it) }
            openedUrl = detail?.let(::openUrl)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
        try {
            val fresh = withTimeoutOrNull(if (detail == null) 10_000 else 2_000) { repository.company(key.companyId) }
            if (fresh != null && validateScope()) {
                detail = fresh
                authoritative = true
                openedUrl = openUrl(fresh)
                local.saveCompanyCache(key.companyId, json.encodeToString(fresh))
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
        if (detail == null) status = "企業の接続情報を取得できませんでした。"
        metadataReady = true
    }
    LaunchedEffect(connectionScope) {
        while (validateScope()) delay(250)
    }

    val registered = detail?.mypage
    val registeredPolicy = remember(registered?.portal_url) { CareerBrowserPolicy.create(registered?.portal_url) }
    val version = registered?.connection_version ?: 0

    suspend fun loadCredentials(restoreForgotten: Boolean) {
        val policy = registeredPolicy
        val companyId = key.companyId
        credentialFailure = null
        try {
            if (policy != null && version > 0 && scopeCurrent()) {
                val local =
                    credentials.read(companyId).use {
                        it?.matches(policy.loginUrl.host, version, authoritative) == true
                    }
                if (local) {
                    credentialState = BrowserCredentialState.AVAILABLE
                    return
                }
                if (!restoreForgotten && credentials.wasForgotten(companyId)) {
                    credentialState = BrowserCredentialState.FORGOTTEN
                    return
                }
                val source = CareerBrowserCredentialSource(connectionScope)
                if (source.importCredentials(companyId, version, policy) {
                        scopeCurrent() && credentials.saveImported(companyId, it, restoreForgotten, authoritative)
                    }
                ) {
                    credentialState = BrowserCredentialState.AVAILABLE
                    return
                }
                credentialFailure =
                    source.lastFailure?.userMessage ?: "端末のログイン情報を保存できませんでした。"
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.w("CareerBrowser", "Credential load failed: ${error::class.java.simpleName}")
            if (credentialFailure == null) {
                credentialFailure = "端末のログイン情報を読み込めませんでした。"
            }
        }
        credentialState = BrowserCredentialState.UNAVAILABLE
    }

    LaunchedEffect(metadataReady) {
        if (metadataReady) loadCredentials(restoreForgotten = false)
    }

    fun close() {
        if (closing) return
        closing = true
        disposeBrowser()
        NavigationController.goBackFrom(key)
    }

    fun back() {
        if (closing) return
        val browser = browserHost?.activeBrowser ?: view
        if (browser != null && !browser.isDisposed && browser.canGoBack()) {
            browser.goBack()
        } else if (browser != null && browserHost?.closeTab(browser) == true) {
            status = "元のタブに戻りました。"
        } else {
            close()
        }
    }
    BackHandler { back() }

    fun activeBrowser(): CareerBrowserWebView? {
        // Subscribe callers in composition to both tab switches and document readiness transitions.
        if (pageRevision < 0) return null
        val selected = view
        return browserHost?.activeBrowser ?: selected
    }

    fun target(): BrowserFillTarget? {
        val browser = activeBrowser()?.takeIf { !it.isDisposed && it.pageReady } ?: return null
        val url = browser.url ?: return null
        val origin = careerBrowserDisplayOrigin(url) ?: return null
        if (!foreground || closing || !scopeCurrent()) return null
        return BrowserFillTarget(browser, browser.documentSequence, url, origin)
    }

    fun isCurrent(target: BrowserFillTarget): Boolean =
        foreground && !closing && scopeCurrent() && activeBrowser() === target.browser &&
            !target.browser.isDisposed && target.browser.pageReady &&
            target.browser.documentSequence == target.sequence && target.browser.url == target.url

    fun captureTarget(): BrowserCaptureTarget? {
        val browser = activeBrowser()?.takeIf { it.isCapturablePageReady } ?: return null
        val documentUrl = browser.url ?: return null
        val sourceUrl = browser.captureSourceUrl() ?: return null
        if (careerCompanyDataSourceUrl(sourceUrl, excerpt = true) == null) return null
        if (!foreground || closing || !scopeCurrent()) return null
        return BrowserCaptureTarget(browser, browser.documentSequence, documentUrl, sourceUrl)
    }

    fun isCurrentCapture(target: BrowserCaptureTarget): Boolean =
        foreground && !closing && scopeCurrent() && activeBrowser() === target.browser &&
            !target.browser.isDisposed && target.browser.isCapturablePageReady &&
            target.browser.documentSequence == target.sequence && target.browser.url == target.documentUrl

    suspend fun fill(
        target: BrowserFillTarget,
        manual: Boolean,
    ): Boolean {
        if (!isCurrent(target)) return false
        if (manual && credentialState != BrowserCredentialState.AVAILABLE) {
            status = "端末に保存するログイン情報を取得中…"
            loadCredentials(restoreForgotten = true)
        }
        if (!isCurrent(target)) return false
        if (credentialState != BrowserCredentialState.AVAILABLE) {
            if (manual) status = credentialFailure ?: "保存済みのログイン情報を取得できません。"
            return false
        }
        val registeredHost = registeredPolicy?.loginUrl?.host ?: return false
        val url = CareerBrowserPolicy.parse(target.url) ?: return false
        if (!manual && !careerBrowserAllowsAutomaticFill(registeredHost, url)) return false
        val result =
            credentials.read(key.companyId).use { saved ->
                if (saved == null || !saved.matches(registeredHost, version, authoritative) ||
                    !isCurrent(target)
                ) {
                    return false
                }
                target.browser.evaluateCareerBrowserScript(
                    careerBrowserFillScript(target.origin, saved, overwrite = manual),
                )
            }
        if (isCurrent(target)) {
            if (result == "true") {
                status = "ログイン情報を入力しました。"
            } else if (manual) {
                status = "入力できるログイン欄が見つかりません。"
            }
        }
        return result == "true"
    }

    fun launchAction(
        errorMessage: String,
        block: suspend () -> Unit,
    ) {
        if (action != null) return
        // Queue the action so its handle is installed before a synchronous completion.
        action =
            coroutineScope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    status = errorMessage
                } finally {
                    val ownJob = coroutineContext[Job]
                    if (action === ownJob) action = null
                }
            }
        action?.start()
    }

    fun capturePage(sendToChat: Boolean = false) {
        if (!validateScope()) return
        val document = captureTarget()
        if (document == null) {
            status = "ページの読み込みが完了してからお試しください。"
            return
        }
        launchAction("このページの本文を取得できませんでした。") {
            val draft =
                document.browser.captureCompanyPage(sourceUrlOverride = document.sourceUrl) {
                    isCurrentCapture(document)
                }
            if (!isCurrentCapture(document)) {
                if (scopeCurrent() && !closing) status = "表示中のページが変わりました。もう一度お試しください。"
            } else if (draft == null) {
                status = "このページの本文を取得できませんでした。"
            } else if (!sendToChat) {
                pageCapture = draft
            } else {
                val companyName = detail?.company?.title?.takeIf { it.isNotBlank() } ?: key.companyName.orEmpty()
                status = "企業のデータ置き場に保存しています…"
                val saved =
                    try {
                        dataRepository.saveExcerpt(key.companyId, draft)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        status = "保存できませんでした。${careerCompanyDataError(failure)}"
                        return@launchAction
                    }
                status = "企業のデータ置き場に保存しました。"
                if (scopeCurrent() && foreground && !closing) {
                    val ref = saved.toChatDataReference(key.companyId, companyName)
                    val opened =
                        try {
                            NavigationController.openChatWithCompanyDataRefs(listOf(ref))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    if (!opened) status = "資料は保存済みです。メインチャットを開けませんでした。"
                }
            }
        }
    }

    fun requestManualFill() {
        val document = target() ?: return
        val page = CareerBrowserPolicy.parse(document.url) ?: return
        val registeredHost = registeredPolicy?.loginUrl?.host ?: return
        if (careerBrowserAllowsAutomaticFill(registeredHost, page)) {
            launchAction("ログイン情報を入力できません。") { fill(document, manual = true) }
        } else {
            confirmation = document
        }
    }

    LaunchedEffect(view, pageRevision, foreground, credentialState) {
        if (credentialState == BrowserCredentialState.AVAILABLE && action == null) {
            try {
                // Portals often render the login form after load; retry briefly on the same document.
                for (attempt in 0 until 8) {
                    val current = target() ?: break
                    if (fill(current, manual = false)) break
                    delay(750)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                status = "端末のログイン情報を読み込めません。"
            }
        }
    }

    val observer by rememberUpdatedState(
        careerBrowserLifecycleObserver(
            pauseSession = {
                foreground = false
                cancelAction()
                browserHost?.setForeground(false)
            },
            resumeSession = {
                foreground = validateScope() && !closing
                browserHost?.setForeground(foreground)
            },
            disposeSession = ::disposeBrowser,
        ),
    )
    DisposableEffect(lifecycle, key) {
        val listener = LifecycleEventObserver { owner, event -> observer.onStateChanged(owner, event) }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }

    val policy = remember(openedUrl, restoreUrl) { CareerBrowserPolicy.create(restoreUrl ?: openedUrl) }
    val canUsePage = target() != null && action == null
    val canCapturePage = captureTarget() != null && action == null
    val currentBrowser = activeBrowser()
    val toolbarHeight = maxOf(56f, 36f * LocalDensity.current.fontScale + 8f).dp
    HermesScaffold(
        title = { CareerBrowserTitle(detail?.company?.title ?: key.companyName, activeOrigin) },
        topBarHeight = toolbarHeight,
        showShellMenu = false,
        pinTopBar = true,
        navigationIcon = NavIcon.Back { back() },
        drawerGesturesEnabled = false,
        actions = {
            var menu by remember { mutableStateOf(false) }
            IconButton(
                onClick = ::requestManualFill,
                enabled = canUsePage && version > 0 && credentialState != BrowserCredentialState.CHECKING,
            ) {
                Icon(Icons.Outlined.Key, contentDescription = "保存済みID・パスワードを入力")
            }
            IconButton(onClick = ::close) {
                Icon(Icons.Outlined.Close, contentDescription = "ブラウザを閉じる")
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "マイページのその他の操作")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("データ置き場に保存") },
                        enabled = canCapturePage,
                        onClick = {
                            menu = false
                            capturePage()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("再読み込み") },
                        leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                        enabled = currentBrowser != null && foreground && !scopeInvalid,
                        onClick = {
                            menu = false
                            if (validateScope()) activeBrowser()?.reloadCurrentPage()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("進む") },
                        enabled = currentBrowser?.canGoForward() == true,
                        onClick = {
                            menu = false
                            if (validateScope()) activeBrowser()?.goForward()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("このタブを閉じる") },
                        enabled = currentBrowser != null && currentBrowser !== browserHost?.browser,
                        onClick = {
                            menu = false
                            activeBrowser()?.let { browserHost?.closeTab(it) }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("エージェントに送る") },
                        enabled = canCapturePage,
                        onClick = {
                            menu = false
                            capturePage(sendToChat = true)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("この端末の保存を削除") },
                        enabled =
                            credentialState != BrowserCredentialState.CHECKING &&
                                credentialState != BrowserCredentialState.FORGOTTEN && action == null && !scopeInvalid,
                        onClick = {
                            menu = false
                            forgetConfirmation = true
                        },
                    )
                    DropdownMenuItem(text = { Text("状態の詳細") }, onClick = {
                        menu = false
                        statusDetails = true
                    })
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().testTag("mypage_browser")) {
            if (status.isNotBlank() || pageProgress < 100) {
                CareerBrowserStatusBar(
                    status = status,
                    progress = pageProgress.takeIf { view != null && it < 100 }?.let { it / 100f },
                    onShowDetails = { statusDetails = true },
                )
            }
            if (tabLabels.size > 1) {
                CareerBrowserTabStrip(
                    tabs = tabLabels,
                    active = currentBrowser,
                    primary = browserHost?.browser,
                    onSelect = { browserHost?.select(it) },
                    onClose = { browserHost?.closeTab(it) },
                )
            }
            when {
                scopeInvalid -> {
                    EmptyState(
                        icon = Icons.Outlined.LinkOff,
                        title = "接続先が変わりました",
                        subtitle = "現在のプロフィールの企業画面を確認してください。",
                        actionLabel = "企業画面に戻る",
                        onAction = ::close,
                    )
                }

                policy == null && !metadataReady -> {
                    LoadingState(subtitle = "マイページを準備しています")
                }

                policy == null -> {
                    EmptyState(
                        icon = Icons.Outlined.ErrorOutline,
                        title = "マイページを開けません",
                        subtitle =
                            if (detail == null) {
                                "企業の接続情報を取得できませんでした。"
                            } else {
                                "企業の接続設定でマイページのURLを確認してください。"
                            },
                        actionLabel = "閉じる",
                        onAction = ::close,
                    )
                }

                else -> {
                    androidx.compose.runtime.key(key, rendererRevision, policy.loginUrl) {
                        AndroidView(
                            modifier = Modifier.weight(1f),
                            factory = { context ->
                                lateinit var host: CareerBrowserHost

                                var lastActiveUrl: String? = null
                                var lastActiveReady = false

                                fun refreshTabs() {
                                    tabLabels =
                                        host.tabs.map { tab ->
                                            tab to (
                                                tab.title?.takeIf { it.isNotBlank() }?.take(24)
                                                    ?: careerBrowserDisplayOrigin(tab.captureSourceUrl())
                                                        .orEmpty()
                                                        .ifBlank { "新しいタブ" }
                                            )
                                        }
                                }

                                fun updateAddress(browser: CareerBrowserWebView?) {
                                    activeOrigin = browser?.captureSourceUrl()?.let(::careerBrowserDisplayOrigin)
                                    pageProgress = browser?.takeUnless { it.isDisposed }?.progress ?: 100
                                    refreshTabs()
                                    val urlNow = browser?.takeUnless { it.isDisposed }?.url
                                    val readyNow = browser?.isCapturablePageReady == true
                                    if (urlNow != lastActiveUrl || readyNow != lastActiveReady) {
                                        lastActiveUrl = urlNow
                                        lastActiveReady = readyNow
                                        pageRevision++
                                    }
                                }
                                host =
                                    CareerBrowserHost(context) { selected ->
                                        if (view !== selected) {
                                            fileChooser.cancel()
                                            cancelAction()
                                            lastActiveUrl = null
                                            lastActiveReady = false
                                            pageRevision++
                                            if (selected?.isCapturablePageReady == true && status == "読み込み中…") {
                                                status = "ページを読み込みました。"
                                            }
                                        }
                                        view = selected
                                        updateAddress(selected)
                                    }
                                browserHost = host
                                try {
                                    fun makeBrowser(): CareerBrowserWebView =
                                        CareerBrowserWebView(
                                            context,
                                            policy,
                                            onStarted = {},
                                            onBlocked = {
                                                status = "この移動または読み込みを完了できません。"
                                            },
                                            onDownload = { request ->
                                                status = careerBrowserStartDownload(context, policy, request)
                                            },
                                            onResubmissionRequired = {
                                                status = "送信済みのフォームは再送しません。"
                                            },
                                            onStateChanged = { browser ->
                                                if (host.activeBrowser === browser) {
                                                    updateAddress(browser)
                                                } else {
                                                    refreshTabs()
                                                }
                                            },
                                            onDocumentChanged = { browser ->
                                                fileChooser.cancel(browser)
                                                if (host.activeBrowser === browser) {
                                                    cancelAction()
                                                    pageRevision++
                                                    status = "読み込み中…"
                                                }
                                            },
                                            onChooseFile = { browser, callback, params ->
                                                if (host.activeBrowser === browser && foreground && validateScope()) {
                                                    fileChooser.show(
                                                        browser,
                                                        browser.documentSequence,
                                                        callback,
                                                        params,
                                                    )
                                                } else {
                                                    false
                                                }
                                            },
                                            onCreateTab = { opener, result ->
                                                val opened = host.openPopup(opener, result, ::makeBrowser)
                                                if (!opened) {
                                                    status =
                                                        "一時タブは最大${CareerBrowserHost.MAX_TABS}枚です。"
                                                }
                                                opened
                                            },
                                            onCloseTab = { browser -> host.closeTab(browser) },
                                            onGone = {
                                                if (browserHost === host) {
                                                    restoreUrl =
                                                        host.activeBrowser?.lastPageUrl ?: policy.loginUrl.toString()
                                                    disposeBrowser()
                                                    rendererRevision++
                                                }
                                            },
                                            onFinished = { browser, _ ->
                                                if (host.activeBrowser === browser) {
                                                    status =
                                                        if (browser.isCapturablePageReady) "ページを読み込みました。" else ""
                                                    updateAddress(browser)
                                                    pageRevision++
                                                } else {
                                                    refreshTabs()
                                                }
                                            },
                                        )
                                    val browser = makeBrowser()
                                    host.attachBrowser(browser)
                                    host.setForeground(foreground)
                                    browser.start()
                                } catch (_: Exception) {
                                    host.disposeBrowser()
                                    browserHost = null
                                    view = null
                                    status = "内部ブラウザを起動できません。Android System WebViewを確認してください。"
                                }
                                host
                            },
                            onRelease = { host ->
                                if (browserHost === host) disposeBrowser() else host.disposeBrowser()
                            },
                            update = {},
                        )
                    }
                }
            }
        }
    }
    pageCapture?.let { draft ->
        CareerCompanyDataEditor(draft, { pageCapture = null }, { dataRepository.saveExcerpt(key.companyId, it) }) {
            pageCapture = null
            status = "企業のデータ置き場に保存しました。"
        }
    }
    if (statusDetails) {
        AlertDialog(
            onDismissRequest = { statusDetails = false },
            icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
            title = { Text("内部ブラウザの状態") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(LocalSpacing.current.md)) {
                    for ((label, value) in careerBrowserStatusDetailRows(activeOrigin, status, credentialFailure)) {
                        CareerBrowserDetailRow(label, value)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { statusDetails = false }, shapes = ButtonDefaults.shapes()) { Text("閉じる") }
            },
        )
    }
    confirmation?.let { document ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text("この接続先にログイン情報を入力しますか？") },
            text = { Text(document.origin) },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    launchAction("ログイン情報を入力できません。") { fill(document, manual = true) }
                }) { Text("今回だけ入力") }
            },
            dismissButton = {
                TextButton(onClick = { confirmation = null }) { Text("キャンセル") }
            },
        )
    }
    if (forgetConfirmation) {
        AlertDialog(
            onDismissRequest = { forgetConfirmation = false },
            title = { Text("この端末のログイン情報を削除しますか？") },
            text = { Text("サーバーの巡回用設定は保持されます。鍵ボタンを押すと、この端末にもう一度保存できます。") },
            confirmButton = {
                TextButton(onClick = {
                    forgetConfirmation = false
                    launchAction("端末のログイン情報を削除できません。") {
                        if (validateScope()) {
                            credentials.forget(key.companyId)
                            credentialState = BrowserCredentialState.FORGOTTEN
                            credentialFailure = null
                            status = "この端末のログイン情報を削除しました。"
                        }
                    }
                }) { Text("削除") }
            },
            dismissButton = {
                TextButton(onClick = { forgetConfirmation = false }) { Text("キャンセル") }
            },
        )
    }
}

private suspend fun CareerBrowserWebView.evaluateCareerBrowserScript(script: String): String? =
    withTimeoutOrNull(3_000) {
        suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { continuation.resume(it) { _, _, _ -> } }
        }
    }

/** One compact company/address block instead of two full-width header rows. */
@Composable
internal fun CareerBrowserTitle(
    company: String?,
    origin: String?,
) {
    Column {
        Text(
            company ?: "マイページ",
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (origin?.startsWith("https://") == true) {
                Icon(
                    Icons.Outlined.Lock,
                    contentDescription = "HTTPS",
                    modifier = Modifier.size(12.dp),
                    tint = LocalHermesStatusColors.current.success,
                )
            }
            Text(
                origin?.removePrefix("https://") ?: "接続先を確認中",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal enum class CareerBrowserStatusTone { BUSY, DONE, ATTENTION, INFO }

/** Visual tone only; the status text itself stays the source of truth for the user. */
internal fun careerBrowserStatusTone(status: String): CareerBrowserStatusTone =
    when {
        status.endsWith("…") -> CareerBrowserStatusTone.BUSY
        ATTENTION_MARKERS.any { it in status } -> CareerBrowserStatusTone.ATTENTION
        DONE_MARKERS.any { it in status } -> CareerBrowserStatusTone.DONE
        else -> CareerBrowserStatusTone.INFO
    }

internal fun careerBrowserStatusDetailRows(
    activeOrigin: String?,
    status: String,
    credentialFailure: String?,
): List<Pair<String, String>> {
    val statusText = status.ifBlank { "ページを表示中" }
    val failure = credentialFailure?.takeIf { it.isNotBlank() }
    return buildList {
        add("接続先" to (activeOrigin ?: "確認中"))
        if (failure != statusText) {
            add("状態" to statusText)
        }
        failure?.let { add("ログイン情報" to it) }
    }
}

private val ATTENTION_MARKERS =
    listOf("できません", "中断", "異なる", "変わりました", "終了しました", "閉じました", "停止", "再送しません", "最大")
private val DONE_MARKERS = listOf("入力しました", "設定しました", "読み込みました", "戻りました", "保持しています")

/** One status line under the toolbar; a hairline becomes the page-load bar while a document loads. */
@Composable
private fun CareerBrowserStatusBar(
    status: String,
    progress: Float?,
    onShowDetails: () -> Unit,
) {
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current
    val tone = careerBrowserStatusTone(status)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clickable(onClickLabel = "状態の詳細を表示", role = Role.Button, onClick = onShowDetails)
                .padding(horizontal = spacing.md, vertical = spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                when (tone) {
                    CareerBrowserStatusTone.BUSY -> {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    }

                    CareerBrowserStatusTone.DONE -> {
                        Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp), tint = statusColors.success)
                    }

                    CareerBrowserStatusTone.ATTENTION -> {
                        Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = statusColors.warning)
                    }

                    CareerBrowserStatusTone.INFO -> {
                        Icon(
                            Icons.Outlined.Info,
                            null,
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Text(
                status,
                Modifier.weight(1f).testTag("mypage_browser_status"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.fillMaxWidth().height(2.dp), contentAlignment = Alignment.BottomCenter) {
            if (progress != null) {
                val animated by animateFloatAsState(progress, MaterialTheme.motionScheme.defaultEffectsSpec())
                LinearProgressIndicator(
                    progress = { animated },
                    modifier = Modifier.fillMaxSize().testTag("mypage_browser_progress"),
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            } else {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

/** Temporary popup tabs as pills: the active one is a full pill, the original tab cannot be closed. */
@Composable
private fun CareerBrowserTabStrip(
    tabs: List<Pair<CareerBrowserWebView, String>>,
    active: CareerBrowserWebView?,
    primary: CareerBrowserWebView?,
    onSelect: (CareerBrowserWebView) -> Unit,
    onClose: (CareerBrowserWebView) -> Unit,
) {
    val spacing = LocalSpacing.current
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = spacing.md, vertical = spacing.xs)
                .testTag("browser_tabs"),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, (tab, label) ->
                val selected = tab === active
                InputChip(
                    selected = selected,
                    onClick = { onSelect(tab) },
                    label = {
                        Text(
                            "${index + 1}  $label",
                            Modifier.widthIn(max = 180.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    shape = if (selected) CircleShape else MaterialTheme.shapes.small,
                    trailingIcon =
                        if (tab !== primary) {
                            {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = "タブ${index + 1}を閉じる",
                                    modifier =
                                        Modifier
                                            .size(InputChipDefaults.IconSize)
                                            .clip(CircleShape)
                                            .clickable(role = Role.Button) { onClose(tab) },
                                )
                            }
                        } else {
                            null
                        },
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun CareerBrowserDetailRow(
    label: String,
    value: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** App switching suspends work, not the document. Destruction remains an explicit ownership event. */
internal fun careerBrowserLifecycleObserver(
    pauseSession: () -> Unit,
    resumeSession: () -> Unit,
    disposeSession: () -> Unit,
): LifecycleEventObserver =
    LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                pauseSession()
            }

            Lifecycle.Event.ON_RESUME -> {
                resumeSession()
            }

            Lifecycle.Event.ON_DESTROY -> {
                disposeSession()
            }

            else -> {
                Unit
            }
        }
    }
