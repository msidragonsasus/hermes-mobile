package com.m57.hermescontrol.botscreen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.m57.hermescontrol.data.remote.ServerEndpoint
import com.m57.hermescontrol.data.ws.DisplayConnection
import com.m57.hermescontrol.data.ws.DisplayControl
import com.m57.hermescontrol.data.ws.DisplayException
import com.m57.hermescontrol.data.ws.DisplayIssue
import com.m57.hermescontrol.data.ws.DisplayLease
import com.m57.hermescontrol.data.ws.DisplayRepository
import com.m57.hermescontrol.data.ws.DisplayStatus
import com.m57.hermescontrol.data.ws.DisplayViewer
import com.m57.hermescontrol.data.ws.WsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal data class BotScreenUiState(
    val status: DisplayStatus? = null,
    val lease: DisplayLease? = null,
    val control: DisplayControl = DisplayControl.UNKNOWN,
    val jpegDataUrl: String? = null,
    val suppressed: Boolean = false,
    val issue: DisplayIssue? = null,
    val streamEnd: StreamEnd? = null,
    val stream: BotScreenStream? = null,
    val streaming: Boolean = false,
    val busy: Boolean = false,
)

internal class BotScreenViewModel(
    private val profile: String,
    private val live: Boolean,
    private val repository: DisplayRepository = DisplayRepository(),
    private val connections: Flow<DisplayConnection?> = repository.connections,
    private val events: (DisplayConnection) -> Flow<WsEvent.DisplayChanged> = repository::events,
    private val openStream: (ServerEndpoint, String) -> BotScreenStream = ::NativeBotScreenStream,
) : ViewModel() {
    private val state = MutableStateFlow(BotScreenUiState())
    val uiState = state.asStateFlow()

    private var previewUsers = 0
    private var lifecycleJob: Job? = null
    private var boundScope: CoroutineScope? = null
    private var connection: DisplayConnection? = null
    private var viewer: DisplayViewer? = null
    private var observeJob: Job? = null
    private var statusVersion = 0L
    private var leaseVersion = 0L
    private var acquiring = false

    // A sheet and multiple visible chat cards can share one preview ViewModel.
    fun showPreview() {
        if (previewUsers++ == 0) show()
    }

    fun hidePreview() {
        if (--previewUsers == 0) hide()
    }

    fun show() {
        if (lifecycleJob != null) return
        lifecycleJob =
            viewModelScope.launch {
                connections.collectLatest { current ->
                    clearBinding(handBack = false)
                    if (current == null) {
                        state.value = BotScreenUiState(issue = DisplayIssue.CONNECTION)
                        return@collectLatest
                    }
                    connection = current
                    coroutineScope {
                        boundScope = this
                        launch { events(current).collect(::onEvent) }
                        while (isActive) {
                            if (state.value.issue != DisplayIssue.UPDATE_NEEDED) {
                                loadStatus(current)
                                if (!live) loadThumbnail(current)
                            }
                            delay(if (live) 8_000 else 4_000)
                        }
                    }
                }
            }
    }

    fun hide() {
        val current = connection
        val closingViewer = viewer
        val snapshot = state.value
        // The close handshake can race a dropped link or an in-flight takeover.
        // An ID-scoped release on the original connection covers either case.
        val release = acquiring || snapshot.control == DisplayControl.YOU
        lifecycleJob?.cancel()
        lifecycleJob = null
        clearBinding(handBack = true)
        if (release && current != null && closingViewer != null) {
            viewModelScope.launch {
                try {
                    repository.release(current, profile, closingViewer)
                } catch (_: DisplayException) {
                    // The original connection may already be gone.
                }
            }
        }
    }

    override fun onCleared() {
        clearBinding(handBack = true)
    }

    private fun clearBinding(handBack: Boolean) {
        state.value.stream?.let { stream ->
            if (handBack) stream.disconnect() else stream.fail()
        }
        boundScope = null
        observeJob?.cancel()
        observeJob = null
        connection = null
        viewer = null
        acquiring = false
        state.value = BotScreenUiState()
    }

    private suspend fun loadStatus(current: DisplayConnection) {
        val version = statusVersion
        val status =
            try {
                repository.status(current, profile)
            } catch (failure: DisplayException) {
                if (version == statusVersion) {
                    state.value = state.value.copy(issue = failure.issue, jpegDataUrl = null)
                }
                return
            }
        if (version == statusVersion) acceptStatus(status)
        if (live && state.value.status?.running == true && state.value.streamEnd == null && viewer == null) {
            attach()
        }
    }

    private suspend fun loadThumbnail(current: DisplayConnection) {
        val before = state.value
        if (before.issue != null || before.status?.running != true || before.lease?.human != false) return
        val version = leaseVersion
        val statusAtRequest = statusVersion
        val thumbnail =
            try {
                repository.thumbnail(current, profile)
            } catch (failure: DisplayException) {
                if (failure.issue == DisplayIssue.UPDATE_NEEDED) state.value = state.value.copy(issue = failure.issue)
                state.value = state.value.copy(jpegDataUrl = null)
                return
            }
        val latest = state.value
        if (latest.status?.running == true && latest.lease?.human == false &&
            version == leaseVersion && statusAtRequest == statusVersion
        ) {
            state.value = latest.copy(jpegDataUrl = thumbnail.jpegDataUrl, suppressed = thumbnail.suppressed)
        }
    }

    private fun onEvent(event: WsEvent.DisplayChanged) {
        if (event.profileKey == null || event.profileKey != state.value.status?.profileKey) return
        event.status?.takeIf { it.profile == profile }?.let {
            acceptStatus(it)
            if (live && it.running && state.value.streamEnd == null && viewer == null) attach()
        }
        event.lease?.let(::acceptLease)
    }

    private fun acceptStatus(status: DisplayStatus) {
        val old = state.value
        if (old.status != null && old.status.profileKey != status.profileKey) return
        statusVersion++
        if (!status.running && old.stream != null) {
            old.stream.disconnect()
            observeJob?.cancel()
            observeJob = null
        }
        state.value =
            old.copy(
                status = status,
                issue = null,
                stream = old.stream.takeIf { status.running },
                streaming = old.streaming && status.running,
                streamEnd = if (!status.running && old.stream != null) StreamEnd.DESKTOP_GONE else old.streamEnd,
                jpegDataUrl = old.jpegDataUrl.takeIf { status.running },
            )
        acceptLease(status.lease)
        // A suppressed response may be newer than its first status read. The next
        // confirmed agent snapshot permits a fresh grab, never the old image.
        if (!status.lease.human && state.value.lease?.human == false && state.value.suppressed) {
            state.value = state.value.copy(suppressed = false)
        }
    }

    private fun acceptLease(lease: DisplayLease) {
        val old = state.value
        if (old.lease != null && lease.epoch < old.lease.epoch) return
        if (old.lease != lease) leaseVersion++
        state.value =
            old.copy(
                lease = lease,
                control = lease.control(viewer?.hash),
                suppressed = lease.human,
                jpegDataUrl = old.jpegDataUrl.takeUnless { lease.human || old.lease != lease },
            )
    }

    fun start() =
        perform { current ->
            val latest = state.value.status ?: return@perform
            if (!latest.canStart) return@perform
            acceptStatus(repository.start(current, profile))
            if (live && state.value.status?.running == true) attach()
        }

    fun takeOver() {
        val holder = viewer ?: return
        val snapshot = state.value
        if (!snapshot.streaming || snapshot.control !in setOf(DisplayControl.BOT, DisplayControl.OTHER)) return
        perform { current ->
            acquiring = true
            try {
                acceptLease(repository.acquire(current, profile, holder))
            } finally {
                acquiring = false
            }
        }
    }

    fun handBack() {
        val holder = viewer ?: return
        if (state.value.control != DisplayControl.YOU) return
        perform { current -> acceptLease(repository.release(current, profile, holder)) }
    }

    fun forceHandBack(expected: DisplayLease) {
        if (state.value.control != DisplayControl.OTHER || state.value.lease != expected) return
        perform { current -> acceptLease(repository.forceRelease(current, profile)) }
    }

    private fun perform(operation: suspend (DisplayConnection) -> Unit) {
        val current = connection ?: return
        val scope = boundScope ?: return
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, issue = null)
        scope.launch {
            try {
                operation(current)
            } catch (failure: DisplayException) {
                state.value = state.value.copy(issue = failure.issue)
            } finally {
                if (boundScope === scope) state.value = state.value.copy(busy = false)
            }
        }
    }

    fun reconnect() {
        val current = connection ?: return
        if (state.value.status?.running == true) {
            attach()
        } else {
            boundScope?.launch { loadStatus(current) }
        }
    }

    private fun attach() {
        val scope = boundScope ?: return
        val current = connection ?: return
        if (observeJob?.isActive == true || state.value.stream != null) return
        state.value = state.value.copy(streamEnd = null, issue = null, streaming = false)
        observeJob =
            scope.launch {
                // Bound rapid closes from a broken gateway, while allowing a viewer
                // to recover again after a period of stable use.
                var retries = 0
                while (isActive) {
                    if (state.value.status?.running != true) return@launch
                    val stream =
                        try {
                            val version = statusVersion
                            val observation = repository.observe(current, profile, viewer)
                            val known = state.value.status ?: return@launch
                            if (observation.status.profileKey !=
                                known.profileKey
                            ) {
                                throw DisplayException(DisplayIssue.PROTOCOL)
                            }
                            val endpoint =
                                repository.endpoint(current) ?: throw DisplayException(DisplayIssue.CONNECTION)
                            viewer = observation.viewer
                            if (version == statusVersion) {
                                acceptStatus(observation.status)
                            } else {
                                acceptLease(observation.status.lease)
                            }
                            state.value.lease?.let(::acceptLease)
                            if (state.value.status?.running != true) return@launch
                            openStream(endpoint, observation.ticket)
                        } catch (failure: DisplayException) {
                            state.value = state.value.copy(issue = failure.issue, streamEnd = StreamEnd.LOST)
                            return@launch
                        }
                    state.value = state.value.copy(stream = stream, streaming = false)
                    val openedAt = TimeSource.Monotonic.markNow()
                    val end = awaitStreamEnd(stream)
                    if (end == StreamEnd.CONTROL_TAKEN) {
                        // A close can beat the RPC lease event. Disable input immediately
                        // until observe or a subsequent snapshot confirms the new holder.
                        state.value = state.value.copy(control = DisplayControl.UNKNOWN)
                    }
                    if (openedAt.elapsedNow() >= 10.seconds) retries = 0
                    val retry = end.retryWithNewTicket && retries < 2
                    state.value =
                        state.value.copy(stream = null, streaming = false, streamEnd = end.takeUnless { retry })
                    if (!retry) return@launch
                    retries++
                }
            }
    }

    private suspend fun awaitStreamEnd(stream: BotScreenStream): StreamEnd {
        val handshake =
            withTimeoutOrNull(25_000) {
                combine(uiState, stream.ended) { snapshot, end -> snapshot.streaming || end != null }.first { it }
            }
        if (handshake == null && stream.ended.value == null) stream.fail()
        return stream.ended.filterNotNull().first()
    }

    fun ready(stream: BotScreenStream) {
        if (state.value.stream === stream && stream.ended.value == null) {
            state.value = state.value.copy(streaming = true)
        }
    }
}
