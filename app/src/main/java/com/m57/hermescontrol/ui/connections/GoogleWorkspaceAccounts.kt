package com.m57.hermescontrol.ui.connections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.m57.hermescontrol.ui.common.SettingsMenuItem

/** Google accounts used by Calendar/Drive (one shared Workspace MCP connection). */
@Composable
internal fun GoogleWorkspaceAccountsSection(
    state: GoogleWorkspaceUiState,
    onAdd: () -> Unit,
    onReconnect: () -> Unit,
    onDisconnect: (String) -> Unit,
) {
    var disconnecting by remember { mutableStateOf<GoogleConnectedAccount?>(null) }
    val accounts = state.status?.accounts.orEmpty()

    ConnectedAccountsSection(
        accounts =
            accounts.map { account ->
                val needsReconnect = account.state != "connected"
                ConnectedAccountItem(
                    id = account.id,
                    title = account.email,
                    subtitle = if (needsReconnect) "再接続が必要です" else "カレンダー · ドライブ · ドキュメント",
                    avatarLabel = account.email.take(2),
                    avatarSeed = account.email,
                    needsAttention = needsReconnect,
                    rowTestTag = "workspace_account_${account.id}",
                    menuTestTag = "workspace_account_menu_${account.id}",
                    menuItems =
                        listOf(
                            SettingsMenuItem("接続し直す", onClick = onReconnect),
                            SettingsMenuItem("切断") { disconnecting = account },
                        ),
                )
            },
        emptyMessage = if (state.busy) "接続を確認中…" else "まだアカウントが接続されていません。",
        busy = state.busy,
        groupTestTag = "workspace_accounts",
        addAction =
            ConnectedAccountsAddAction(
                title = if (accounts.isEmpty()) "Googleアカウントをつなげる" else "別のアカウントをつなげる",
                enabled = !state.busy,
                testTag = "workspace_connect",
                onClick = onAdd,
            ),
        footnotes =
            listOfNotNull(
                state.error,
                "カレンダーとドライブは同じGoogle接続を使います。Gmailの接続とは別です。",
            ),
    )

    disconnecting?.let { account ->
        AccountDisconnectDialog(
            title = "${account.email}を切断しますか？",
            body = "Hermesはこのアカウントのカレンダー・ドライブを使えなくなります。",
            onConfirm = {
                disconnecting = null
                onDisconnect(account.id)
            },
            onDismiss = { disconnecting = null },
        )
    }
}
