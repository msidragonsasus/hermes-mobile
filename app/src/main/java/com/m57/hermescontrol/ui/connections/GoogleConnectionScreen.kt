package com.m57.hermescontrol.ui.connections

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.career.awaitCareerResult
import com.m57.hermescontrol.career.findActivity
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.SettingsGroup
import com.m57.hermescontrol.ui.common.SettingsMenuItem
import com.m57.hermescontrol.ui.common.SettingsOverflowMenu
import com.m57.hermescontrol.ui.common.SettingsRow
import com.m57.hermescontrol.ui.common.SettingsServiceMark

/** Starts Google's native account picker and consent for adding or reconnecting a Gmail account. */
@Composable
internal fun rememberGoogleAccountConnect(model: GoogleConnectionViewModel): (String?) -> Unit {
    val activity = LocalContext.current.findActivity()
    val resolution =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && activity != null) {
                val code =
                    runCatching {
                        Identity
                            .getAuthorizationClient(
                                activity,
                            ).getAuthorizationResultFromIntent(result.data)
                            .serverAuthCode
                    }.getOrNull()
                model.complete(code)
            } else {
                model.cancel()
            }
        }
    DisposableEffect(model) { onDispose { model.cancel() } }
    return { accountId ->
        if (activity != null) {
            model.begin(accountId) { flow ->
                val authorization =
                    Identity
                        .getAuthorizationClient(activity)
                        .authorize(
                            AuthorizationRequest
                                .builder()
                                .setRequestedScopes(listOf(Scope(flow.scope)))
                                .setOptOutIncludingGrantedScopes(true)
                                .requestOfflineAccess(flow.client_id)
                                .setPrompt(
                                    AuthorizationRequest.Prompt.CONSENT or
                                        AuthorizationRequest.Prompt.SELECT_ACCOUNT,
                                ).build(),
                        ).awaitCareerResult()
                if (authorization.hasResolution()) {
                    resolution.launch(
                        IntentSenderRequest.Builder(requireNotNull(authorization.pendingIntent)).build(),
                    )
                    null
                } else {
                    requireNotNull(authorization.serverAuthCode)
                }
            }
        }
    }
}

/** Gmail management screen. Used as a direct route and fallback when Remote MCP is unavailable. */
@Composable
fun GoogleConnectionScreen() {
    val scope = AppScope.connectionKey()
    val model: GoogleConnectionViewModel =
        viewModel(key = "google-connection:$scope") {
            GoogleConnectionViewModel(DashboardGoogleConnectionRepository(scope))
        }
    val state by model.state.collectAsStateWithLifecycle()
    val connect = rememberGoogleAccountConnect(model)
    LaunchedEffect(model) { model.refresh() }
    HermesScaffold(
        title = {},
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = state.busy,
        onRefresh = model::refresh,
    ) {
        GoogleConnectionContent(
            state = state,
            onRefresh = model::refresh,
            onRename = model::rename,
            onDisconnect = model::disconnect,
            onConnect = connect,
        )
    }
}

@Composable
internal fun GoogleConnectionContent(
    state: GoogleConnectionUiState,
    onRefresh: () -> Unit,
    onConnect: (String?) -> Unit,
    onRename: (String, String) -> Unit,
    onDisconnect: (String) -> Unit,
) {
    val spacing = LocalSpacing.current
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        SettingsGroup {
            row {
                SettingsRow(
                    title = "Gmail",
                    subtitle = "メールの検索・確認・複数アカウント管理",
                    leading = { SettingsServiceMark { Icon(Icons.Default.Email, null, Modifier.size(28.dp)) } },
                    trailing = {
                        SettingsOverflowMenu(
                            listOf(
                                SettingsMenuItem("再読込", enabled = !state.busy, onClick = onRefresh),
                            ),
                            contentDescription = "Gmailの操作",
                        )
                    },
                )
            }
        }
        GoogleAccountsSection(
            state = state,
            onConnect = onConnect,
            onRename = onRename,
            onDisconnect = onDisconnect,
        )
        Spacer(Modifier.height(spacing.xl))
        SettingsGroup {
            // The app only ever requests gmail.readonly (GoogleConnectionViewModel.GMAIL_READONLY).
            row { SettingsRow(title = "権限", value = "メールの読み取りのみ") }
        }
        Footnote(
            "接続情報はHermesサーバーに保存します。複数のGmailアカウントを登録して使い分けられます。",
        )
        Spacer(Modifier.height(spacing.xl))
    }
}

/** Inline Gmail multi-account list, add action, and rename/disconnect dialogs. */
@Composable
internal fun GoogleAccountsSection(
    state: GoogleConnectionUiState,
    onConnect: (String?) -> Unit,
    onRename: (String, String) -> Unit,
    onDisconnect: (String) -> Unit,
    sectionTitle: String = "接続済みアカウント",
    footnote: String? = null,
) {
    var editing by remember { mutableStateOf<GoogleConnectedAccount?>(null) }
    var disconnecting by remember { mutableStateOf<GoogleConnectedAccount?>(null) }
    var label by remember { mutableStateOf("") }
    var connectSheet by remember { mutableStateOf(false) }
    val status = state.status
    val accounts = status?.accounts.orEmpty()
    val canAdd = !state.busy && (status?.can_add == true || status?.state == "disconnected")

    ConnectedAccountsSection(
        accounts =
            accounts.map { account ->
                val needsReconnect = account.state != "connected"
                ConnectedAccountItem(
                    id = account.id,
                    title = account.email,
                    subtitle =
                        listOfNotNull(
                            account.label.ifBlank { "ラベル未設定" },
                            "再接続が必要です".takeIf { needsReconnect },
                        ).joinToString(" · "),
                    avatarLabel = account.label.ifBlank { account.email }.take(2),
                    avatarSeed = account.email,
                    needsAttention = needsReconnect,
                    rowTestTag = "google_account_${account.id}",
                    menuTestTag = "google_account_menu_${account.id}",
                    menuItems =
                        listOf(
                            SettingsMenuItem("用途名を変更") {
                                editing = account
                                label = account.label
                            },
                            SettingsMenuItem("接続し直す") { onConnect(account.id) },
                            SettingsMenuItem("切断") { disconnecting = account },
                        ),
                )
            },
        emptyMessage =
            when (status?.state) {
                "connected" -> "接続済み · ${status.email.orEmpty()}"
                "disconnected" -> "まだアカウントが接続されていません。"
                "setup_required" -> "Hermes側でGoogle連携の初期設定が必要です。"
                "reauth_required" -> "以前の接続を確認できません。接続し直してください。"
                else -> if (state.busy) "接続を確認中…" else "接続状態を確認できません。"
            },
        sectionTitle = sectionTitle,
        busy = state.busy,
        errorMessage = state.error,
        errorTestTag = "google_connection_error",
        groupTestTag = "google_connection_status",
        addAction =
            ConnectedAccountsAddAction(
                title =
                    when {
                        state.busy -> "接続を確認中…"
                        accounts.isEmpty() -> "アカウントを追加"
                        else -> "別のアカウントを追加"
                    },
                enabled = canAdd,
                testTag = "google_connect",
                onClick = { connectSheet = true },
            ),
        footnotes =
            listOfNotNull(
                "複数アカウントを使うには、Hermesサーバーの更新が必要です。"
                    .takeIf { status != null && !status.multi_account && status.state == "connected" },
                footnote,
            ),
    )

    if (connectSheet) {
        // Explain once in a sheet, then go straight to Google's account picker.
        ServiceConnectSheet(
            service = requireNotNull(externalService("gmail")),
            plan = ServiceConnectPlan.GoogleAccount,
            onProceed = {
                connectSheet = false
                onConnect(null)
            },
            onDismiss = { connectSheet = false },
        )
    }
    editing?.let { account ->
        AccountLabelDialog(
            accountTitle = account.email,
            value = label,
            onValueChange = { label = it },
            onConfirm = {
                editing = null
                onRename(account.id, label)
            },
            onDismiss = { editing = null },
            fieldTestTag = "google_account_label",
        )
    }
    disconnecting?.let { account ->
        AccountDisconnectDialog(
            title = "このアカウントを切断しますか？",
            body = "${account.email}\nこのアカウントでの取得ができなくなります。保存済みメールとGoogle側の許可は保持します。",
            onConfirm = {
                disconnecting = null
                onDisconnect(account.id)
            },
            onDismiss = { disconnecting = null },
        )
    }
}

@Composable
internal fun Footnote(text: String) {
    com.m57.hermescontrol.ui.common
        .SettingsFootnote(text)
}
