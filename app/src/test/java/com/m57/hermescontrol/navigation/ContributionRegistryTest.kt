package com.m57.hermescontrol.navigation

import com.m57.hermescontrol.AuthLoginScreen
import com.m57.hermescontrol.ChatScreen
import com.m57.hermescontrol.HistoryScreen
import com.m57.hermescontrol.LandingScreen
import com.m57.hermescontrol.MemoryProviderDetailKey
import com.m57.hermescontrol.ScreenRegistry
import com.m57.hermescontrol.SettingsAbout
import com.m57.hermescontrol.SettingsAppearance
import com.m57.hermescontrol.SettingsBehavior
import com.m57.hermescontrol.SettingsChat
import com.m57.hermescontrol.SettingsConnection
import com.m57.hermescontrol.SettingsLanguage
import com.m57.hermescontrol.ToolsetDetailKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ContributionRegistryTest {
    private fun contribution(
        id: String,
        vararg destinations: DestinationMetadata,
    ) = object : AppContribution {
        override val id = id
        override val destinations = destinations.toList()
    }

    private val chat = DestinationMetadata("chat", "app/chat", ChatScreen::class, 0)
    private val history = DestinationMetadata("history", "app/history", HistoryScreen::class, 1)

    @Test
    fun preservesAllLegacyDefinitionsByIdentityAndOrder() {
        val original = ScreenRegistry.LEGACY_SCREENS
        val wrapped = ScreenRegistry.ALL_SCREENS
        assertEquals(27, wrapped.size)
        original.zip(wrapped).forEach { (before, after) -> assertSame(before, after) }
        assertEquals(
            listOf(
                "chat",
                "history",
                "profiles",
                "bots",
                "cron-jobs",
                "webhooks",
                "kanban",
                "skills",
                "toolsets",
                "plugins",
                "config",
                "mcp-servers",
                "memory",
                "model",
                "pairing",
                "keys",
                "channels",
                "providers",
                "gateway",
                "system",
                "logs",
                "processes",
                "analytics",
                "billing",
                "files",
                "achievements",
                "settings",
            ).map { "hermes/$it" },
            ScreenRegistry.contributions.destinations
                .filter { it.screen != null }
                .map { it.route },
        )
    }

    @Test
    fun reservesEverySpecializedNavigationEntryWithoutReplacingItsContent() {
        val legacy = ScreenRegistry.contributions.destinations.filter { it.route.startsWith("hermes/") }
        val specialized = legacy.filter { it.screen == null }
        assertEquals(
            listOf(
                LandingScreen::class,
                AuthLoginScreen::class,
                SettingsConnection::class,
                SettingsAppearance::class,
                SettingsLanguage::class,
                SettingsChat::class,
                SettingsBehavior::class,
                SettingsAbout::class,
                ToolsetDetailKey::class,
                MemoryProviderDetailKey::class,
                com.m57.hermescontrol.ConfigAdvancedScreen::class,
                com.m57.hermescontrol.SettingsGoogleConnection::class,
                com.m57.hermescontrol.SettingsPasswords::class,
                com.m57.hermescontrol.SettingsExternalServices::class,
                com.m57.hermescontrol.ExternalServiceDetailKey::class,
                com.m57.hermescontrol.McpConnectionSettingsKey::class,
                com.m57.hermescontrol.SettingsPermissions::class,
                com.m57.hermescontrol.SettingsNotifications::class,
                com.m57.hermescontrol.SettingsMemory::class,
                com.m57.hermescontrol.SettingsLimits::class,
                com.m57.hermescontrol.PluginCatalogKey::class,
                com.m57.hermescontrol.PluginAdvancedKey::class,
                com.m57.hermescontrol.ConnectorCatalogKey::class,
            ),
            specialized.map { it.keyType },
        )
        assertEquals(50, legacy.size)
        assertEquals(84, ScreenRegistry.contributions.destinations.size)
        val botScreen = ScreenRegistry.contributions.forRoute("shell/agent/bot-screen")
        assertEquals(com.m57.hermescontrol.BotScreenKey::class, botScreen?.keyType)
        assertEquals(NavigationRole.DRILL_DOWN, botScreen?.role)
        assertEquals(
            com.m57.hermescontrol.WorkScreen::class,
            ScreenRegistry.contributions.forRoute("worker/work")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.terminal.TerminalScreenKey::class,
            ScreenRegistry.contributions.forRoute("terminal/home")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.openresearch.OpenResearchScreenKey::class,
            ScreenRegistry.contributions.forRoute("openresearch/home")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.calendar.CalendarScreenKey::class,
            ScreenRegistry.contributions.forRoute("calendar/home")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.calendar.PayrollScreenKey::class,
            ScreenRegistry.contributions.forRoute("payroll/home")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.miniapp.workbench.CareerMyPageWorkbenchKey::class,
            ScreenRegistry.contributions.forRoute("career/mypage-workbench")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.miniapp.sdui.CareerMyPageSduiKey::class,
            ScreenRegistry.contributions.forRoute("career/mypage-sdui")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerMyPageBrowserKey::class,
            ScreenRegistry.contributions.forRoute("career/mypage-browser")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerThreadsKey::class,
            ScreenRegistry.contributions.forRoute("career/threads")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerEntityKey::class,
            ScreenRegistry.contributions.forRoute("career/entity")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerCompanySettingsKey::class,
            ScreenRegistry.contributions.forRoute("career/company-settings")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.home.HomeDetailKey::class,
            ScreenRegistry.contributions.forRoute("shell/home/detail")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.pcpower.PcPowerScreenKey::class,
            ScreenRegistry.contributions.forRoute("pc-power/home")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerEsKey::class,
            ScreenRegistry.contributions.forRoute("career/es")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerScreenKey::class,
            ScreenRegistry.contributions.forRoute("career/home")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerCompanyKey::class,
            ScreenRegistry.contributions.forRoute("career/company")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerConversationKey::class,
            ScreenRegistry.contributions.forRoute("career/conversation")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerSettingsKey::class,
            ScreenRegistry.contributions.forRoute("career/settings")?.keyType,
        )
        assertEquals(
            com.m57.hermescontrol.career.CareerMailSettingsKey::class,
            ScreenRegistry.contributions.forRoute("career/mail-settings")?.keyType,
        )
        assertSame(
            specialized.single { it.keyType == com.m57.hermescontrol.ConfigAdvancedScreen::class },
            ScreenRegistry.contributions.forRoute("hermes/config-advanced"),
        )
        assertSame(
            specialized.single { it.keyType == com.m57.hermescontrol.SettingsPasswords::class },
            ScreenRegistry.contributions.forRoute("hermes/settings-passwords"),
        )
    }

    @Test
    fun shellAddsHomeAppsAgentAndDiagnosticWhileChatKeepsItsLegacyIdentity() {
        val registry = ScreenRegistry.contributions
        listOf(TodayScreen, AppsScreen, AgentScreen).forEach {
            assertEquals(NavigationRole.ROOT, registry.forKey(it::class)?.role)
        }
        assertEquals(NavigationRole.ADVANCED, registry.forKey(ActivityScreen::class)?.role)
        assertEquals(NavigationRole.ADVANCED, registry.forKey(AdvancedScreen::class)?.role)
        assertEquals(NavigationRole.DRILL_DOWN, registry.forKey(AttentionDetailKey::class)?.role)
        assertEquals("hermes/chat", registry.forKey(ChatScreen::class)?.route)
    }

    @Test
    fun rejectsDuplicateContributionDestinationRouteAndKeyType() {
        for (registryInput in listOf(
            listOf(contribution("same", chat), contribution("same", history)),
            listOf(contribution("a", chat), contribution("b", history.copy(id = chat.id))),
            listOf(contribution("a", chat), contribution("b", history.copy(route = chat.route))),
            listOf(contribution("a", chat), contribution("b", history.copy(keyType = chat.keyType))),
            listOf(contribution("a", chat, chat)),
        )) {
            assertThrows(IllegalArgumentException::class.java) { ContributionRegistry(registryInput) }
        }
    }

    @Test
    fun rejectsBlankIdentitiesAndMismatchedScreenType() {
        for (registryInput in listOf(
            listOf(contribution(" ", chat)),
            listOf(contribution("a", chat.copy(id = ""))),
            listOf(contribution("a", chat.copy(route = " "))),
            listOf(contribution("a", history.copy(screen = ScreenRegistry.ALL_SCREENS.first()))),
        )) {
            assertThrows(IllegalArgumentException::class.java) { ContributionRegistry(registryInput) }
        }
    }

    @Test
    fun stableOrderingAcrossContributionsAndUnknownRouteDoNotFallback() {
        val registry = ContributionRegistry(listOf(contribution("b", history.copy(order = 0)), contribution("a", chat)))
        assertEquals(listOf("history", "chat"), registry.destinations.map { it.id })
        val ordered = ContributionRegistry(listOf(contribution("a", history, chat)))
        assertEquals(listOf("chat", "history"), ordered.destinations.map { it.id })
        assertNull(ordered.forRoute("missing"))
        assertNull(ordered.forKey(LandingScreen::class))
        assertFalse(ordered.destinations.isEmpty())
        assertEquals(emptyList<DestinationMetadata>(), ContributionRegistry(emptyList()).destinations)
    }
}
