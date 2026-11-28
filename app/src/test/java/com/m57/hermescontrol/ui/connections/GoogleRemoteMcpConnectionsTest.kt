package com.m57.hermescontrol.ui.connections

import com.m57.hermescontrol.data.model.McpCatalogEntry
import com.m57.hermescontrol.data.model.McpOAuthFlowResponse
import com.m57.hermescontrol.data.model.McpServer
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.data.remote.HermesApiService
import com.m57.hermescontrol.ui.mcp.McpServersViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class GoogleRemoteMcpConnectionsTest {
    private val googleServices = listOf("gmail", "calendar", "drive", "docs", "tasks")
    private val workspace = McpServer("workspace-mcp", enabled = true, transport = "stdio", command = "uvx")

    @Test fun officialNamesResolveToOneServiceAndTakePrecedenceOverLegacyPlans() {
        googleServices.forEach { id ->
            val server = oauthServer("google-$id")
            val catalogEntry = McpCatalogEntry(server.name, authType = "oauth")
            val service = requireNotNull(externalService(id))
            assertEquals(listOf(id), externalServices.filter { it.matches(server) }.map { it.id })
            assertEquals(listOf(id), externalServices.filter { it.matches(catalogEntry) }.map { it.id })
            assertEquals(
                ServiceConnectPlan.SignIn(server),
                serviceConnectPlan(
                    service,
                    listOf(workspace, server),
                    listOf(catalogEntry),
                    googleWorkspaceReady = true,
                ),
            )
            assertEquals(ServiceConnectionState.CONNECTED, status(id, server))
            assertEquals("Googleに進む", proceedLabel(service, ServiceConnectPlan.SignIn(server)))
        }
    }

    @Test fun legacyAndNormalizedAliasesStillMatch() {
        mapOf("gmail" to "GMAIL_MCP", "docs" to "gdocs", "tasks" to "gtasks").forEach { (id, alias) ->
            assertEquals(id, externalServices.single { it.matches(oauthServer(alias)) }.id)
        }
        val calendar = requireNotNull(externalService("calendar"))
        assertEquals(
            ServiceConnectPlan.GoogleWorkspace,
            serviceConnectPlan(calendar, listOf(workspace), emptyList(), googleWorkspaceReady = true),
        )
        assertEquals(
            ServiceConnectPlan.ServerManaged(workspace),
            serviceConnectPlan(calendar, listOf(workspace), emptyList()),
        )
    }

    @Test fun enabledOAuthNeedsAttentionUntilConnectedWithDiscoveredToolsAndNoError() {
        val server = oauthServer("google-drive")
        listOf(
            null,
            "configured",
            "disconnected",
            "parked",
            "degraded",
            "error",
            "failed",
            "auth_required",
            "unauthorized",
        ).forEach { reported ->
            assertEquals(
                reported,
                ServiceConnectionState.NEEDS_ATTENTION,
                status("drive", server.copy(status = reported)),
            )
        }
        // /api/mcp/servers omits discovered tool names (tools=null means all tools enabled);
        // server-reported status="connected" with no error confirms OAuth token presence.
        listOf<List<String>?>(null, emptyList()).forEach { tools ->
            assertEquals(ServiceConnectionState.CONNECTED, status("drive", server.copy(tools = tools)))
        }
        assertEquals(
            ServiceConnectionState.NEEDS_ATTENTION,
            status("drive", server.copy(error = "OAuthNonInteractiveError: run hermes mcp login google-drive")),
        )
        assertEquals(ServiceConnectionState.DISABLED, status("drive", server.copy(enabled = false)))
        assertEquals(
            ServiceConnectionState.CHECKING,
            serviceConnectionState(
                requireNotNull(externalService("drive")),
                ExternalServicesState(servers = listOf(server)),
            ),
        )
    }

    @Test fun gmailRemoteStatusTakesPrecedenceOverCareerSyncAndOlderOAuthAliases() {
        val gmail = requireNotNull(externalService("gmail"))
        val official = oauthServer("google-gmail").copy(status = "parked")
        val servers = listOf(oauthServer("gmail-mcp"), official)
        val state =
            ExternalServicesState(loading = false, servers = servers, gmail = GoogleConnectionStatus("connected"))
        assertEquals(ServiceConnectPlan.SignIn(official), serviceConnectPlan(gmail, servers, emptyList()))
        assertEquals(ServiceConnectionState.NEEDS_ATTENTION, serviceConnectionState(gmail, state))
        assertEquals(
            ServiceConnectionState.CONNECTED,
            serviceConnectionState(
                gmail,
                state.copy(
                    servers = listOf(official.copy(status = "connected")),
                    gmail = GoogleConnectionStatus("reauth_required"),
                ),
            ),
        )
    }

    @Test fun gmailFallsBackToCareerSyncWithoutAnOAuthServer() {
        val service = requireNotNull(externalService("gmail"))
        val nonOAuth = McpServer("google-gmail", enabled = true, auth = "header")
        listOf(emptyList(), listOf(workspace, nonOAuth)).forEach { servers ->
            val state =
                ExternalServicesState(loading = false, servers = servers, gmail = GoogleConnectionStatus("connected"))
            assertNull(service.oauthServer(servers))
            assertEquals(ServiceConnectPlan.GoogleAccount, serviceConnectPlan(service, servers, emptyList()))
            assertEquals(ServiceConnectionState.CONNECTED, serviceConnectionState(service, state))
            assertEquals(
                ServiceConnectionState.NEEDS_ATTENTION,
                serviceConnectionState(service, state.copy(gmail = GoogleConnectionStatus("reauth_required"))),
            )
        }
    }

    @Test fun legacyGmailAliasCanSignInWhileTheCatalogKeepsCareerStatus() {
        val service = requireNotNull(externalService("gmail"))
        val alias = oauthServer("gmail-mcp").copy(status = "parked")
        val state =
            ExternalServicesState(
                loading = false,
                servers = listOf(alias),
                gmail = GoogleConnectionStatus("connected"),
            )
        assertEquals(ServiceConnectPlan.SignIn(alias), serviceConnectPlan(service, state.servers, emptyList()))
        assertEquals(ServiceConnectionState.CONNECTED, serviceConnectionState(service, state))
        assertEquals(ServiceConnectionState.NEEDS_ATTENTION, alias.oauthConnectionState())
    }

    @Test fun configuredSlackStillUsesItsDedicatedLogin() {
        val slack = requireNotNull(externalService("slack"))
        assertEquals(
            ServiceConnectPlan.SlackLogin,
            serviceConnectPlan(slack, listOf(oauthServer("slack")), emptyList()),
        )
    }

    @Test fun remoteActionsUseTheConnectionState() {
        val docs = requireNotNull(externalService("docs"))
        assertEquals("Googleで接続する", oauthConnectLabel(docs, ServiceConnectionState.NOT_CONFIGURED))
        assertEquals("再認証する", oauthConnectLabel(docs, ServiceConnectionState.NEEDS_ATTENTION))
        assertEquals("再接続", oauthConnectLabel(docs, ServiceConnectionState.CONNECTED))
    }

    @Test fun googleConnectNotesExplainUnifiedLoginAndGmailIsNotLimitedToCareer() {
        val gmail = requireNotNull(externalService("gmail"))
        assertFalse(gmail.summary.contains("就活"))
        assertTrue(gmail.examples.none { it.contains("企業") || it.contains("就活") })
        val notes = connectNotes(gmail, ServiceConnectPlan.SignIn(oauthServer("google-gmail")))
        assertTrue(notes.any { "まとめて" in it && "カレンダー" in it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun gmailKeepsItsRouteDuringRefreshAndDropsTheInventoryOnFailure() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val server = oauthServer("google-gmail")
                val service = requireNotNull(externalService("gmail"))
                var fail = false
                val repository =
                    object : ExternalServicesRepository {
                        override suspend fun servers(): List<McpServer> {
                            check(!fail)
                            return listOf(server)
                        }

                        override suspend fun gmail() = GoogleConnectionStatus("disconnected")
                    }
                val model = ExternalServicesViewModel(repository)
                assertFalse(model.state.value.hasLoaded)
                model.refresh()
                advanceUntilIdle()
                fail = true
                model.refresh()
                assertTrue(model.state.value.hasLoaded)
                assertEquals(server, service.oauthServer(model.state.value.servers))
                assertEquals(ServiceConnectionState.CHECKING, serviceConnectionState(service, model.state.value))
                advanceUntilIdle()
                assertTrue(model.state.value.mcpError)
                assertNull(service.oauthServer(model.state.value.servers))
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun immediateOAuthFailureShowsGuidanceAndLeavesNoActiveFlow() =
        runTest {
            val server = oauthServer("google-gmail")
            val api = mockk<HermesApiService>()
            val errorResponse = McpOAuthFlowResponse("flow", server.name, "error", error = "OAuthNonInteractiveError")
            coEvery { api.authMcpServer(server.name) } returns Response.success(errorResponse)
            mockkObject(ApiClient)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                every { ApiClient.hermesApi } returns api
                val model = McpServersViewModel()
                val expectedMessage = "ログインを完了できませんでした。もう一度試してください。"
                model.startMcpOAuthFlow(server) { error("A failed flow must never open the browser") }
                val result = model.uiState.first { it.toastMessage != McpServersViewModel.OAUTH_PREPARING_MESSAGE }
                assertEquals(expectedMessage, result.toastMessage)
                assertNull(result.activeOAuthFlow)
            } finally {
                Dispatchers.resetMain()
                unmockkObject(ApiClient)
            }
        }

    private fun status(
        id: String,
        server: McpServer,
    ): ServiceConnectionState =
        serviceConnectionState(
            requireNotNull(externalService(id)),
            ExternalServicesState(loading = false, servers = listOf(server)),
        )

    private fun oauthServer(name: String) =
        McpServer(
            name,
            transport = "http",
            url = "https://example.test/mcp",
            enabled = true,
            status = "connected",
            auth = "oauth",
            tools = listOf("example_tool"),
        )
}
