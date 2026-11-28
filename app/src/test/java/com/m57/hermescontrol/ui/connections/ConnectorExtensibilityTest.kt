package com.m57.hermescontrol.ui.connections

import com.m57.hermescontrol.data.model.McpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorExtensibilityTest {
    @Test fun outlookMatchesAllMicrosoftAliasesAndUsesMicrosoft365Suite() {
        val outlook = requireNotNull(externalService("outlook"))
        assertEquals(ServiceCategory.MAIL, outlook.category)
        assertEquals(AuthSuite.Microsoft365, outlook.authSuite)
        assertEquals(AccountCapability.NONE, outlook.accountCapability)

        listOf("outlook", "ms-365", "ms365", "microsoft-365", "outlook-mcp", "OUTLOOK_MCP").forEach { name ->
            assertTrue("Expected $name to match outlook", outlook.matches(McpServer(name, enabled = true)))
        }
        assertFalse(outlook.matches(McpServer("gmail", enabled = true)))
    }

    @Test fun outlookServerManagedAndOAuthLabelsComeFromAuthSuite() {
        val outlook = requireNotNull(externalService("outlook"))
        val stdio = McpServer("outlook", enabled = true, transport = "stdio", command = "node")
        assertEquals(ServiceConnectPlan.ServerManaged(stdio), serviceConnectPlan(outlook, listOf(stdio), emptyList()))
        assertEquals(
            ServiceConnectionState.CONFIGURED,
            serviceConnectionState(outlook, ExternalServicesState(loading = false, servers = listOf(stdio))),
        )

        val oauth = McpServer("outlook", enabled = true, auth = "oauth", status = "disconnected")
        assertEquals(ServiceConnectPlan.SignIn(oauth), serviceConnectPlan(outlook, listOf(oauth), emptyList()))
        assertEquals("Microsoftに進む", proceedLabel(outlook, ServiceConnectPlan.SignIn(oauth)))
        assertEquals("Microsoftで接続する", oauthConnectLabel(outlook, ServiceConnectionState.NOT_CONFIGURED))
        assertTrue(connectNotes(outlook, ServiceConnectPlan.SignIn(oauth)).any { "Microsoft" in it })
    }

    @Test fun searchFindsBothGmailAndOutlookByCategoryLabel() {
        val mailMatches = externalServices.filter { it.matchesSearch("メール") }.map { it.id }
        assertTrue("gmail" in mailMatches)
        assertTrue("outlook" in mailMatches)
    }

    @Test fun resolveExternalServiceSupportsUnregisteredFutureMcpServers() {
        val custom = McpServer("linear-mcp", enabled = true, transport = "stdio", command = "npx")
        val resolved = resolveExternalService("linear-mcp", listOf(custom))
        assertNotNull(resolved)
        assertEquals("linear-mcp", resolved!!.id)
        assertEquals("Linear mcp", resolved.name)
        assertTrue(resolved.matches(custom))
        assertEquals(ServiceConnectPlan.ServerManaged(custom), serviceConnectPlan(resolved, listOf(custom), emptyList()))
        assertNull(resolveExternalService("does-not-exist", listOf(custom)))
    }

    @Test fun googleOAuthServicesIsDerivedFromAuthSuite() {
        assertEquals(setOf("gmail", "calendar", "drive", "docs", "tasks"), GOOGLE_OAUTH_SERVICES)
    }
}
