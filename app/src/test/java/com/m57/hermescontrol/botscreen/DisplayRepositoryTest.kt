package com.m57.hermescontrol.botscreen

import com.m57.hermescontrol.data.ws.DisplayConnection
import com.m57.hermescontrol.data.ws.DisplayControl
import com.m57.hermescontrol.data.ws.DisplayException
import com.m57.hermescontrol.data.ws.DisplayIssue
import com.m57.hermescontrol.data.ws.DisplayLease
import com.m57.hermescontrol.data.ws.DisplayRepository
import com.m57.hermescontrol.data.ws.EventParser
import com.m57.hermescontrol.data.ws.HermesWsClient
import com.m57.hermescontrol.data.ws.WsEvent
import com.m57.hermescontrol.data.ws.WsMethods
import com.m57.hermescontrol.domain.hermes.ConnectionScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal const val PROFILE = "research"
internal const val PROFILE_KEY = "/home/test/.hermes/profiles/research"
internal val CONNECTION = DisplayConnection(ConnectionScope("gateway", "connection", "default", "process", 1), 2)

internal fun leaseFields(
    holder: String = "agent",
    hash: String? = null,
    epoch: Long = 1L,
): Map<String, Any?> = mapOf("holder" to holder, "viewer_hash" to hash, "epoch" to epoch)

internal fun screenFields(
    running: Boolean = true,
    lease: Map<String, Any?> = leaseFields(),
): Map<String, Any?> =
    mapOf(
        "profile" to PROFILE,
        "profile_key" to PROFILE_KEY,
        "supported" to true,
        "installed" to true,
        "running" to running,
        "lease" to lease,
    )

internal fun observeFields(lease: Map<String, Any?> = leaseFields()): Map<String, Any?> =
    screenFields(lease = lease) +
        mapOf("viewer_id" to "abc", "ticket" to "synthetic-ticket", "path" to "/api/display/ws")

class DisplayRepositoryTest {
    @Test
    fun everyRequestExplicitlyTargetsTheBot() =
        runTest {
            val calls = mutableListOf<Pair<String, Map<String, Any>>>()
            val repository =
                DisplayRepository(
                    request = { connection, method, params ->
                        assertEquals(CONNECTION, connection)
                        calls += method to params
                        when (method) {
                            WsMethods.DISPLAY_OBSERVE -> {
                                observeFields()
                            }

                            WsMethods.DISPLAY_THUMBNAIL -> {
                                mapOf(
                                    "data_url" to "synthetic",
                                    "suppressed" to "human_has_control",
                                )
                            }

                            else -> {
                                screenFields()
                            }
                        }
                    },
                )
            assertEquals(PROFILE_KEY, repository.status(CONNECTION, PROFILE).profileKey)
            assertTrue(repository.start(CONNECTION, PROFILE).running)
            val thumbnail = repository.thumbnail(CONNECTION, PROFILE)
            assertTrue(thumbnail.suppressed)
            assertNull(thumbnail.jpegDataUrl)
            val viewer = repository.observe(CONNECTION, PROFILE, null).viewer
            repository.observe(CONNECTION, PROFILE, viewer)
            repository.acquire(CONNECTION, PROFILE, viewer)
            repository.release(CONNECTION, PROFILE, viewer)
            repository.forceRelease(CONNECTION, PROFILE)

            assertEquals(
                listOf(
                    WsMethods.DISPLAY_STATUS to mapOf("profile" to PROFILE),
                    WsMethods.DISPLAY_START to mapOf("profile" to PROFILE),
                    WsMethods.DISPLAY_THUMBNAIL to mapOf("profile" to PROFILE),
                    WsMethods.DISPLAY_OBSERVE to mapOf("profile" to PROFILE),
                    WsMethods.DISPLAY_OBSERVE to mapOf("profile" to PROFILE, "viewer_id" to "abc"),
                    WsMethods.DISPLAY_LEASE_ACQUIRE to mapOf("profile" to PROFILE, "viewer_id" to "abc"),
                    WsMethods.DISPLAY_LEASE_RELEASE to mapOf("profile" to PROFILE, "viewer_id" to "abc"),
                    WsMethods.DISPLAY_LEASE_RELEASE to mapOf("profile" to PROFILE, "force" to true),
                ),
                calls,
            )
            assertTrue(calls.all { it.first in WsMethods.PROFILE_SCOPED_METHODS })
            assertEquals("ba7816bf8f01", viewer.hash)
            assertEquals(DisplayControl.YOU, DisplayLease(true, viewer.hash, 1).control(viewer.hash))
            assertEquals(DisplayControl.OTHER, DisplayLease(true, viewer.hash, 1).control(null))
            assertEquals(DisplayControl.OTHER, DisplayLease(true, "another-hash", 1).control(viewer.hash))
            assertEquals(DisplayControl.BOT, DisplayLease(false, null, 2).control(viewer.hash))
        }

    @Test
    fun mapsFailuresWithoutRetainingServerErrorText() =
        runTest {
            val outcomes =
                mapOf(
                    -32601 to DisplayIssue.UPDATE_NEEDED,
                    -1 to DisplayIssue.CONNECTION,
                    5300 to DisplayIssue.REQUEST_FAILED,
                )
            for ((code, expected) in outcomes) {
                val repository =
                    DisplayRepository(request = {
                        _,
                        _,
                        _,
                        ->
                        throw HermesWsClient.HermesRpcException("server text", code)
                    })
                val error = runCatching { repository.status(CONNECTION, PROFILE) }.exceptionOrNull() as DisplayException
                assertEquals(expected, error.issue)
                assertFalse(error.message.orEmpty().contains("server text"))
                assertNull(error.cause)
            }
        }

    @Test
    fun rejectsUnexpectedProfileAndViewerPath() =
        runTest {
            val repository = DisplayRepository(request = { _, _, _ -> screenFields() + ("profile" to "default") })
            val wrongProfile =
                runCatching {
                    repository.status(
                        CONNECTION,
                        PROFILE,
                    )
                }.exceptionOrNull() as DisplayException
            assertEquals(DisplayIssue.PROTOCOL, wrongProfile.issue)
            val wrongPathRepository =
                DisplayRepository(request = { _, _, _ ->
                    observeFields() +
                        ("path" to "/elsewhere")
                })
            val wrongPath =
                runCatching {
                    wrongPathRepository.observe(CONNECTION, PROFILE, null)
                }.exceptionOrNull() as DisplayException
            assertEquals(DisplayIssue.PROTOCOL, wrongPath.issue)
        }

    @Test
    fun parsesProfileScopedStatusLeaseAndInstallEvents() {
        val status =
            EventParser.parseParams(
                mapOf("type" to "display.status", "payload" to screenFields()),
            ) as WsEvent.DisplayChanged
        assertEquals(PROFILE_KEY, status.profileKey)
        assertEquals(PROFILE, status.status?.profile)
        val lease = leaseFields("human", "other", 2)
        val leaseEvent =
            EventParser.parseParams(
                mapOf("type" to "display.lease", "payload" to mapOf("profile_key" to PROFILE_KEY, "lease" to lease)),
            ) as WsEvent.DisplayChanged
        assertEquals(DisplayLease.parse(lease), leaseEvent.lease)
        val logEvent =
            EventParser.parseParams(
                mapOf(
                    "type" to "display.install.log",
                    "payload" to mapOf("profile_key" to PROFILE_KEY, "line" to "package output"),
                ),
            ) as WsEvent.DisplayChanged
        assertEquals(WsEvent.DisplayChanged(PROFILE_KEY), logEvent)
        val installEvent =
            EventParser.parseParams(
                mapOf(
                    "type" to "display.install.done",
                    "payload" to mapOf("profile_key" to PROFILE_KEY, "status" to screenFields()),
                ),
            ) as WsEvent.DisplayChanged
        assertEquals(status, installEvent)
    }
}
