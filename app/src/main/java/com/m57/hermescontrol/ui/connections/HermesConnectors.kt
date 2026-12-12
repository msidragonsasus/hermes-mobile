package com.m57.hermescontrol.ui.connections

import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.ws.HermesWsClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.net.URI

private val slugPattern = Regex("[a-z0-9][a-z0-9_-]*")

internal data class HermesConnector(
    val slug: String,
    val state: ServiceConnectionState,
    val name: String = actionLabel(slug),
    val description: String = "",
    val category: String = "",
    val disabledTools: Set<String> = emptySet(),
    val reconnect: Boolean = false,
) {
    // Keep hosted grants independent of local OAuth, even when the names are identical.
    val service: ExternalService
        get() =
            ExternalService(
                id = slug,
                name = name,
                summary = description.ifBlank { category.ifBlank { "Nous Portal" } },
                examples = listOf(category).filter(String::isNotBlank),
                aliases = setOf(slug),
            )
}

internal data class ConnectorInventory(
    val entries: List<HermesConnector> = emptyList(),
    val incomplete: Boolean = false,
    val needsLogin: Boolean = false,
    val supported: Boolean = false,
)

internal class HermesConnectors(
    private val rpc: suspend (String, Map<String, Any>) -> Map<*, *>,
) {
    private val account = mapOf("owner" to mapOf("type" to "account"))

    suspend fun inventory(): ConnectorInventory {
        val response = rpc("connectors.list", account)
        if (response["available"] == false) return ConnectorInventory()
        check(response["available"] == true)
        val rows = response.rows("connectors").bySlug("connector")
        val catalog =
            try {
                rpc("connectors.catalog", emptyMap()).rows("connectors").bySlug("slug")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        val entries =
            (rows.keys + catalog.orEmpty().keys)
                .map { slug ->
                    val row = rows[slug]
                    val entry = catalog?.get(slug)
                    val status = row?.get("connection_status")
                    val connected = row?.get("connected")
                    val state =
                        when {
                            row == null -> ServiceConnectionState.NOT_CONFIGURED
                            row["enabled"] == false -> ServiceConnectionState.DISABLED
                            row["enabled"] != true || connected !is Boolean -> ServiceConnectionState.UNKNOWN
                            connected && status == "active" -> ServiceConnectionState.CONNECTED
                            !connected && status in setOf(null, "inactive") -> ServiceConnectionState.NOT_CONFIGURED
                            else -> ServiceConnectionState.NEEDS_ATTENTION
                        }
                    HermesConnector(
                        slug,
                        state,
                        (entry?.get("name") as? String)?.takeIf(String::isNotBlank) ?: actionLabel(slug),
                        (entry?.get("description") as? String).orEmpty(),
                        (entry?.get("category") as? String).orEmpty(),
                        (row?.get("gateway_disabled_tools") as? List<*>)?.filterIsInstance<String>().orEmpty().toSet(),
                        reconnect = connected == true && status in setOf("expired", "revoked", "failed", "inactive"),
                    )
                }.sortedBy { it.name.lowercase() }
        return ConnectorInventory(entries, incomplete = catalog == null, supported = true)
    }

    suspend fun actions(connector: HermesConnector): List<String> {
        val listing = rpc("connectors.tools", mapOf("slug" to connector.slug))
        check(listing["connector"] == connector.slug && listing["stale"] == false)
        return listing
            .rows("tools")
            .mapNotNull {
                val name = (it["slug"] as? String)?.takeIf(String::isNotBlank)
                name?.takeIf { tool -> tool !in connector.disabledTools && it["deprecated"] == false }
            }.distinct()
    }

    /** Only the member's revision may be used. An organization restriction cannot be toggled here. */
    suspend fun editableRevision(slug: String): String? {
        val layers = rpc("connectors.policy.get", emptyMap()).rows("layers")
        for (layer in layers.filter { it["kind"] != "member" }) {
            val body = layer["body"] as? Map<*, *> ?: return null
            val allowed =
                when (body["mode"]) {
                    "unrestricted" -> true
                    "allow" -> (body["connectors"] as? List<*>)?.contains(slug) == true
                    "deny" -> (body["disabled_connectors"] as? List<*>)?.contains(slug) == false
                    else -> false
                }
            if (!allowed) return null
        }
        return (layers.singleOrNull { it["kind"] == "member" }?.get("revision") as? String)
            ?.takeIf(String::isNotBlank)
    }

    suspend fun setEnabled(
        slug: String,
        enabled: Boolean,
        revision: String,
    ) {
        require(slug.matches(slugPattern) && revision.isNotBlank())
        val change = mapOf("type" to "connector", "connector" to slug, "enabled" to enabled)
        val response = rpc("connectors.policy.set", mapOf("change" to change, "expected_revision" to revision))
        check(response["revision"] is String)
    }

    /** Send once, poll only reads. Never keep the approval link in screen state. */
    suspend fun connect(
        connector: HermesConnector,
        open: (String) -> Unit,
    ): Boolean {
        val slug = connector.slug
        require(slug.matches(slugPattern))
        require(connector.state in setOf(ServiceConnectionState.NOT_CONFIGURED, ServiceConnectionState.NEEDS_ATTENTION))
        val params = mutableMapOf<String, Any>("connectors" to listOf(slug))
        if (connector.reconnect) params["reconnect"] = true
        var reply = rpc("connectors.connect", account + params)
        var opened = false
        repeat(60) {
            val target = reply.rows("targets").single { it["kind"] == "connector" && it["name"] == slug }
            when (target["state"]) {
                "connected" -> {
                    return true
                }

                "pending" -> {
                    check(reply["settled"] == false)
                }

                "initiated" -> {
                    check(reply["settled"] == false)
                    if (!opened) {
                        val url = URI(target["connect_url"] as String)
                        require(
                            url.scheme == "https" && url.host == "portal.nousresearch.com" &&
                                url.rawUserInfo == null && url.port in setOf(-1, 443),
                        )
                        open(url.toASCIIString())
                        opened = true
                    }
                }

                else -> {
                    return false
                }
            }
            val id = (reply["op_id"] as String).also { check(it.isNotBlank()) }
            delay(3_000)
            reply = rpc("connectors.operation.status", account + ("op_id" to id))
            check(reply["op_id"] == id)
        }
        return false
    }

    private fun Map<*, *>.rows(key: String) = (get(key) as List<*>).filterIsInstance<Map<*, *>>()

    private fun List<Map<*, *>>.bySlug(field: String) =
        mapNotNull { row ->
            (row[field] as? String)?.takeIf(slugPattern::matches)?.let { it to row }
        }.toMap()

    companion object {
        fun current(key: String): HermesConnectors {
            val scope = checkNotNull(HermesWsClient.connectionScope.value)
            return HermesConnectors { method, params ->
                check(AppScope.connectionKey() == key)
                HermesWsClient.connectorRequest(scope, method, params).also { check(AppScope.connectionKey() == key) }
            }
        }
    }
}
