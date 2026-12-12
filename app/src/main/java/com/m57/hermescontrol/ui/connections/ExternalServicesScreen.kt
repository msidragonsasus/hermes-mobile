package com.m57.hermescontrol.ui.connections

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.m57.hermescontrol.ConnectorCatalogKey
import com.m57.hermescontrol.ExternalServiceDetailKey
import com.m57.hermescontrol.McpConnectionSettingsKey
import com.m57.hermescontrol.McpServersScreen
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.R
import com.m57.hermescontrol.SettingsGoogleConnection
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.ui.common.EmptyState
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.mcp.McpServersViewModel

@Composable
internal fun servicesModel(): ExternalServicesViewModel {
    val scope = AppScope.connectionKey()
    return viewModel(key = "external-services:$scope") {
        ExternalServicesViewModel(DashboardExternalServicesRepository(scope))
    }
}

@Composable
fun ExternalServicesScreen(catalog: Boolean = false) {
    val model = servicesModel()
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.refresh() }
    HermesScaffold(
        title = {
            Text(stringResource(if (catalog) R.string.connectors_explore else R.string.management_external_services))
        },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = state.loading || state.officialLoading,
        onRefresh = model::refresh,
    ) {
        ExternalServicesContent(
            state = state,
            onOpenService = { NavigationController.navigateTo(ExternalServiceDetailKey(it)) },
            onOpenServer = { NavigationController.navigateTo(McpConnectionSettingsKey(serverName = it)) },
            onAdvanced = { NavigationController.navigateTo(McpServersScreen) },
            onRetry = model::refresh,
            catalog = catalog,
            onExplore = { NavigationController.navigateTo(ConnectorCatalogKey) },
            onOfficial = { NavigationController.navigateTo(ExternalServiceDetailKey(it, official = true)) },
            onPortal = { NavigationController.navigateTo(com.m57.hermescontrol.ProvidersScreen) },
        )
    }
}

@Composable
fun ExternalServiceDetailScreen(serviceId: String) {
    val model = servicesModel()
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model, serviceId) { model.refresh() }
    val service = resolveExternalService(serviceId, state.servers)
    if (service?.accountCapability == AccountCapability.GOOGLE_MULTI_ACCOUNT &&
        service.oauthServer(state.servers) == null
    ) {
        if (!state.hasLoaded) {
            HermesScaffold(
                title = { Text(service.name) },
                navigationIcon = NavIcon.Back { NavigationController.goBack() },
                drawerGesturesEnabled = false,
            ) {
                LoadingState()
            }
        } else {
            GoogleConnectionScreen()
        }
        return
    }
    ExternalServiceManagementScreen(serviceId, service, state, model)
}

/** Only https provider pages are opened from the connect sheet. */
internal fun openHttps(
    context: android.content.Context,
    url: String,
) {
    if (runCatching { java.net.URI(url).scheme }.getOrNull() != "https") return
    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
}

@Composable
private fun ExternalServiceManagementScreen(
    serviceId: String,
    service: ExternalService?,
    state: ExternalServicesState,
    model: ExternalServicesViewModel,
) {
    val capability = service?.accountCapability ?: AccountCapability.NONE
    val oauthServer = service?.oauthServer(state.servers)
    val context = LocalContext.current
    val scope = AppScope.connectionKey()
    val slack =
        if (capability == AccountCapability.SLACK_NATIVE) {
            viewModel<SlackConnectionViewModel>(key = "slack-login:$scope") {
                SlackConnectionViewModel(DashboardSlackConnectionRepository(scope))
            }
        } else {
            null
        }
    val slackState = slack?.state?.collectAsStateWithLifecycle()?.value
    val workspace =
        if (capability == AccountCapability.GOOGLE_WORKSPACE_FALLBACK && oauthServer == null) {
            viewModel<GoogleWorkspaceViewModel>(key = "google-workspace:$scope") {
                GoogleWorkspaceViewModel(DashboardGoogleWorkspaceRepository(scope))
            }
        } else {
            null
        }
    val workspaceState = workspace?.state?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(workspace) { workspace?.refresh() }
    val workspaceConnect = workspace?.let { rememberGoogleWorkspaceConnect(it) }
    val gmail =
        if (capability == AccountCapability.GOOGLE_MULTI_ACCOUNT) {
            viewModel<GoogleConnectionViewModel>(key = "google-connection:$scope") {
                GoogleConnectionViewModel(DashboardGoogleConnectionRepository(scope))
            }
        } else {
            null
        }
    val gmailState = gmail?.state?.collectAsStateWithLifecycle()?.value
    val gmailConnect = gmail?.let { rememberGoogleAccountConnect(it) }
    LaunchedEffect(gmail) { gmail?.refresh() }
    LaunchedEffect(slack) { slack?.refresh() }
    DisposableEffect(slack) { onDispose { slack?.cancel() } }

    // Connect sheet: catalog install + provider sign-in run here, on this page.
    val mcp: McpServersViewModel =
        viewModel(key = "service-connect:$scope:$serviceId") { McpServersViewModel(AppScope.PROFILE) }
    val mcpState by mcp.uiState.collectAsStateWithLifecycle()
    var sheetOpen by rememberSaveable(serviceId) { mutableStateOf(false) }
    var pendingSignIn by remember(serviceId) { mutableStateOf<String?>(null) }
    LaunchedEffect(sheetOpen) {
        if (sheetOpen && oauthServer == null && capability != AccountCapability.SLACK_NATIVE) {
            mcp.loadServers()
            mcp.loadCatalog()
        }
    }
    val connectPlan =
        service?.let {
            serviceConnectPlan(
                it,
                state.servers,
                mcpState.catalogEntries,
                catalogFailed = mcpState.catalogError != null,
                googleWorkspaceReady = workspaceState?.canConnect() == true,
                catalogRemoved = mcpState.catalogRemoved,
            )
        }
    val plan =
        when {
            connectPlan is ServiceConnectPlan.SignIn ||
                connectPlan == ServiceConnectPlan.GoogleWorkspace ||
                connectPlan == ServiceConnectPlan.SlackLogin -> connectPlan

            state.loading -> null

            workspace != null && workspaceState?.loaded != true -> null

            mcpState.catalogLoading || (mcpState.isLoading && mcpState.servers.isEmpty()) -> null

            else -> connectPlan
        }
    LaunchedEffect(plan) {
        val install = plan as? ServiceConnectPlan.Install ?: return@LaunchedEffect
        if (install.entry.env
                .orEmpty()
                .isNotEmpty()
        ) {
            mcp.beginCatalogSetup(install.entry)
        }
    }
    LaunchedEffect(mcpState.lastAddedServerName) {
        if (mcpState.lastAddedServerName != null) model.refresh()
    }
    // After installing an OAuth entry, go straight on to its sign-in.
    LaunchedEffect(mcpState.lastAddedServerName, mcpState.servers) {
        if (pendingSignIn == null) return@LaunchedEffect
        val name = mcpState.lastAddedServerName ?: return@LaunchedEffect
        val added = mcpState.servers.find { it.name == name } ?: return@LaunchedEffect
        pendingSignIn = null
        if (added.usesOAuth()) mcp.startMcpOAuthFlow(added) { openHttps(context, it) }
    }
    LaunchedEffect(mcpState.toastMessage) {
        if (mcpState.toastMessage == McpServersViewModel.OAUTH_CONNECTED_MESSAGE) model.refresh()
    }
    val sheetStatus =
        when {
            plan == ServiceConnectPlan.GoogleWorkspace && workspaceState != null -> {
                when {
                    workspaceState.busy -> {
                        ConnectSheetStatus("Googleでアカウントを選んで許可してください。", busy = true)
                    }

                    workspaceState.error != null -> {
                        ConnectSheetStatus(workspaceState.error, error = true)
                    }

                    workspaceState.connectedEmail != null -> {
                        ConnectSheetStatus(
                            listOf(workspaceState.connectedEmail, "接続しました。Hermesから使えます。")
                                .filter { it.isNotBlank() }
                                .joinToString(" を"),
                            done = true,
                        )
                    }

                    else -> {
                        ConnectSheetStatus()
                    }
                }
            }

            mcpState.installingCatalogEntry != null -> {
                ConnectSheetStatus("接続先を準備中…", busy = true)
            }

            mcpState.activeOAuthFlow != null -> {
                ConnectSheetStatus("ブラウザでログインして許可してください。", busy = true, cancellable = true)
            }

            mcpState.toastMessage == McpServersViewModel.OAUTH_PREPARING_MESSAGE -> {
                ConnectSheetStatus(mcpState.toastMessage, busy = true)
            }

            mcpState.toastMessage == McpServersViewModel.OAUTH_CONNECTED_MESSAGE -> {
                ConnectSheetStatus(mcpState.toastMessage, done = true)
            }

            mcpState.toastMessage != null -> {
                val message = mcpState.toastMessage.orEmpty()
                ConnectSheetStatus(message, error = !message.endsWith("…") && !message.startsWith("接続先を準備しました"))
            }

            else -> {
                ConnectSheetStatus()
            }
        }

    HermesScaffold(
        title = { if (service == null) Text("外部サービス") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = state.loading || gmailState?.busy == true,
        onRefresh = {
            model.refresh()
            gmail?.refresh()
            slack?.refresh()
            workspace?.refresh()
        },
    ) {
        if (service == null) {
            EmptyState(title = "サービスが見つかりません")
        } else {
            ExternalServiceDetailContent(
                service = service,
                state = state,
                onGmail = { NavigationController.navigateTo(SettingsGoogleConnection) },
                onOpenServer = { NavigationController.navigateTo(McpConnectionSettingsKey(serverName = it)) },
                onSetup = { NavigationController.navigateTo(McpConnectionSettingsKey(serviceId = service.id)) },
                slackState = slackState,
                onSlackConnect = { slack?.connect { url -> openHttps(context, url) } },
                onSlackCancel = { slack?.cancel() },
                onSlackRefresh = { slack?.refresh() },
                onRefresh = {
                    model.refresh()
                    gmail?.refresh()
                    workspace?.refresh()
                },
                googleWorkspace = workspaceState,
                onWorkspaceReconnect = { workspaceConnect?.invoke() },
                onWorkspaceDisconnect = { workspace?.disconnect(it) },
                gmailState = gmailState,
                onGmailConnect = { accountId -> gmailConnect?.invoke(accountId) },
                onGmailRename = { id, label -> gmail?.rename(id, label) },
                onGmailDisconnect = { id -> gmail?.disconnect(id) },
                onConnect = {
                    mcp.clearToast()
                    workspace?.clearResult()
                    sheetOpen = true
                },
            )
        }
    }
    if (service != null && sheetOpen) {
        val install = plan as? ServiceConnectPlan.Install
        ServiceConnectSheet(
            service = service,
            plan = plan,
            status = sheetStatus,
            envFields = install?.entry?.env.orEmpty(),
            envValues = mcpState.catalogInstallEnv,
            onEnv = mcp::updateCatalogEnvVar,
            onCancel = mcp::dismissOAuthFlow,
            onDismiss = {
                sheetOpen = false
                if (mcpState.activeOAuthFlow == null) mcp.clearToast()
                workspace?.clearResult()
            },
            onProceed = {
                mcp.clearToast()
                when (plan) {
                    ServiceConnectPlan.SlackLogin -> {
                        sheetOpen = false
                        slack?.connect { url -> openHttps(context, url) }
                    }

                    ServiceConnectPlan.GoogleWorkspace -> {
                        workspaceConnect?.invoke()
                    }

                    is ServiceConnectPlan.SignIn -> {
                        mcp.startMcpOAuthFlow(plan.server) { openHttps(context, it) }
                    }

                    is ServiceConnectPlan.Install -> {
                        if (plan.signInAfter) pendingSignIn = plan.entry.name
                        mcp.installCatalogEntry(plan.entry)
                    }

                    is ServiceConnectPlan.Unavailable -> {
                        sheetOpen = false
                        if (plan.exploreConnectors) {
                            com.m57.hermescontrol.NavigationController
                                .navigateTo(com.m57.hermescontrol.ConnectorCatalogKey)
                        }
                    }

                    else -> {
                        sheetOpen = false
                    }
                }
            },
        )
    }
}
