package com.m57.hermescontrol.ui.connections

import com.m57.hermescontrol.data.model.McpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesConnectorsTest {
    private fun row(
        slug: String,
        enabled: Boolean,
        connected: Boolean,
        status: String? = null,
    ) = mapOf("connector" to slug, "enabled" to enabled, "connected" to connected, "connection_status" to status)

    @Test fun mergesDynamicCatalogWithAccountStateWithoutOpeningOrTestingConnections() =
        runTest {
            val rows =
                listOf(
                    row("linear", true, true, "active"),
                    row("gmail", false, true, "active"),
                    row("unused", true, false),
                    row("stale", true, true, "expired"),
                )
            val catalog =
                List(70) { mapOf("slug" to "app$it", "name" to "App $it", "category" to "Productivity") } +
                    listOf(mapOf("slug" to "linear", "name" to "Linear"), mapOf("slug" to "../invalid"))
            val client =
                HermesConnectors { method, params ->
                    when (method) {
                        "connectors.list" -> {
                            assertEquals(mapOf("type" to "account"), params["owner"])
                            mapOf("available" to true, "connectors" to rows)
                        }

                        "connectors.catalog" -> {
                            mapOf("connectors" to catalog)
                        }

                        else -> {
                            error("Unexpected method")
                        }
                    }
                }
            val state =
                ExternalServicesState(
                    loading = false,
                    official = client.inventory(),
                    gmail = GoogleConnectionStatus("connected"),
                    servers = listOf(McpServer("old", enabled = false), McpServer("custom", enabled = true)),
                )
            val active = state.directory(false, "", false)
            val inactive = state.directory(true, "", false)
            assertEquals(listOf("linear", "stale"), active.official.map { it.slug })
            assertEquals(
                "stale",
                state
                    .directory(false, "", true)
                    .official
                    .single()
                    .slug,
            )
            assertEquals("gmail", active.services.single().id)
            assertEquals("custom", active.servers.single().name)
            assertEquals("old", inactive.servers.single().name)
            assertEquals(72, inactive.official.size)
            assertEquals(70, state.directory(true, "productivity", false).official.size)
            assertEquals(
                "app69",
                state
                    .directory(true, "App 69", false)
                    .official
                    .single()
                    .slug,
            )
            assertEquals(ServiceConnectionState.DISABLED, inactive.official.single { it.slug == "gmail" }.state)
            assertTrue(active.official.intersect(inactive.official.toSet()).isEmpty())
        }

    @Test fun publicCatalogAndPartialFailureKeepIndependentSourcesUsable() =
        runTest {
            val first =
                HermesConnectors { method, _ ->
                    when (method) {
                        "connectors.list" -> mapOf("available" to true, "connectors" to emptyList<String>())
                        "connectors.catalog" -> mapOf("connectors" to listOf(mapOf("slug" to "first")))
                        else -> error("No account creation")
                    }
                }.inventory()
            assertEquals(ServiceConnectionState.NOT_CONFIGURED, first.entries.single().state)
            val fallback =
                HermesConnectors { method, _ ->
                    check(method == "connectors.list")
                    mapOf("available" to true, "connectors" to listOf(row("legacy", true, true, "active")))
                }.inventory()
            assertTrue(fallback.incomplete)
            assertEquals("legacy", fallback.entries.single().slug)
            assertFalse(HermesConnectors { _, _ -> mapOf("available" to false) }.inventory().supported)
        }

    @Test fun disabledMcpAndNativeAccountsArePartitionedByTheirOwnStatus() {
        val state =
            ExternalServicesState(
                loading = false,
                servers =
                    listOf(
                        McpServer("github", enabled = false),
                        McpServer("figma", enabled = true, error = "failed"),
                    ),
                workspace = GoogleConnectionStatus("connected"),
                slack = SlackConnectionStatus("authorized", enabled = true),
            )
        val active = state.directory(false, "", false).services.map { it.id }
        assertEquals(listOf("calendar", "drive", "figma", "slack"), active)
        assertEquals(
            "github",
            state
                .directory(true, "github", false)
                .services
                .single()
                .id,
        )
        assertEquals(
            "figma",
            state
                .directory(false, "", true)
                .services
                .single()
                .id,
        )
        assertTrue(
            active
                .intersect(
                    state
                        .directory(true, "", false)
                        .services
                        .map { it.id }
                        .toSet(),
                ).isEmpty(),
        )
    }

    @Test fun memberPolicyWritesOnlyOneRevisionAndNeverOverridesOrganization() =
        runTest {
            val member = mapOf("kind" to "member", "revision" to "member-version")
            val locked = mapOf("kind" to "org", "body" to mapOf("mode" to "deny-all"))
            val denied = HermesConnectors { _, _ -> mapOf("layers" to listOf(locked, member)) }
            assertNull(denied.editableRevision("test"))
            var writes = 0
            val client =
                HermesConnectors { method, params ->
                    if (method == "connectors.policy.get") {
                        mapOf("layers" to listOf(member))
                    } else {
                        writes++
                        assertEquals("connectors.policy.set", method)
                        assertEquals("member-version", params["expected_revision"])
                        assertEquals(
                            mapOf("connector" to "test", "type" to "connector", "enabled" to true),
                            params["change"],
                        )
                        error("revision conflict")
                    }
                }
            val revision = checkNotNull(client.editableRevision("test"))
            assertTrue(runCatching { client.setEnabled("test", true, revision) }.isFailure)
            assertEquals(1, writes)
        }

    @Test fun authorizationChecksOriginAndPollsOnlyTheRequestedOperation() =
        runTest {
            val connector = HermesConnector("linear", ServiceConnectionState.NOT_CONFIGURED)
            for (url in listOf(
                "https://portal.nousresearch.com",
                "https://portal.nousresearch.com.example.org",
                "https://user@portal.nousresearch.com",
                "http://portal.nousresearch.com",
            )) {
                val valid = url == "https://portal.nousresearch.com"
                var starts = 0
                var opened = 0
                val client =
                    HermesConnectors { method, params ->
                        val starting = method == "connectors.connect"
                        if (starting) {
                            starts++
                            assertEquals(listOf("linear"), params["connectors"])
                        } else {
                            assertEquals("connectors.operation.status", method)
                            assertEquals("request", params["op_id"])
                        }
                        val target =
                            mapOf(
                                "kind" to "connector",
                                "name" to "linear",
                                "connect_url" to url,
                                "state" to if (starting) "initiated" else "connected",
                            )
                        mapOf("op_id" to "request", "settled" to !starting, "targets" to listOf(target))
                    }
                val ok = runCatching { client.connect(connector) { opened++ } }.getOrDefault(false)
                assertEquals(valid, ok)
                assertEquals(if (valid) 1 else 0, opened)
                assertEquals(1, starts)
            }
        }
}
