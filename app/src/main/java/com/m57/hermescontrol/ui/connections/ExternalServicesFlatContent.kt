package com.m57.hermescontrol.ui.connections

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.model.McpServer
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.CompactListRow
import com.m57.hermescontrol.ui.common.EmptyState
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.PrimaryPillButton
import com.m57.hermescontrol.ui.common.SearchBar
import com.m57.hermescontrol.ui.common.SettingsGroup
import com.m57.hermescontrol.ui.common.SettingsGroupLabel
import com.m57.hermescontrol.ui.common.SettingsListItem
import com.m57.hermescontrol.ui.common.SettingsMenuItem
import com.m57.hermescontrol.ui.common.SettingsOverflowMenu
import com.m57.hermescontrol.ui.common.SettingsRow
import com.m57.hermescontrol.ui.common.SettingsServiceMark
import com.m57.hermescontrol.ui.common.StatusBadge
import com.m57.hermescontrol.ui.common.StatusBadgeType

@Composable
internal fun ExternalServicesContent(
    state: ExternalServicesState,
    onOpenService: (String) -> Unit,
    onOpenServer: (String) -> Unit,
    onAdvanced: () -> Unit,
    onRetry: () -> Unit,
    catalog: Boolean = false,
    onExplore: () -> Unit = {},
    onOfficial: (String) -> Unit = {},
    onPortal: () -> Unit = {},
) {
    val spacing = LocalSpacing.current
    var query by rememberSaveable(catalog) { mutableStateOf("") }
    var attention by rememberSaveable(catalog) { mutableStateOf(false) }
    val rows = state.directory(catalog, query, attention)
    val searching = query.isNotBlank() || attention
    val failed = state.mcpError || state.gmailError || state.official.incomplete
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("external_services"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item {
            SearchBar(query, { query = it }, placeholder = "サービス名・使い方で検索")
            if (!catalog) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(top = spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    listOf(false, true).forEach { needsAttention ->
                        FilterChip(
                            selected = attention == needsAttention,
                            onClick = { attention = needsAttention },
                            label = { Text(if (needsAttention) "要確認" else "すべて") },
                            border = null,
                        )
                    }
                }
            }
        }
        if (failed) {
            item {
                CompactListRow(trailing = { TextButton(onClick = onRetry) { Text("再読込") } }) {
                    Text(
                        if (state.official.incomplete) "公式コネクタの一部を取得できません。" else "一部の接続状態を確認できません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        if (state.official.needsLogin) {
            item {
                SettingsGroupLabel("Nous Portal")
                SettingsGroup {
                    row { SettingsRow("公式コネクタを使うには再ログインしてください", chevron = true, onClick = onPortal) }
                }
            }
        }
        if (rows.official.isNotEmpty()) item { SettingsGroupLabel(stringResource(R.string.connectors_official)) }
        itemsIndexed(rows.official, key = { _, entry -> "official:${entry.slug}" }) { index, entry ->
            SettingsListItem(first = index == 0, last = index == rows.official.lastIndex) {
                DirectoryRow(entry.service, entry.state, "official_${entry.slug}") { onOfficial(entry.slug) }
            }
        }
        if (rows.services.isNotEmpty()) {
            item {
                SettingsGroupLabel(
                    stringResource(if (catalog) R.string.connectors_other else R.string.connectors_enabled),
                )
            }
        }
        itemsIndexed(rows.services, key = { _, service -> service.id }) { index, service ->
            SettingsListItem(first = index == 0, last = index == rows.services.lastIndex) {
                val status = serviceConnectionState(service, state)
                DirectoryRow(service, status, "service_${service.id}") {
                    val disabled = state.servers.firstOrNull { !it.enabled && service.matches(it) }
                    if (status == ServiceConnectionState.DISABLED && disabled != null) {
                        onOpenServer(disabled.name)
                    } else {
                        onOpenService(service.id)
                    }
                }
            }
        }
        if (rows.servers.isNotEmpty()) item { SettingsGroupLabel("その他の接続") }
        itemsIndexed(rows.servers, key = { _, server -> "server:${server.name}" }) { index, server ->
            SettingsListItem(first = index == 0, last = index == rows.servers.lastIndex) {
                ConnectionTargetRow(server) { onOpenServer(server.name) }
            }
        }
        if (rows.empty) {
            item {
                when {
                    state.loading || state.officialLoading -> {
                        LoadingState()
                    }

                    searching -> {
                        EmptyState(title = "該当するサービスがありません", subtitle = "検索語や絞り込みを変えてください。")
                    }

                    !failed && !state.official.needsLogin -> {
                        EmptyState(title = if (catalog) "追加できるコネクタはありません" else "有効なコネクタはありません")
                    }
                }
            }
        }
        item {
            SettingsGroup(Modifier.padding(top = 24.dp)) {
                if (!catalog) {
                    row {
                        SettingsRow(
                            title = stringResource(R.string.connectors_explore),
                            leading = { Icon(Icons.Default.Add, null, Modifier.size(24.dp)) },
                            chevron = true,
                            onClick = onExplore,
                            modifier = Modifier.testTag("connector_explore"),
                        )
                    }
                }
                row {
                    SettingsRow(
                        title = stringResource(R.string.settings_group_custom_connections),
                        chevron = true,
                        onClick = onAdvanced,
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectoryRow(
    service: ExternalService,
    status: ServiceConnectionState,
    tag: String,
    onClick: () -> Unit,
) {
    val hasStatus = status != ServiceConnectionState.NOT_CONFIGURED
    val inline = hasStatus && LocalDensity.current.fontScale >= 1.3f
    SettingsRow(
        title = service.name,
        subtitle = if (inline) "${status.label} · ${service.summary}" else service.summary,
        subtitleMaxLines = if (inline) 4 else 2,
        modifier = Modifier.testTag(tag),
        leading = { ServiceIcon(service, 24.dp) },
        onClick = onClick,
        status = if (hasStatus && !inline) ({ ConnectionBadge(status) }) else null,
        chevron = true,
    )
}

@Composable
internal fun ExternalServiceDetailContent(
    service: ExternalService,
    state: ExternalServicesState,
    onGmail: () -> Unit,
    onOpenServer: (String) -> Unit,
    onSetup: () -> Unit,
    slackState: SlackConnectionUiState? = null,
    onSlackConnect: () -> Unit = {},
    onSlackCancel: () -> Unit = {},
    onSlackRefresh: () -> Unit = {},
    onRefresh: () -> Unit = {},
    onConnect: (() -> Unit)? = null,
    googleWorkspace: GoogleWorkspaceUiState? = null,
    onWorkspaceReconnect: () -> Unit = {},
    onWorkspaceDisconnect: (String) -> Unit = {},
    gmailState: GoogleConnectionUiState? = null,
    onGmailConnect: (String?) -> Unit = {},
    onGmailRename: (String, String) -> Unit = { _, _ -> },
    onGmailDisconnect: (String) -> Unit = {},
) {
    val spacing = LocalSpacing.current
    val servers = state.servers.filter(service::matches)
    val oauthServer = service.oauthServer(servers)
    val status =
        if (oauthServer != null && !state.loading) {
            oauthServer.oauthConnectionState()
        } else {
            serviceConnectionState(service, state)
        }
    val actions =
        when {
            oauthServer == null -> serviceActions(servers)
            status == ServiceConnectionState.CONNECTED -> serviceActions(listOf(oauthServer))
            else -> emptyList()
        }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ServiceHeaderSection(
            service = service,
            onRefresh = {
                onRefresh()
                onSlackRefresh()
            },
            onSetup = onSetup,
        )

        if (oauthServer != null) {
            ServiceOAuthSection(
                service = service,
                status = status,
                loading = state.loading,
                onConnect = onConnect ?: onSetup,
            )
        }

        ServiceAccountCapabilitySection(
            service = service,
            state = state,
            oauthServer = oauthServer,
            gmailState = gmailState,
            onGmailConnect = onGmailConnect,
            onGmailRename = onGmailRename,
            onGmailDisconnect = onGmailDisconnect,
            slackState = slackState,
            onSlackConnect = onConnect ?: onSlackConnect,
            onSlackCancel = onSlackCancel,
            onSlackRefresh = onSlackRefresh,
            googleWorkspace = googleWorkspace,
            onWorkspaceAdd = onConnect ?: onSetup,
            onWorkspaceReconnect = onWorkspaceReconnect,
            onWorkspaceDisconnect = onWorkspaceDisconnect,
        )

        ServiceConnectionTargetsSection(
            service = service,
            state = state,
            servers = servers,
            oauthServer = oauthServer,
            onOpenServer = onOpenServer,
            onConnect = onConnect ?: onSetup,
        )

        if (actions.isNotEmpty()) {
            ServiceActionsSection(serviceId = service.id, actions = actions)
        }
        if (status == ServiceConnectionState.UNKNOWN) {
            Footnote("一部の接続状態を確認できません。")
        }
        Spacer(Modifier.height(spacing.xl))
    }
}

@Composable
internal fun ServiceHeaderSection(
    service: ExternalService,
    onRefresh: () -> Unit,
    onSetup: (() -> Unit)? = null,
) {
    val spacing = LocalSpacing.current
    var info by rememberSaveable(service.id) { mutableStateOf(false) }
    SettingsGroup {
        row {
            SettingsRow(
                title = service.name,
                subtitle = service.summary,
                leading = { SettingsServiceMark { ServiceIcon(service, 28.dp) } },
                trailing = {
                    SettingsOverflowMenu(
                        listOfNotNull(
                            SettingsMenuItem("再読込", onClick = onRefresh),
                            onSetup?.let { SettingsMenuItem("詳細設定", onClick = it) },
                            SettingsMenuItem(if (info) "説明を閉じる" else "使い方と接続の説明") { info = !info },
                        ),
                        contentDescription = "${service.name}の操作",
                    )
                },
            )
        }
    }
    if (info) {
        Column(Modifier.padding(top = spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            service.examples.forEach { Footnote("・$it") }
            Footnote("利用できる操作は接続先と許可内容によって変わります。")
            Footnote("接続先を共有するサービスでは、設定の変更が共有先サービスにも影響します。")
        }
    }
}

@Composable
private fun ServiceOAuthSection(
    service: ExternalService,
    status: ServiceConnectionState,
    loading: Boolean,
    onConnect: () -> Unit,
) {
    val spacing = LocalSpacing.current
    Column(
        modifier = Modifier.padding(top = spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        ConnectionBadge(status)
        if (status == ServiceConnectionState.NEEDS_ATTENTION) {
            Footnote("再認証が必要です。下のボタンからログインしてください。")
        } else {
            service.authSuite?.suiteBenefitNote?.let { Footnote(it) }
        }
        PrimaryPillButton(
            onClick = onConnect,
            enabled = !loading,
            modifier = Modifier.testTag("service_connect"),
        ) {
            Text(oauthConnectLabel(service, status))
        }
    }
}

@Composable
private fun ServiceAccountCapabilitySection(
    service: ExternalService,
    state: ExternalServicesState,
    oauthServer: McpServer?,
    gmailState: GoogleConnectionUiState?,
    onGmailConnect: (String?) -> Unit,
    onGmailRename: (String, String) -> Unit,
    onGmailDisconnect: (String) -> Unit,
    slackState: SlackConnectionUiState?,
    onSlackConnect: () -> Unit,
    onSlackCancel: () -> Unit,
    onSlackRefresh: () -> Unit,
    googleWorkspace: GoogleWorkspaceUiState?,
    onWorkspaceAdd: () -> Unit,
    onWorkspaceReconnect: () -> Unit,
    onWorkspaceDisconnect: (String) -> Unit,
) {
    when (service.accountCapability) {
        AccountCapability.GOOGLE_MULTI_ACCOUNT -> {
            val effectiveGmailState =
                when {
                    gmailState == null -> GoogleConnectionUiState(status = state.gmail)
                    gmailState.status == null && state.gmail != null -> gmailState.copy(status = state.gmail)
                    else -> gmailState
                }
            GoogleAccountsSection(
                state = effectiveGmailState,
                onConnect = onGmailConnect,
                onRename = onGmailRename,
                onDisconnect = onGmailDisconnect,
                sectionTitle = "接続済みアカウント",
                footnote = "複数のGmailアカウントを追加して使い分けられます。",
            )
        }

        AccountCapability.SLACK_NATIVE -> {
            SettingsGroupLabel("接続済みアカウント")
            SettingsGroup {
                slackAccountRows(
                    slackState ?: SlackConnectionUiState(),
                    onSlackConnect,
                    onSlackCancel,
                    onSlackRefresh,
                )
            }
        }

        AccountCapability.GOOGLE_WORKSPACE_FALLBACK -> {
            if (oauthServer == null && googleWorkspace != null && !state.loading) {
                if (googleWorkspace.canConnect()) {
                    GoogleWorkspaceAccountsSection(
                        googleWorkspace,
                        onAdd = onWorkspaceAdd,
                        onReconnect = onWorkspaceReconnect,
                        onDisconnect = onWorkspaceDisconnect,
                    )
                } else {
                    googleWorkspace.error?.let { Footnote(it) }
                }
            }
        }

        AccountCapability.NONE -> {
            Unit
        }
    }
}

@Composable
private fun ServiceConnectionTargetsSection(
    service: ExternalService,
    state: ExternalServicesState,
    servers: List<McpServer>,
    oauthServer: McpServer?,
    onOpenServer: (String) -> Unit,
    onConnect: () -> Unit,
) {
    val warning = MaterialTheme.colorScheme.error
    SettingsGroupLabel("接続先")
    SettingsGroup {
        when {
            state.loading -> {
                row { SettingsRow(title = "確認中…") }
            }

            state.mcpError -> {
                row {
                    SettingsRow(
                        title = "接続先を取得できませんでした。下に引いて再読込してください。",
                        titleColor = warning,
                    )
                }
            }

            servers.isEmpty() -> {
                row { SettingsRow(title = "接続先はまだ登録されていません。") }
            }
        }
        val targets = oauthServer?.let(::listOf) ?: servers
        targets.forEach { server ->
            row {
                val failing =
                    oauthServer == null &&
                        (!server.error.isNullOrBlank() || server.status in setOf("error", "failed"))
                SettingsRow(
                    title = server.name,
                    subtitle =
                        listOfNotNull(
                            connectionHost(server.url) ?: "Hermesサーバー上の接続",
                            if (server.enabled) "有効" else "無効",
                            "確認が必要".takeIf { server.enabled && failing },
                        ).joinToString(" · "),
                    subtitleColor = if (server.enabled && failing) warning else Color.Unspecified,
                    chevron = true,
                    onClick = { onOpenServer(server.name) },
                )
            }
        }
        if (service.accountCapability != AccountCapability.SLACK_NATIVE && oauthServer == null) {
            row {
                // Opens the connect sheet on this page; manual setup lives in the ︙ menu.
                SettingsRow(
                    title = "${service.name}を接続",
                    leading = { Icon(Icons.Default.Add, null, Modifier.size(24.dp)) },
                    onClick = onConnect,
                    modifier = Modifier.testTag("service_connect"),
                )
            }
        }
    }
}

@Composable
internal fun ServiceActionsSection(
    serviceId: String,
    actions: List<String>,
) {
    var allActions by rememberSaveable(serviceId) { mutableStateOf(false) }
    SettingsGroupLabel("アクション（${actions.size}件）")
    SettingsGroup {
        val shown = if (allActions) actions else actions.take(ACTIONS_PREVIEW)
        shown.forEach { name -> row { SettingsRow(title = actionLabel(name)) } }
        if (actions.size > ACTIONS_PREVIEW) {
            row {
                SettingsRow(
                    title = if (allActions) "閉じる" else "すべて表示",
                    titleColor = MaterialTheme.colorScheme.primary,
                    onClick = { allActions = !allActions },
                )
            }
        }
    }
    Footnote("接続先が公開している操作の一覧です。読み取り・書き込みの区別はサーバーから届いていません。")
}

private const val ACTIONS_PREVIEW = 6

@Composable
private fun ConnectionTargetRow(
    server: McpServer,
    onClick: () -> Unit,
) {
    SettingsRow(
        title = server.name,
        subtitle = "${connectionHost(server.url) ?: "Hermesサーバー上の接続"} · ${if (server.enabled) "有効" else "無効"}",
        chevron = true,
        onClick = onClick,
    )
}

@Composable
internal fun ConnectionBadge(status: ServiceConnectionState) {
    StatusBadge(
        status.label,
        when (status) {
            ServiceConnectionState.CONNECTED -> StatusBadgeType.SUCCESS
            ServiceConnectionState.NEEDS_ATTENTION, ServiceConnectionState.UNKNOWN -> StatusBadgeType.WARNING
            ServiceConnectionState.CHECKING -> StatusBadgeType.INFO
            else -> StatusBadgeType.NEUTRAL
        },
    )
}

@Composable
internal fun ServiceIcon(
    service: ExternalService,
    size: Dp = 20.dp,
) {
    Icon(service.icon, contentDescription = null, modifier = Modifier.size(size))
}

@Composable
internal fun ServiceIcon(
    id: String,
    size: Dp = 20.dp,
) {
    Icon(externalService(id)?.icon ?: Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(size))
}
