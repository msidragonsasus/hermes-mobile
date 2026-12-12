package com.m57.hermescontrol

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object LandingScreen : NavKey

@Serializable data object AuthLoginScreen : NavKey

@Serializable data object ChatScreen : NavKey

@Serializable data object SettingsScreen : NavKey

@Serializable data object SkillsScreen : NavKey

@Serializable data object CronJobsScreen : NavKey

@Serializable data object WorkScreen : NavKey

@Serializable data object GatewayScreen : NavKey

@Serializable data object HistoryScreen : NavKey

@Serializable data object ProfilesScreen : NavKey

@Serializable data object BotsScreen : NavKey

@Serializable data class BotScreenKey(
    val profileName: String,
) : NavKey

@Serializable data object ToolsetsScreen : NavKey

@Serializable data class ToolsetDetailKey(
    val name: String,
    val label: String? = null,
) : NavKey

@Serializable data class MemoryProviderDetailKey(
    val name: String,
    val label: String? = null,
) : NavKey

@Serializable data object AchievementsScreen : NavKey

@Serializable data object ConfigScreen : NavKey

/** Raw schema-driven config editor behind エージェント設定 > 詳細設定. */
@Serializable data object ConfigAdvancedScreen : NavKey

@Serializable data object McpServersScreen : NavKey

@Serializable data object MemoryScreen : NavKey

@Serializable data object WebhooksScreen : NavKey

@Serializable data object ModelScreen : NavKey

@Serializable data object PairingScreen : NavKey

@Serializable data object LogsScreen : NavKey

@Serializable data object PluginsScreen : NavKey

@Serializable data object ChannelsScreen : NavKey

@Serializable data object KeysScreen : NavKey

@Serializable data object SystemScreen : NavKey

@Serializable data object KanbanScreen : NavKey

@Serializable data object ProcessesScreen : NavKey

@Serializable data object ProvidersScreen : NavKey

@Serializable data object AnalyticsScreen : NavKey

@Serializable data object BillingScreen : NavKey

@Serializable data object FilesScreen : NavKey

// ── Settings drill-down sub-pages ──────────────────────────────────────

@Serializable data object SettingsConnection : NavKey

@Serializable data object SettingsGoogleConnection : NavKey

@Serializable data object SettingsExternalServices : NavKey

@Serializable data object ConnectorCatalogKey : NavKey

@Serializable data class ExternalServiceDetailKey(
    val serviceId: String,
    val official: Boolean = false,
) : NavKey

@Serializable data class McpConnectionSettingsKey(
    val serverName: String? = null,
    val serviceId: String? = null,
) : NavKey

@Serializable data object SettingsPasswords : NavKey

@Serializable data object SettingsAppearance : NavKey

@Serializable data object SettingsLanguage : NavKey

@Serializable data object SettingsChat : NavKey

@Serializable data object SettingsBehavior : NavKey

@Serializable data object SettingsAbout : NavKey

@Serializable data object SettingsPermissions : NavKey

@Serializable data object SettingsNotifications : NavKey

@Serializable data object SettingsMemory : NavKey

@Serializable data object SettingsLimits : NavKey

/** Curated plugin catalog ("プラグインを探す"), opened from Plugins. */
@Serializable data object PluginCatalogKey : NavKey

/** Plugin providers and install-from-URL, kept off the everyday Plugins list. */
@Serializable data object PluginAdvancedKey : NavKey
