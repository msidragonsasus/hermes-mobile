package com.m57.hermescontrol.data.ws

import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.remote.ServerEndpoint
import com.m57.hermescontrol.domain.hermes.ConnectionScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.JsonElement
import java.security.MessageDigest

internal enum class DisplayControl { BOT, YOU, OTHER, UNKNOWN }

internal data class DisplayLease(
    val human: Boolean,
    val viewerHash: String?,
    val epoch: Long,
) {
    fun control(viewerHash: String?): DisplayControl =
        when {
            !human -> DisplayControl.BOT
            viewerHash != null && this.viewerHash == viewerHash -> DisplayControl.YOU
            else -> DisplayControl.OTHER
        }

    companion object {
        fun parse(value: Any?): DisplayLease? {
            val fields = value as? Map<*, *> ?: return null
            val epoch = (fields["epoch"] as? Number)?.toLong() ?: return null
            val holder = fields["holder"]
            if (holder != "agent" && holder != "human") return null
            return DisplayLease(holder == "human", fields["viewer_hash"] as? String, epoch)
        }
    }
}

internal class DisplayViewer(
    val id: String,
) {
    val hash: String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { "%02x".format(it) }
}

internal data class DisplayStatus(
    val profile: String,
    val profileKey: String,
    val supported: Boolean,
    val installed: Boolean,
    val running: Boolean,
    val installCommand: String?,
    val startBlocked: Boolean,
    val needsSandboxSetup: Boolean,
    val lease: DisplayLease,
) {
    val canStart: Boolean
        get() = supported && installed && !running && !startBlocked && !needsSandboxSetup

    companion object {
        fun parse(fields: Map<*, *>): DisplayStatus? {
            return DisplayStatus(
                profile = (fields["profile"] as? String)?.takeIf(String::isNotBlank) ?: return null,
                profileKey = (fields["profile_key"] as? String)?.takeIf(String::isNotBlank) ?: return null,
                supported = fields["supported"] as? Boolean ?: return null,
                installed = fields["installed"] as? Boolean ?: return null,
                running = fields["running"] as? Boolean ?: return null,
                installCommand = (fields["install_command"] as? String)?.takeIf(String::isNotBlank),
                startBlocked = !(fields["blocker"] as? String).isNullOrBlank(),
                needsSandboxSetup = fields["image_switch"] is Map<*, *>,
                lease = DisplayLease.parse(fields["lease"]) ?: return null,
            )
        }
    }
}

internal data class DisplayThumbnail(
    val jpegDataUrl: String?,
    val suppressed: Boolean,
)

internal class DisplayObservation(
    val status: DisplayStatus,
    val viewer: DisplayViewer,
    val ticket: String,
)

internal enum class DisplayIssue { UPDATE_NEEDED, CONNECTION, REQUEST_FAILED, PROTOCOL }

internal class DisplayException(
    val issue: DisplayIssue,
) : Exception(issue.name)

internal data class DisplayConnection(
    val scope: ConnectionScope,
    val authenticationEpoch: Long,
)

/** Session-less RPCs for one bot on the existing authenticated dashboard socket. */
internal class DisplayRepository(
    private val request: suspend (DisplayConnection, String, Map<String, Any>) -> Any? =
        { connection, method, params ->
            val result = HermesWsClient.requestDisplay(connection, method, params).await()
            if (HermesWsClient.displayEndpoint(connection) == null) throw DisplayException(DisplayIssue.CONNECTION)
            result
        },
    private val socketEndpoint: (DisplayConnection) -> ServerEndpoint? = HermesWsClient::displayEndpoint,
) {
    val connections: Flow<DisplayConnection?>
        get() =
            combine(
                HermesWsClient.connectionScope,
                HermesWsClient.connectionStatus,
                AuthManager.connectionEpoch,
            ) { scope, status, epoch ->
                if (epoch % 2 != 0L || status != ConnectionStatus.CONNECTED) {
                    null
                } else {
                    scope?.takeIf(HermesWsClient::matchesCurrentScope)?.let { DisplayConnection(it, epoch) }
                }
            }

    fun events(connection: DisplayConnection): Flow<WsEvent.DisplayChanged> =
        HermesWsClient.scopedEvents.mapNotNull { observation ->
            (observation.event as? WsEvent.DisplayChanged)?.takeIf {
                observation.scope == connection.scope && socketEndpoint(connection) != null
            }
        }

    fun endpoint(connection: DisplayConnection): ServerEndpoint? = socketEndpoint(connection)

    suspend fun status(
        connection: DisplayConnection,
        profile: String,
    ): DisplayStatus = parseStatus(call(connection, profile, WsMethods.DISPLAY_STATUS), profile)

    suspend fun start(
        connection: DisplayConnection,
        profile: String,
    ): DisplayStatus = parseStatus(call(connection, profile, WsMethods.DISPLAY_START), profile)

    suspend fun thumbnail(
        connection: DisplayConnection,
        profile: String,
    ): DisplayThumbnail {
        val result = call(connection, profile, WsMethods.DISPLAY_THUMBNAIL)
        val suppressed = result["suppressed"] != null
        return DisplayThumbnail((result["data_url"] as? String)?.takeUnless { suppressed }, suppressed)
    }

    suspend fun observe(
        connection: DisplayConnection,
        profile: String,
        viewer: DisplayViewer?,
    ): DisplayObservation {
        val params = viewer?.let { mapOf("viewer_id" to it.id) }.orEmpty()
        val result = call(connection, profile, WsMethods.DISPLAY_OBSERVE, params)
        if (result["path"] != DISPLAY_SOCKET_PATH) invalidPayload()
        val status = parseStatus(result, profile)
        val viewerId = (result["viewer_id"] as? String)?.takeIf(String::isNotBlank) ?: invalidPayload()
        val ticket = (result["ticket"] as? String)?.takeIf(String::isNotBlank) ?: invalidPayload()
        return DisplayObservation(status, DisplayViewer(viewerId), ticket)
    }

    suspend fun acquire(
        connection: DisplayConnection,
        profile: String,
        viewer: DisplayViewer,
    ): DisplayLease = lease(call(connection, profile, WsMethods.DISPLAY_LEASE_ACQUIRE, mapOf("viewer_id" to viewer.id)))

    suspend fun release(
        connection: DisplayConnection,
        profile: String,
        viewer: DisplayViewer,
    ): DisplayLease = lease(call(connection, profile, WsMethods.DISPLAY_LEASE_RELEASE, mapOf("viewer_id" to viewer.id)))

    suspend fun forceRelease(
        connection: DisplayConnection,
        profile: String,
    ): DisplayLease = lease(call(connection, profile, WsMethods.DISPLAY_LEASE_RELEASE, mapOf("force" to true)))

    private suspend fun call(
        connection: DisplayConnection,
        profile: String,
        method: String,
        params: Map<String, Any> = emptyMap(),
    ): Map<*, *> {
        require(profile.isNotBlank())
        val payload =
            try {
                request(connection, method, params + ("profile" to profile))
            } catch (failure: HermesWsClient.HermesRpcException) {
                throw DisplayException(
                    when (failure.code) {
                        -32601 -> DisplayIssue.UPDATE_NEEDED
                        null, -1 -> DisplayIssue.CONNECTION
                        else -> DisplayIssue.REQUEST_FAILED
                    },
                )
            }
        return (if (payload is JsonElement) payload.toAny() else payload) as? Map<*, *> ?: invalidPayload()
    }

    private fun parseStatus(
        fields: Map<*, *>,
        profile: String,
    ): DisplayStatus = DisplayStatus.parse(fields)?.takeIf { it.profile == profile } ?: invalidPayload()

    private fun lease(fields: Map<*, *>): DisplayLease = DisplayLease.parse(fields["lease"]) ?: invalidPayload()

    private fun invalidPayload(): Nothing = throw DisplayException(DisplayIssue.PROTOCOL)

    companion object {
        const val DISPLAY_SOCKET_PATH = "/api/display/ws"
    }
}
