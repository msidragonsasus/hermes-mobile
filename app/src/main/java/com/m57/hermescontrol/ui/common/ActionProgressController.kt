package com.m57.hermescontrol.ui.common

import com.m57.hermescontrol.data.model.ActionResponse
import com.m57.hermescontrol.data.model.ActionStatusResponse
import com.m57.hermescontrol.data.model.UpdateActiveWork
import com.m57.hermescontrol.data.model.UpdateActiveWorkResponse
import com.m57.hermescontrol.data.model.UpdateCancelRequest
import com.m57.hermescontrol.data.model.UpdateCancelResponse
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.data.remote.NetworkResult
import com.m57.hermescontrol.data.remote.safeApiCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Lifecycle of a backend action tracked through [ActionProgressController]. */
enum class ActionProgressPhase {
    /** The trigger request is in flight (dialog shown, nothing to poll yet). */
    STARTING,

    /** Update preflight found active work; waiting for the user to proceed or back out. */
    CONFIRMING,

    /** The action is running; the controller is polling its status log. */
    RUNNING,
    WAITING_FOR_IDLE,
    CANCELLING,
    CANCELLED,
    UNKNOWN,

    /** The action exited with code 0. */
    SUCCEEDED,

    /** The action exited non-zero, the trigger was rejected, or tracking was lost. */
    FAILED,
}

/**
 * UI state backing [ActionProgressDialog]. Driven exclusively by
 * [ActionProgressController]; screens read it via `controller.state`.
 */
data class ActionProgressState(
    val visible: Boolean = false,
    val phase: ActionProgressPhase = ActionProgressPhase.STARTING,
    val actionName: String? = null,
    val lines: List<String> = emptyList(),
    val exitCode: Int? = null,
    val error: String? = null,
    /**
     * Host-appended lines shown after the log tail once the action finishes
     * (e.g. a structured update receipt). Empty unless the host pushes them.
     */
    val trailingLines: List<String> = emptyList(),
    val actionId: String? = null,
    /** Work holding the update (preflight result, then the live drain list). */
    val activeWork: List<UpdateActiveWork> = emptyList(),
    /** The server says the running update can still be cancelled safely. */
    val canCancel: Boolean = false,
)

/**
 * Reusable tracker for backend actions spawned through the action API.
 *
 * The backend pattern is: the trigger POST (`/api/.../action`) returns
 * immediately with `{ok, name, ...}` and the work runs in the background;
 * `GET /api/actions/{name}/status?lines=N` exposes a live log tail
 * (`{running, exit_code, lines}`). This controller opens the dialog, polls
 * the status every [pollIntervalMs] while it runs, and settles on
 * [ActionProgressPhase.SUCCEEDED] / [ActionProgressPhase.FAILED] when the
 * action exits. [onFinished] fires once with the final status so the host
 * can refresh whatever the action mutated.
 *
 * Cancel-safe: [dismiss] and [open]/[markStarted] re-entry cancel the poll
 * job, and the host's [CoroutineScope] (e.g. `viewModelScope`) stops the
 * loop when the screen leaves composition. The backend action itself keeps
 * running — dismissing only stops tracking it.
 *
 * Host a dialog with [ActionProgressDialog] off [state].
 */
class ActionProgressController(
    private val scope: CoroutineScope,
    private val pollIntervalMs: Long = 1_500L,
    private val onFinished: ((ActionStatusResponse?) -> Unit)? = null,
    private val statusRequest: suspend (String) -> NetworkResult<ActionStatusResponse> = { name ->
        safeApiCall { ApiClient.hermesApi.getActionStatus(name) }
    },
    private val activeWorkRequest: suspend () -> NetworkResult<UpdateActiveWorkResponse> = {
        safeApiCall(retries = 0) { ApiClient.hermesApi.getUpdateActiveWork() }
    },
    private val updateRequest: suspend () -> NetworkResult<ActionResponse> = {
        safeApiCall { ApiClient.hermesApi.updateHermes() }
    },
    private val cancelRequest: suspend (String?) -> NetworkResult<UpdateCancelResponse> = { actionId ->
        safeApiCall(retries = 0) { ApiClient.hermesApi.cancelHermesUpdate(UpdateCancelRequest(actionId)) }
    },
) {
    private val _state = MutableStateFlow(ActionProgressState())
    val state: StateFlow<ActionProgressState> = _state.asStateFlow()

    private var pollJob: Job? = null

    /** Show the dialog (starting phase) before firing the trigger request. */
    fun open() {
        pollJob?.cancel()
        _state.value = ActionProgressState(visible = true)
    }

    /**
     * Shared `hermes update` entry point for every surface (System screen,
     * `/update`). Asks the server which work would hold the update first; when
     * something is running the dialog lists it and waits for [confirmUpdate].
     * Older servers without the preflight route (or any preflight failure)
     * start the update directly, as before — the server still drains safely.
     */
    fun startUpdate() {
        open()
        pollJob =
            scope.launch {
                val work = (activeWorkRequest() as? NetworkResult.Success)?.data?.active_work.orEmpty()
                if (work.isNotEmpty()) {
                    _state.update { it.copy(phase = ActionProgressPhase.CONFIRMING, activeWork = work) }
                } else {
                    triggerUpdate()
                }
            }
    }

    /** The user chose to update despite the active work listed by [startUpdate]. */
    fun confirmUpdate() {
        if (_state.value.phase != ActionProgressPhase.CONFIRMING) return
        pollJob?.cancel()
        _state.update { it.copy(phase = ActionProgressPhase.STARTING) }
        pollJob = scope.launch { triggerUpdate() }
    }

    private suspend fun triggerUpdate() {
        when (val result = updateRequest()) {
            is NetworkResult.Success -> markUpdateStarted(result.data)
            is NetworkResult.Failure -> fail("Failed to start update: ${result.error.message}")
        }
    }

    /**
     * Ask the server to cancel the running update while it is still safe
     * (waiting for idle work). Polling continues and settles on the
     * cancelled/unknown outcome the server reports; a refusal (e.g. the
     * update already began changing files) is shown as an error line.
     */
    fun cancelUpdate() {
        val current = _state.value
        if (!current.canCancel) return
        _state.update { it.copy(canCancel = false, error = null) }
        scope.launch {
            when (val result = cancelRequest(current.actionId)) {
                is NetworkResult.Success -> {
                    _state.update {
                        if (it.phase.isTerminal()) it else it.copy(phase = ActionProgressPhase.CANCELLING)
                    }
                }

                is NetworkResult.Failure -> {
                    _state.update { it.copy(error = result.error.message) }
                }
            }
        }
    }

    /**
     * Trigger accepted; start polling the named action's status log.
     *
     * @param actionName action name returned by the trigger response.
     */
    fun markUpdateStarted(response: ActionResponse) {
        val name = response.name
        if (response.ok == false || name.isNullOrBlank()) {
            fail(
                listOfNotNull(response.message ?: response.error, response.update_command)
                    .joinToString("\n")
                    .ifBlank { "The server did not accept the update." },
            )
            return
        }
        markStarted(name, response.action_id)
    }

    fun markStarted(
        actionName: String,
        actionId: String? = null,
    ) {
        pollJob?.cancel()
        _state.update {
            it.copy(
                phase = ActionProgressPhase.RUNNING,
                actionName = actionName,
                actionId = actionId,
                lines = emptyList(),
                exitCode = null,
                error = null,
            )
        }
        pollJob =
            scope.launch {
                var consecutiveFailures = 0
                while (isActive) {
                    delay(pollIntervalMs)
                    when (
                        val result =
                            if (actionId == null) {
                                statusRequest(actionName)
                            } else {
                                safeApiCall { ApiClient.hermesApi.getActionStatus(actionName, actionId = actionId) }
                            }
                    ) {
                        is NetworkResult.Success -> {
                            consecutiveFailures = 0
                            val status = result.data
                            val receiptMatches = actionId != null && status.receipt?.actionId == actionId
                            val matches =
                                actionId == null || status.action_id == actionId ||
                                    (status.action_id == null && receiptMatches)
                            val done = status.running != true
                            if (!matches) {
                                _state.update { it.copy(phase = ActionProgressPhase.UNKNOWN) }
                                break
                            }
                            _state.update {
                                it.copy(
                                    lines = status.lines ?: it.lines,
                                    exitCode = status.exit_code,
                                    activeWork = if (done) emptyList() else status.active_work.orEmpty(),
                                    canCancel = !done && status.can_cancel == true && status.cancelling != true,
                                    phase =
                                        when {
                                            status.cancelling == true -> ActionProgressPhase.CANCELLING
                                            status.cancelled == true -> ActionProgressPhase.CANCELLED
                                            status.waiting_for_idle == true -> ActionProgressPhase.WAITING_FOR_IDLE
                                            !done -> ActionProgressPhase.RUNNING
                                            actionId != null && status.exit_code == null -> ActionProgressPhase.UNKNOWN
                                            status.exit_code == 0 -> ActionProgressPhase.SUCCEEDED
                                            else -> ActionProgressPhase.FAILED
                                        },
                                )
                            }
                            if (done && status.cancelling != true) {
                                onFinished?.invoke(status)
                                break
                            }
                        }

                        is NetworkResult.Failure -> {
                            // Transient poll failures are ignored (the action may
                            // briefly restart the gateway); give up after a run of
                            // consecutive failures so the dialog can't spin forever.
                            consecutiveFailures++
                            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                                _state.update {
                                    it.copy(
                                        phase =
                                            if (actionId ==
                                                null
                                            ) {
                                                ActionProgressPhase.FAILED
                                            } else {
                                                ActionProgressPhase.UNKNOWN
                                            },
                                        error = result.error.message,
                                    )
                                }
                                break
                            }
                        }
                    }
                }
            }
    }

    /** Trigger was rejected — surface the error in the dialog. */
    fun fail(error: String) {
        pollJob?.cancel()
        _state.update { it.copy(phase = ActionProgressPhase.FAILED, error = error) }
    }

    /**
     * Append host-supplied lines after the log tail (e.g. an update receipt
     * summary). Safe to call after the action has finished; only affects
     * [ActionProgressState.trailingLines], never the poll loop.
     */
    fun pushTrailingLines(lines: List<String>) {
        if (lines.isEmpty()) return
        _state.update { it.copy(trailingLines = it.trailingLines + lines) }
    }

    /** Stop tracking and hide the dialog. Safe mid-run (action keeps going). */
    fun dismiss() {
        pollJob?.cancel()
        _state.value = ActionProgressState()
    }

    companion object {
        private const val MAX_CONSECUTIVE_FAILURES = 5
    }
}

internal fun ActionProgressPhase.isTerminal(): Boolean =
    this == ActionProgressPhase.SUCCEEDED ||
        this == ActionProgressPhase.FAILED ||
        this == ActionProgressPhase.CANCELLED ||
        this == ActionProgressPhase.UNKNOWN
