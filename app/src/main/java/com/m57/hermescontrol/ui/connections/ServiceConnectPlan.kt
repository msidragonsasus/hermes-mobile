package com.m57.hermescontrol.ui.connections

import com.m57.hermescontrol.data.model.McpCatalogEntry
import com.m57.hermescontrol.data.model.McpServer

/** What "〇〇に進む" does for one service. Decided only from what the server reports. */
internal sealed interface ServiceConnectPlan {
    data class Hosted(
        val slug: String,
    ) : ServiceConnectPlan

    /** Gmail: native Google account picker, then the server stores the grant. */
    data object GoogleAccount : ServiceConnectPlan

    /** Calendar/Drive: native Google account picker; the server stores it for Workspace MCP. */
    data object GoogleWorkspace : ServiceConnectPlan

    /** Slack: Hermes-managed Slack login in the browser. */
    data object SlackLogin : ServiceConnectPlan

    /** A registered HTTP connection with OAuth: open the provider's login. */
    data class SignIn(
        val server: McpServer,
    ) : ServiceConnectPlan

    /** A catalog entry can be installed first; [signInAfter] when it uses OAuth. */
    data class Install(
        val entry: McpCatalogEntry,
        val signInAfter: Boolean,
    ) : ServiceConnectPlan

    /** Already connected through a server-side connection that has no app login. */
    data class ServerManaged(
        val server: McpServer,
    ) : ServiceConnectPlan

    /** Nothing the app can start; [reason] says what is missing. */
    data class Unavailable(
        val reason: String,
        /** Hermes v1 removed the built-in catalog: send the user to the official connector catalog. */
        val exploreConnectors: Boolean = false,
    ) : ServiceConnectPlan
}

internal fun McpServer.usesOAuth(): Boolean = auth.equals("oauth", ignoreCase = true)

internal fun McpCatalogEntry.usesOAuth(): Boolean = authType.equals("oauth", ignoreCase = true)

/** Derived from [externalServices] so suite membership has a single source of truth. */
internal val GOOGLE_OAUTH_SERVICES: Set<String> =
    externalServices.filter { it.authSuite == AuthSuite.GoogleSuite }.mapTo(mutableSetOf()) { it.id }

internal fun serviceConnectPlan(
    service: ExternalService,
    servers: List<McpServer>,
    catalog: List<McpCatalogEntry>,
    catalogFailed: Boolean = false,
    googleWorkspaceReady: Boolean = false,
    catalogRemoved: Boolean = false,
): ServiceConnectPlan {
    service.oauthServer(servers)?.let { return ServiceConnectPlan.SignIn(it) }
    when (service.accountCapability) {
        AccountCapability.GOOGLE_MULTI_ACCOUNT -> {
            return ServiceConnectPlan.GoogleAccount
        }

        AccountCapability.GOOGLE_WORKSPACE_FALLBACK -> {
            if (googleWorkspaceReady) return ServiceConnectPlan.GoogleWorkspace
        }

        AccountCapability.SLACK_NATIVE -> {
            return ServiceConnectPlan.SlackLogin
        }

        AccountCapability.NONE -> {
            Unit
        }
    }
    val matched = servers.filter(service::matches)
    val entry =
        catalog.firstOrNull { service.matches(it) && !it.installed && servers.none { s -> s.name == it.name } }
    if (entry != null) return ServiceConnectPlan.Install(entry, entry.usesOAuth())
    matched.firstOrNull()?.let { return ServiceConnectPlan.ServerManaged(it) }
    if (catalogRemoved && !catalogFailed) {
        return ServiceConnectPlan.Unavailable(CATALOG_MOVED_REASON, exploreConnectors = true)
    }
    return ServiceConnectPlan.Unavailable(
        if (catalogFailed) {
            "接続方法を取得できませんでした。再読込してください。"
        } else {
            "Hermesサーバーにこのサービスの接続方法が登録されていません。"
        },
    )
}

internal const val CATALOG_MOVED_REASON =
    "このサーバーでは内蔵の接続カタログが廃止されました。「コネクタを探す」から公式コネクタを接続してください。"
