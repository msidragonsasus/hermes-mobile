package com.m57.hermescontrol.ui.connections

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DesignServices
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.model.McpCatalogEntry
import com.m57.hermescontrol.data.model.McpServer
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.data.ws.ConnectionStatus
import com.m57.hermescontrol.data.ws.HermesWsClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** High-level grouping used for search and future category filters. */
internal enum class ServiceCategory(
    val label: String,
) {
    MAIL("メール"),
    CALENDAR("カレンダー"),
    STORAGE("ファイル"),
    DOCS("ドキュメント"),
    TASKS("タスク"),
    CHAT("チャット"),
    DEV("開発・デザイン"),
    OTHER("その他"),
}

/**
 * Shared authentication suite metadata for services backed by a common provider login.
 * Adding a new suite (e.g. Microsoft 365, Atlassian) only requires adding one object here.
 */
internal sealed interface AuthSuite {
    val connectButtonLabel: String
    val proceedLabel: String
    val suiteBenefitNote: String?
    val signInNote: String

    /** Canonical server name preferred over legacy OAuth aliases, if any. */
    fun preferredOAuthServerName(serviceId: String): String? = null

    data object GoogleSuite : AuthSuite {
        override val connectButtonLabel = "Googleで接続する"
        override val proceedLabel = "Googleに進む"
        override val suiteBenefitNote =
            "Googleアカウント連携でGmail・カレンダー・Drive・ドキュメント・ToDoをまとめて使えます。"
        override val signInNote =
            "ブラウザでGoogleのログイン画面が開きます。1回の連携でGmail・カレンダー・Drive・ドキュメント・ToDoをまとめて使えます。"

        override fun preferredOAuthServerName(serviceId: String): String = "google-$serviceId"
    }

    data object Microsoft365 : AuthSuite {
        override val connectButtonLabel = "Microsoftで接続する"
        override val proceedLabel = "Microsoftに進む"
        override val suiteBenefitNote =
            "Microsoftアカウント連携でOutlookのメール・予定表・To Doをまとめて使えます。"
        override val signInNote =
            "ブラウザでMicrosoftのログイン画面が開きます。Outlookのメール・予定表・To Doの連携に使います。"
    }
}

/**
 * Declares whether a service has an app-native account management flow in addition to generic MCP servers.
 * UI screens dispatch on this capability instead of hardcoding service IDs.
 */
internal enum class AccountCapability {
    NONE,
    GOOGLE_MULTI_ACCOUNT,
    GOOGLE_WORKSPACE_FALLBACK,
    SLACK_NATIVE,
}

/** Display metadata describes use cases, never grants or infers provider permissions. */
internal data class ExternalService(
    val id: String,
    val name: String,
    val summary: String,
    val examples: List<String>,
    val aliases: Set<String>,
    val category: ServiceCategory = ServiceCategory.OTHER,
    val icon: ImageVector = Icons.Default.Hub,
    val authSuite: AuthSuite? = null,
    val accountCapability: AccountCapability = AccountCapability.NONE,
)

internal val externalServices =
    listOf(
        ExternalService(
            id = "gmail",
            name = "Gmail",
            summary = "メールの検索・確認・下書き",
            examples = listOf("大事なメールを探して要約", "受信メールを確認して返信の下書きを作成"),
            aliases = setOf("gmail", "google-gmail", "gmail-mcp"),
            category = ServiceCategory.MAIL,
            icon = Icons.Default.Email,
            authSuite = AuthSuite.GoogleSuite,
            accountCapability = AccountCapability.GOOGLE_MULTI_ACCOUNT,
        ),
        ExternalService(
            id = "outlook",
            name = "Outlook",
            summary = "メール・予定表・To Doの確認と整理",
            examples = listOf("Outlookの受信メールを確認・要約", "予定表やMicrosoft To Doのタスクを整理"),
            aliases = setOf("outlook", "ms-365", "ms365", "microsoft-365", "outlook-mcp"),
            category = ServiceCategory.MAIL,
            icon = Icons.Default.Email,
            authSuite = AuthSuite.Microsoft365,
        ),
        ExternalService(
            id = "calendar",
            name = "Google カレンダー",
            summary = "予定を調べる・日程を整理する",
            examples = listOf("今週の予定を確認", "日程調整に必要な予定を調べる"),
            aliases =
                setOf(
                    "calendar",
                    "google-calendar",
                    "gcal",
                    "google-workspace",
                    "google-workspace-mcp",
                    "workspace-mcp",
                ),
            category = ServiceCategory.CALENDAR,
            icon = Icons.Default.CalendarMonth,
            authSuite = AuthSuite.GoogleSuite,
            accountCapability = AccountCapability.GOOGLE_WORKSPACE_FALLBACK,
        ),
        ExternalService(
            id = "drive",
            name = "Google Drive",
            summary = "ファイルを探す・資料を読み解く",
            examples = listOf("関連する資料を検索", "文書を読んで要点を整理"),
            aliases =
                setOf(
                    "drive",
                    "google-drive",
                    "gdrive",
                    "google-workspace",
                    "google-workspace-mcp",
                    "workspace-mcp",
                ),
            category = ServiceCategory.STORAGE,
            icon = Icons.Default.Folder,
            authSuite = AuthSuite.GoogleSuite,
            accountCapability = AccountCapability.GOOGLE_WORKSPACE_FALLBACK,
        ),
        ExternalService(
            id = "docs",
            name = "Google ドキュメント",
            summary = "ドキュメントを読む・作成する",
            examples = listOf("ドキュメントの要点をまとめる", "メモをもとに議事録の下書きを作る"),
            aliases = setOf("docs", "google-docs", "gdocs"),
            category = ServiceCategory.DOCS,
            icon = Icons.Default.Description,
            authSuite = AuthSuite.GoogleSuite,
        ),
        ExternalService(
            id = "tasks",
            name = "Google ToDo",
            summary = "タスクを確認・追加・整理する",
            examples = listOf("期限が近いタスクを確認", "打ち合わせの宿題をタスクに追加"),
            aliases = setOf("tasks", "google-tasks", "gtasks"),
            category = ServiceCategory.TASKS,
            icon = Icons.Default.Checklist,
            authSuite = AuthSuite.GoogleSuite,
        ),
        ExternalService(
            id = "figma",
            name = "Figma",
            summary = "デザインを確認・実装の参考にする",
            examples = listOf("指定したデザインの内容を確認", "画面の構成を実装の参考にする"),
            aliases = setOf("figma", "figma-mcp"),
            category = ServiceCategory.DEV,
            icon = Icons.Default.DesignServices,
        ),
        ExternalService(
            id = "slack",
            name = "Slack",
            summary = "会話を検索・チームの情報を確認する",
            examples = listOf("関連する会話を探す", "チャンネルの話題を整理"),
            aliases = setOf("slack", "slack-mcp"),
            category = ServiceCategory.CHAT,
            icon = Icons.AutoMirrored.Filled.Chat,
            accountCapability = AccountCapability.SLACK_NATIVE,
        ),
        ExternalService(
            id = "dropbox",
            name = "Dropbox",
            summary = "ファイルを探す・内容を確認する",
            examples = listOf("必要なファイルを検索", "保存した資料の内容を確認"),
            aliases = setOf("dropbox", "dropbox-mcp"),
            category = ServiceCategory.STORAGE,
            icon = Icons.Default.Folder,
        ),
        ExternalService(
            id = "github",
            name = "GitHub",
            summary = "コード・Issue・変更内容を確認する",
            examples = listOf("リポジトリのコードを調べる", "Issueやプルリクエストを確認"),
            aliases = setOf("github", "github-mcp"),
            category = ServiceCategory.DEV,
            icon = Icons.Default.Code,
        ),
        ExternalService(
            id = "notion",
            name = "Notion",
            summary = "ページを探す・ナレッジを整理する",
            examples = listOf("関連するページを探す", "メモや議事録の要点を整理"),
            aliases = setOf("notion", "notion-mcp"),
            category = ServiceCategory.DOCS,
            icon = Icons.Default.Description,
        ),
    )

/** Match explicit names only. A URL, an env value, or an English description is not identity. */
internal fun ExternalService.matches(server: McpServer): Boolean = server.name.normalizedServiceName() in aliases

/** Catalog entries use the same explicit identity rules as configured connections. */
internal fun ExternalService.matches(entry: McpCatalogEntry): Boolean = entry.name.normalizedServiceName() in aliases

internal fun ExternalService.matchesSearch(query: String): Boolean {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return true
    return listOf(name, summary, category.label, examples.joinToString(" "), aliases.joinToString(" "))
        .any { it.contains(trimmed, ignoreCase = true) }
}

private fun String.normalizedServiceName(): String = lowercase().replace('_', '-')

/** Prefer the suite's canonical OAuth connection when an older per-service alias is also registered. */
internal fun ExternalService.oauthServer(servers: List<McpServer>): McpServer? {
    // Slack has its own validated login and account management API.
    if (accountCapability == AccountCapability.SLACK_NATIVE) return null
    val matched = servers.filter { matches(it) && it.usesOAuth() }
    return matched.firstOrNull { isPreferredOAuthServer(it) } ?: matched.firstOrNull()
}

internal fun ExternalService.isPreferredOAuthServer(server: McpServer?): Boolean {
    val preferred = authSuite?.preferredOAuthServerName(id) ?: return false
    return server?.name?.normalizedServiceName() == preferred
}

internal fun externalService(id: String): ExternalService? = externalServices.find { it.id == id }

/**
 * Resolves a known catalog service or synthesizes a generic descriptor for an unregistered server,
 * allowing future MCP connectors to open through the unified detail screen without code changes.
 */
internal fun resolveExternalService(
    id: String,
    servers: List<McpServer>,
): ExternalService? {
    externalService(id)?.let { return it }
    val normalized = id.normalizedServiceName()
    val server = servers.find { it.name.normalizedServiceName() == normalized } ?: return null
    return ExternalService(
        id = server.name,
        name = actionLabel(server.name),
        summary = "Hermesサーバー上の外部サービス接続",
        examples = listOf("接続先が公開しているアクションを利用"),
        aliases = setOf(server.name.normalizedServiceName()),
        category = ServiceCategory.OTHER,
        icon = Icons.Default.Hub,
    )
}

internal data class ExternalServicesState(
    val loading: Boolean = true,
    val servers: List<McpServer> = emptyList(),
    val gmail: GoogleConnectionStatus? = null,
    val mcpError: Boolean = false,
    val gmailError: Boolean = false,
    val hasLoaded: Boolean = !loading,
    val official: ConnectorInventory = ConnectorInventory(),
    val workspace: GoogleConnectionStatus? = null,
    val slack: SlackConnectionStatus? = null,
    val officialLoading: Boolean = false,
)

internal interface ExternalServicesRepository {
    suspend fun servers(): List<McpServer>

    suspend fun gmail(): GoogleConnectionStatus

    suspend fun connectors(): ConnectorInventory = ConnectorInventory()

    suspend fun workspace(): GoogleConnectionStatus? = null

    suspend fun slack(): SlackConnectionStatus? = null
}

internal class DashboardExternalServicesRepository(
    private val scope: String,
) : ExternalServicesRepository {
    private val api = ApiClient.hermesApi
    private val google = DashboardGoogleConnectionRepository(scope)

    override suspend fun servers(): List<McpServer> {
        check(scope == AppScope.connectionKey())
        val response = api.getMcpServers(AppScope.PROFILE)
        check(scope == AppScope.connectionKey())
        check(response.isSuccessful)
        return requireNotNull(response.body()).servers
    }

    override suspend fun gmail(): GoogleConnectionStatus = google.status()

    override suspend fun workspace() = DashboardGoogleWorkspaceRepository(scope).status()

    override suspend fun slack() = DashboardSlackConnectionRepository(scope).status()

    override suspend fun connectors(): ConnectorInventory {
        if ((AuthManager.activeProfileId.value ?: AppScope.PROFILE) != AppScope.PROFILE) return ConnectorInventory()
        // REST may be ready several seconds before the socket after returning from the browser.
        if (HermesWsClient.connectionStatus.value != ConnectionStatus.CONNECTED) {
            withTimeoutOrNull(5_000) {
                HermesWsClient.connectionStatus.first { it == ConnectionStatus.CONNECTED }
            } ?: return ConnectorInventory(incomplete = true)
        }
        val result =
            try {
                HermesConnectors.current(scope).inventory()
            } catch (error: HermesWsClient.HermesRpcException) {
                if (error.code == -32601) return ConnectorInventory()
                ConnectorInventory(incomplete = true)
            }
        if (result.entries.isNotEmpty()) return result
        check(scope == AppScope.connectionKey())
        val terminal = api.getStatus().body()?.nous_session_valid == "terminal"
        check(scope == AppScope.connectionKey())
        return result.copy(needsLogin = terminal)
    }
}

internal class ExternalServicesViewModel(
    private val repository: ExternalServicesRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(ExternalServicesState())
    val state = mutableState.asStateFlow()
    private var refreshing = false

    fun refresh() {
        if (refreshing) return
        refreshing = true
        // Keep the detail route stable while refreshing. A failed read clears its inventory.
        val previous = mutableState.value
        mutableState.value = previous.copy(loading = true, officialLoading = true)
        viewModelScope.launch {
            try {
                val servers = async { read { repository.servers() } }
                val gmail = async { read { repository.gmail() } }
                val official = async { read { repository.connectors() } }
                val workspace = async { read { repository.workspace() } }
                val slack = async { read { repository.slack() } }
                val serverResult = servers.await()
                val gmailResult = gmail.await()
                mutableState.value =
                    ExternalServicesState(
                        loading = false,
                        servers = serverResult.getOrDefault(emptyList()),
                        gmail = gmailResult.getOrNull(),
                        mcpError = serverResult.isFailure,
                        gmailError = gmailResult.isFailure,
                        slack = slack.await().getOrNull(),
                        workspace = workspace.await().getOrNull(),
                        official = previous.official,
                        officialLoading = true,
                    )
                mutableState.value =
                    mutableState.value.copy(
                        official = official.await().getOrDefault(ConnectorInventory(incomplete = true)),
                        officialLoading = false,
                    )
            } finally {
                refreshing = false
            }
        }
    }

    private suspend fun <T> read(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            Result.failure(IllegalStateException("unavailable"))
        }
}

internal enum class ServiceConnectionState(
    val label: String,
) {
    CHECKING("確認中"),
    UNKNOWN("確認できません"),
    NEEDS_ATTENTION("確認が必要"),
    CONFIGURED("接続設定あり"),
    CONNECTED("接続済み"),
    DISABLED("無効"),
    NOT_CONFIGURED("未設定"),
}

internal fun serviceConnectionState(
    service: ExternalService,
    state: ExternalServicesState,
): ServiceConnectionState {
    if (state.loading) return ServiceConnectionState.CHECKING
    val oauthServer = service.oauthServer(state.servers)
    if (service.accountCapability == AccountCapability.GOOGLE_MULTI_ACCOUNT &&
        !service.isPreferredOAuthServer(oauthServer) &&
        !state.gmailError
    ) {
        val google = state.gmail
        if (google?.accounts?.any { it.state != "connected" } == true || google?.state == "reauth_required") {
            return ServiceConnectionState.NEEDS_ATTENTION
        }
        if (google?.accounts?.any { it.state == "connected" } == true || google?.state == "connected") {
            return ServiceConnectionState.CONNECTED
        }
    }
    if (oauthServer != null) return oauthServer.oauthConnectionState()
    if (service.accountCapability == AccountCapability.GOOGLE_WORKSPACE_FALLBACK) {
        val workspace = state.workspace
        if (workspace?.state == "reauth_required" || workspace?.accounts?.any { it.state != "connected" } == true) {
            return ServiceConnectionState.NEEDS_ATTENTION
        }
        if (workspace?.state == "connected" || workspace?.accounts?.any { it.state == "connected" } == true) {
            return ServiceConnectionState.CONNECTED
        }
    }
    if (service.accountCapability == AccountCapability.SLACK_NATIVE && state.slack?.state == "authorized") {
        return if (state.slack.enabled) ServiceConnectionState.CONNECTED else ServiceConnectionState.DISABLED
    }
    val servers = state.servers.filter(service::matches)
    if (servers.any { it.enabled && (!it.error.isNullOrBlank() || it.status in setOf("error", "failed")) }) {
        return ServiceConnectionState.NEEDS_ATTENTION
    }
    if (servers.any { it.enabled }) return ServiceConnectionState.CONFIGURED
    if (servers.isNotEmpty()) return ServiceConnectionState.DISABLED
    if (state.mcpError || (service.accountCapability == AccountCapability.GOOGLE_MULTI_ACCOUNT && state.gmailError)) {
        return ServiceConnectionState.UNKNOWN
    }
    return ServiceConnectionState.NOT_CONFIGURED
}

internal fun McpServer.oauthConnectionState(): ServiceConnectionState =
    when {
        !enabled -> {
            ServiceConnectionState.DISABLED
        }

        status.equals("connected", ignoreCase = true) && error.isNullOrBlank() -> {
            ServiceConnectionState.CONNECTED
        }

        else -> {
            ServiceConnectionState.NEEDS_ATTENTION
        }
    }

/** Never show credentials, URL parameters, paths, or fragments in a catalog card. */
internal fun connectionHost(url: String?): String? =
    runCatching {
        java.net
            .URI(url.orEmpty())
            .takeIf { it.scheme in setOf("http", "https") }
            ?.host
    }.getOrNull()

/** Tool names the matched connections reported, in server order, without duplicates. */
internal fun serviceActions(servers: List<McpServer>): List<String> =
    servers
        .filter { it.enabled }
        .flatMap { it.tools.orEmpty() }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

/** "slack_get_reactions" -> "Slack get reactions". Display only; the name is not interpreted. */
internal fun actionLabel(name: String): String =
    name
        .replace('_', ' ')
        .replace('-', ' ')
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .replaceFirstChar { it.uppercase() }

/** A permitted but never linked account is still a catalog entry. Keep broken grants discoverable. */
internal fun ServiceConnectionState.inCatalog(): Boolean =
    this == ServiceConnectionState.NOT_CONFIGURED || this == ServiceConnectionState.DISABLED ||
        this == ServiceConnectionState.UNKNOWN

internal data class ConnectorDirectory(
    val official: List<HermesConnector>,
    val services: List<ExternalService>,
    val servers: List<McpServer>,
) {
    val empty get() = official.isEmpty() && services.isEmpty() && servers.isEmpty()
}

internal fun ExternalServicesState.directory(
    catalog: Boolean,
    query: String,
    attention: Boolean,
): ConnectorDirectory {
    val snapshot = if (loading) copy(loading = false) else this

    fun visible(status: ServiceConnectionState) =
        status.inCatalog() == catalog && (!attention || status == ServiceConnectionState.NEEDS_ATTENTION)

    return ConnectorDirectory(
        official = official.entries.filter { visible(it.state) && it.service.matchesSearch(query) },
        services =
            externalServices.filter { service ->
                val status = serviceConnectionState(service, snapshot)
                // Core v1 retired the installer. Keep local account setup and existing MCP connections.
                val local =
                    !official.supported || service.accountCapability != AccountCapability.NONE ||
                        servers.any(service::matches)
                local && visible(status) && service.matchesSearch(query)
            },
        servers =
            servers.filter { server ->
                server.enabled != catalog && externalServices.none { it.matches(server) } &&
                    server.name.contains(query.trim(), true) &&
                    (!attention || !server.error.isNullOrBlank() || server.status in setOf("error", "failed"))
            },
    )
}
