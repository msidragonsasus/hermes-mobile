package com.m57.hermescontrol.botscreen

import com.m57.hermescontrol.data.remote.ServerEndpoint
import com.m57.hermescontrol.data.ws.DisplayControl
import com.m57.hermescontrol.data.ws.DisplayIssue
import com.m57.hermescontrol.data.ws.DisplayLease
import com.m57.hermescontrol.data.ws.DisplayRepository
import com.m57.hermescontrol.data.ws.HermesWsClient
import com.m57.hermescontrol.data.ws.WsEvent
import com.m57.hermescontrol.data.ws.WsMethods
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BotScreenViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val events = MutableSharedFlow<WsEvent.DisplayChanged>(extraBufferCapacity = 8)
    private val connection = MutableStateFlow<com.m57.hermescontrol.data.ws.DisplayConnection?>(CONNECTION)
    private val calls = mutableListOf<Pair<String, Map<String, Any>>>()
    private val streams = mutableListOf<FakeStream>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun ignoresOtherProfilesAndDropsAThumbnailOvertakenByLeaseEvent() =
        runTest {
            val thumbnail = CompletableDeferred<Map<String, Any>>()
            val model =
                model(live = false) { method, _ ->
                    if (method == WsMethods.DISPLAY_THUMBNAIL) thumbnail.await() else screenFields()
                }
            model.show()
            runCurrent()
            assertEquals(DisplayControl.BOT, model.uiState.value.control)
            assertTrue(
                events.tryEmit(WsEvent.DisplayChanged("/different-profile", lease = DisplayLease(true, "other", 5))),
            )
            runCurrent()
            assertFalse(model.uiState.value.suppressed)
            assertTrue(events.tryEmit(WsEvent.DisplayChanged(PROFILE_KEY, lease = DisplayLease(true, "other", 3))))
            runCurrent()
            thumbnail.complete(mapOf("data_url" to "late preview"))
            runCurrent()
            assertTrue(model.uiState.value.suppressed)
            assertNull(model.uiState.value.jpegDataUrl)
            advanceTimeBy(4_001)
            assertEquals(DisplayControl.OTHER, model.uiState.value.control)
            assertEquals(1, calls.count { it.first == WsMethods.DISPLAY_THUMBNAIL })
            model.hide()
            advanceTimeBy(8_001)
            assertEquals(1, calls.count { it.first == WsMethods.DISPLAY_THUMBNAIL })
            assertEquals(BotScreenUiState(), model.uiState.value)
        }

    @Test
    fun pollsUntilTheLastPreviewHides() =
        runTest {
            val model = model(live = false) { _, _ -> screenFields(running = false) }
            model.showPreview()
            model.showPreview()
            runCurrent()
            assertEquals(1, calls.count { it.first == WsMethods.DISPLAY_STATUS })

            model.hidePreview()
            advanceTimeBy(4_001)
            assertEquals(2, calls.count { it.first == WsMethods.DISPLAY_STATUS })

            model.hidePreview()
            advanceTimeBy(4_001)
            assertEquals(2, calls.count { it.first == WsMethods.DISPLAY_STATUS })
            assertEquals(BotScreenUiState(), model.uiState.value)
        }

    @Test
    fun startsAStoppedScreenAndClearsStateOnConnectionLoss() =
        runTest {
            val model = model(live = false) { method, _ -> screenFields(running = method == WsMethods.DISPLAY_START) }
            model.show()
            runCurrent()
            assertFalse(
                model.uiState.value.status!!
                    .running,
            )
            model.start()
            assertTrue(model.uiState.value.busy)
            runCurrent()
            assertTrue(
                model.uiState.value.status!!
                    .running,
            )
            assertFalse(model.uiState.value.busy)
            connection.value = null
            runCurrent()
            assertNull(model.uiState.value.status)
            assertEquals(DisplayIssue.CONNECTION, model.uiState.value.issue)
            model.hide()
        }

    @Test
    fun controlEvictionAndExpiredTicketReobserveThenUserCanForceAndTakeControl() =
        runTest {
            var lease = leaseFields()
            val model =
                model(live = true) { method, _ ->
                    when (method) {
                        WsMethods.DISPLAY_OBSERVE -> observeFields(lease)
                        WsMethods.DISPLAY_LEASE_ACQUIRE -> mapOf("lease" to leaseFields("human", "ba7816bf8f01", 2))
                        WsMethods.DISPLAY_LEASE_RELEASE -> mapOf("lease" to leaseFields(epoch = 4))
                        else -> screenFields(lease = lease)
                    }
                }
            model.show()
            runCurrent()
            streams.first().ended.value = StreamEnd.fromCloseCode(4401)
            runCurrent()
            assertSame(streams[1], model.uiState.value.stream)
            model.ready(streams[1])
            model.takeOver()
            runCurrent()
            assertEquals(DisplayControl.YOU, model.uiState.value.control)

            lease = leaseFields("human", "other", 3)
            streams[1].ended.value = StreamEnd.fromCloseCode(4000)
            runCurrent()
            assertSame(streams[2], model.uiState.value.stream)
            assertEquals(DisplayControl.OTHER, model.uiState.value.control)
            assertEquals("abc", calls.last { it.first == WsMethods.DISPLAY_OBSERVE }.second["viewer_id"])
            model.forceHandBack(DisplayLease(true, "stale", 2))
            runCurrent()
            assertEquals(0, calls.count { it.first == WsMethods.DISPLAY_LEASE_RELEASE })
            model.forceHandBack(model.uiState.value.lease!!)
            runCurrent()
            assertEquals(DisplayControl.BOT, model.uiState.value.control)
            assertEquals(mapOf("profile" to PROFILE, "force" to true), calls.last().second)
            model.hide()
            assertTrue(streams[2].disconnected)
            assertEquals(BotScreenUiState(), model.uiState.value)
        }

    @Test
    fun hostDenialDesktopGoneAndNetworkLossWaitForExplicitReconnect() =
        runTest {
            val model =
                model(live = true) { method, _ ->
                    if (method == WsMethods.DISPLAY_OBSERVE) observeFields() else screenFields()
                }
            model.show()
            runCurrent()
            val cases = mapOf(4403 to StreamEnd.NOT_ALLOWED, 4001 to StreamEnd.DESKTOP_GONE, 1006 to StreamEnd.LOST)
            for ((code, expected) in cases) {
                val count = streams.size
                streams.last().ended.value = StreamEnd.fromCloseCode(code)
                runCurrent()
                assertNull(model.uiState.value.stream)
                assertEquals(expected, model.uiState.value.streamEnd)
                assertEquals(count, streams.size)
                model.reconnect()
                runCurrent()
                assertEquals(count + 1, streams.size)
            }
            model.hide()
        }

    @Test
    fun missingMethodIsAStableUpgradeState() =
        runTest {
            val model = model(live = false) { _, _ -> throw HermesWsClient.HermesRpcException("missing", -32601) }
            model.show()
            runCurrent()
            assertEquals(DisplayIssue.UPDATE_NEEDED, model.uiState.value.issue)
            advanceTimeBy(12_001)
            assertEquals(1, calls.size)
            assertTrue(streams.isEmpty())
            model.hide()
        }

    @Test
    fun intentionalExitReleasesOwnerByIdButRpcLossKeepsTheLease() =
        runTest {
            val lease = leaseFields("human", "ba7816bf8f01", 2)
            val model =
                model(live = true) { method, _ ->
                    when (method) {
                        WsMethods.DISPLAY_OBSERVE -> observeFields(lease)
                        WsMethods.DISPLAY_LEASE_RELEASE -> mapOf("lease" to leaseFields(epoch = 3))
                        else -> screenFields(lease = lease)
                    }
                }
            model.show()
            runCurrent()
            assertEquals(DisplayControl.YOU, model.uiState.value.control)
            val first = streams.single()
            connection.value = null
            runCurrent()
            assertFalse(first.disconnected)
            assertEquals(StreamEnd.LOST, first.ended.value)
            assertTrue(calls.none { it.first == WsMethods.DISPLAY_LEASE_RELEASE })

            connection.value = CONNECTION
            runCurrent()
            val next = streams.last()
            model.hide()
            runCurrent()
            assertTrue(next.disconnected)
            assertEquals(
                WsMethods.DISPLAY_LEASE_RELEASE to mapOf("profile" to PROFILE, "viewer_id" to "abc"),
                calls.last(),
            )
            assertEquals(BotScreenUiState(), model.uiState.value)
        }

    private fun model(
        live: Boolean,
        response: suspend (String, Map<String, Any>) -> Any?,
    ): BotScreenViewModel {
        val repository =
            DisplayRepository(
                request = { _, method, params ->
                    calls += method to params
                    response(method, params)
                },
                socketEndpoint = { ServerEndpoint.parse("https://gateway.test/hermes/") },
            )
        return BotScreenViewModel(PROFILE, live, repository, connection, { events }) { _, _ ->
            FakeStream().also(streams::add)
        }
    }

    private class FakeStream : BotScreenStream {
        override val ended = MutableStateFlow<StreamEnd?>(null)
        override val frames = Channel<ByteString>()
        var disconnected = false

        override fun send(bytes: ByteString): Boolean = true

        override fun disconnect() {
            disconnected = true
        }

        override fun fail() {
            ended.value = StreamEnd.LOST
        }
    }
}
