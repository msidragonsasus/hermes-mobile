package com.m57.hermescontrol.ui.connections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.ws.HermesWsClient
import com.m57.hermescontrol.ui.common.ErrorState
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.SettingsFootnote
import com.m57.hermescontrol.ui.common.SettingsGroup
import com.m57.hermescontrol.ui.common.SettingsGroupLabel
import com.m57.hermescontrol.ui.common.SettingsRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun OfficialConnectorScreen(slug: String) {
    val model = servicesModel()
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model, slug) { model.refresh() }
    val entry = state.official.entries.singleOrNull { it.slug == slug }
    val loading = state.officialLoading || state.loading
    HermesScaffold(
        title = {},
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = loading,
        onRefresh = model::refresh,
    ) {
        when {
            entry != null -> OfficialConnectorDetail(entry, loading, model::refresh)
            loading -> LoadingState()
            else -> ErrorState("公式コネクタを確認できません。", model::refresh)
        }
    }
}

@Composable
private fun OfficialConnectorDetail(
    entry: HermesConnector,
    loading: Boolean,
    refresh: () -> Unit,
) {
    val key = AppScope.connectionKey()
    val context = LocalContext.current
    val tasks = rememberCoroutineScope()
    val slug = entry.slug
    val service = entry.service
    val linked = entry.state == ServiceConnectionState.CONNECTED
    val disabled = entry.state == ServiceConnectionState.DISABLED
    var actions by remember(entry, key) { mutableStateOf<List<String>?>(null) }
    var revision by remember(entry, key) { mutableStateOf<String?>(null) }
    var checking by remember(entry, key) { mutableStateOf(true) }
    var saving by remember(key, slug) { mutableStateOf(false) }
    var failed by remember(key, slug) { mutableStateOf(false) }
    var sheet by remember(key, slug) { mutableStateOf(false) }
    var status by remember(key, slug) { mutableStateOf(ConnectSheetStatus()) }
    var job by remember(key, slug) { mutableStateOf<Job?>(null) }
    LaunchedEffect(entry, key, loading) {
        revision = null
        actions = null
        checking = true
        if (loading) return@LaunchedEffect
        if (linked || disabled || entry.state == ServiceConnectionState.NEEDS_ATTENTION) {
            coroutineScope {
                if (linked) launch { actions = connectorResult { HermesConnectors.current(key).actions(entry) } }
                revision = connectorResult { HermesConnectors.current(key).editableRevision(slug) }
            }
        }
        checking = false
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ServiceHeaderSection(service, onRefresh = refresh)
        SettingsGroupLabel("公式コネクタ")
        SettingsGroup {
            row { SettingsRow("Nous Portal", subtitle = entry.state.label) }
            val expected = revision
            if (expected != null) {
                row {
                    SettingsRow(
                        title = "有効にする",
                        checked = !disabled,
                        enabled = !saving && !loading && !status.busy,
                        onCheckedChange = { enabled ->
                            if (!saving) {
                                saving = true
                                tasks.launch {
                                    failed = connectorResult {
                                        HermesConnectors.current(key).setEnabled(slug, enabled, expected)
                                    } == null
                                    saving = false
                                    refresh()
                                }
                            }
                        },
                    )
                }
            }
            if (entry.state in setOf(ServiceConnectionState.NOT_CONFIGURED, ServiceConnectionState.NEEDS_ATTENTION)) {
                row {
                    SettingsRow(
                        title = if (entry.reconnect) "再接続する" else "${service.name}を接続",
                        leading = { Icon(Icons.Default.Add, null) },
                        enabled = !loading && !saving,
                        onClick = {
                            status = ConnectSheetStatus()
                            sheet = true
                        },
                        modifier = Modifier.testTag("service_connect"),
                    )
                }
            }
        }
        if (failed) {
            SettingsFootnote("設定変更を確認できません。再読込して状態を確認してください。", color = MaterialTheme.colorScheme.error)
        } else if (disabled && !checking && revision == null) {
            SettingsFootnote("この接続の有効化は現在利用できません。Nous Portalの設定を確認してください。")
        }
        if (linked && !checking) {
            if (actions.isNullOrEmpty()) {
                SettingsFootnote(if (actions == null) "アクションを取得できません。" else "利用できるアクションはありません。")
            } else {
                ServiceActionsSection(slug, actions.orEmpty())
            }
        }
    }
    if (sheet) {
        ServiceConnectSheet(
            service = service,
            plan = ServiceConnectPlan.Hosted(slug),
            status = status,
            onDismiss = {
                job?.cancel()
                sheet = false
                refresh()
            },
            onProceed = {
                if (job?.isActive != true && !loading && !status.done) {
                    status = ConnectSheetStatus("接続を準備しています…", busy = true)
                    job =
                        tasks.launch {
                            HermesWsClient.acquireExternalActivityConnectionLease()
                            val connected =
                                try {
                                    connectorResult {
                                        HermesConnectors.current(key).connect(entry) {
                                            openHttps(context, it)
                                            status = ConnectSheetStatus("ブラウザで許可してください。", busy = true)
                                        }
                                    }
                                } finally {
                                    HermesWsClient.releaseExternalActivityConnectionLease()
                                }
                            status =
                                if (connected == true) {
                                    ConnectSheetStatus("接続しました。", done = true)
                                } else {
                                    ConnectSheetStatus("接続を確認できません。閉じて接続状態を確認してください。", error = true, done = true)
                                }
                            refresh()
                        }
                }
            },
        )
    }
}

private suspend fun <T> connectorResult(block: suspend () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
