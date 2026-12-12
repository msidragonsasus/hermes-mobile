package com.m57.hermescontrol.ui.common

import com.m57.hermescontrol.data.model.ActionResponse
import com.m57.hermescontrol.data.model.ActionStatusResponse
import com.m57.hermescontrol.data.model.UpdateActiveWork
import com.m57.hermescontrol.data.model.UpdateActiveWorkResponse
import com.m57.hermescontrol.data.model.UpdateCancelResponse
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.data.remote.HermesApiService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/**
 * NOTE: no mockkStatic(Dispatchers) here — a static Dispatchers mock bleeds
 * into later test classes in the same JVM. Real Dispatchers are fine: the
 * network layer is mocked, so the poll loop is driven by the test dispatcher
 * only (the controller calls the suspend API directly, no IO hops).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionProgressControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private lateinit var mockApi: HermesApiService
    private var finishedExitCode: Int? = null

    @Before
    fun setup() {
        mockkObject(ApiClient)
        mockApi = mockk(relaxed = true)
        every { ApiClient.hermesApi } returns mockApi
        finishedExitCode = null
    }

    @After
    fun teardown() {
        unmockkAll()
    }

    private fun controller(onFinished: ((com.m57.hermescontrol.data.model.ActionStatusResponse?) -> Unit)? = null) =
        ActionProgressController(
            scope = scope,
            onFinished = onFinished ?: { finishedExitCode = it?.exit_code },
        )

    private fun tick() {
        scope.advanceTimeBy(1_500)
        scope.runCurrent()
    }

    @Test
    fun `open shows the dialog in starting phase`() {
        val controller = controller()

        controller.open()

        val state = controller.state.value
        assertTrue(state.visible)
        assertEquals(ActionProgressPhase.STARTING, state.phase)
        assertNull(state.actionName)
        assertTrue(state.lines.isEmpty())
    }

    @Test
    fun `update refusal preserves the server explanation`() {
        val controller = controller()
        controller.open()
        controller.markUpdateStarted(
            ActionResponse(ok = false, name = "hermes-update", message = "Externally managed"),
        )
        tick()
        assertEquals(ActionProgressPhase.FAILED, controller.state.value.phase)
        assertEquals("Externally managed", controller.state.value.error)
        assertNull(controller.state.value.actionName)
    }

    @Test
    fun `update tracks idle drain by id and rejects another action result`() {
        val controller = controller()
        coEvery { mockApi.getActionStatus("hermes-update", actionId = "waiting-id") } returnsMany
            listOf(
                Response.success(
                    ActionStatusResponse(action_id = "waiting-id", running = true, waiting_for_idle = true),
                ),
                Response.success(ActionStatusResponse(action_id = "different", running = false, exit_code = 0)),
            )
        controller.open()
        controller.markUpdateStarted(ActionResponse(ok = true, name = "hermes-update", action_id = "waiting-id"))
        tick()
        assertEquals(ActionProgressPhase.WAITING_FOR_IDLE, controller.state.value.phase)
        tick()
        assertEquals(ActionProgressPhase.UNKNOWN, controller.state.value.phase)
        assertNull(finishedExitCode)
    }

    @Test
    fun `markStarted polls the status log until exit and reports success`() {
        val controller = controller()
        coEvery { mockApi.getActionStatus("hermes-update") } returnsMany
            listOf(
                Response.success(
                    ActionStatusResponse(name = "hermes-update", running = true, lines = listOf("l1")),
                ),
                Response.success(
                    ActionStatusResponse(
                        name = "hermes-update",
                        running = true,
                        lines = listOf("l1", "l2"),
                    ),
                ),
                Response.success(
                    ActionStatusResponse(
                        name = "hermes-update",
                        running = false,
                        exit_code = 0,
                        lines = listOf("l1", "l2", "l3"),
                    ),
                ),
            )

        controller.open()
        controller.markStarted("hermes-update")

        assertEquals(ActionProgressPhase.RUNNING, controller.state.value.phase)
        assertEquals("hermes-update", controller.state.value.actionName)

        tick()
        assertEquals(ActionProgressPhase.RUNNING, controller.state.value.phase)
        assertEquals(listOf("l1"), controller.state.value.lines)

        tick()
        assertEquals(listOf("l1", "l2"), controller.state.value.lines)

        tick()
        val state = controller.state.value
        assertEquals(ActionProgressPhase.SUCCEEDED, state.phase)
        assertEquals(0, state.exitCode)
        assertTrue(state.visible)
        assertEquals(0, finishedExitCode)
    }

    @Test
    fun `non-zero exit reports failure with the exit code`() {
        val controller = controller()
        coEvery { mockApi.getActionStatus("hermes-update") } returns
            Response.success(
                ActionStatusResponse(name = "hermes-update", running = false, exit_code = 7),
            )

        controller.open()
        controller.markStarted("hermes-update")
        tick()

        val state = controller.state.value
        assertEquals(ActionProgressPhase.FAILED, state.phase)
        assertEquals(7, state.exitCode)
        assertEquals(7, finishedExitCode)
    }

    @Test
    fun `fail surfaces the trigger error in the dialog`() {
        val controller = controller()

        controller.open()
        controller.fail("Failed to start update: boom")

        val state = controller.state.value
        assertTrue(state.visible)
        assertEquals(ActionProgressPhase.FAILED, state.phase)
        assertEquals("Failed to start update: boom", state.error)
    }

    @Test
    fun `repeated poll failures settle on failed with the error message`() {
        val controller = controller()
        // 404 is not retried by safeApiCall, so each tick is exactly one poll
        // iteration; 5 consecutive failures end the loop.
        coEvery { mockApi.getActionStatus("hermes-update") } returns
            Response.error(404, "not found".toResponseBody())

        controller.open()
        controller.markStarted("hermes-update")
        repeat(5) { tick() }

        val state = controller.state.value
        assertEquals(ActionProgressPhase.FAILED, state.phase)
        assertTrue(state.error != null)
        assertNull(finishedExitCode)
    }

    @Test
    fun `dismiss stops polling and hides the dialog`() {
        val controller = controller()
        var calls = 0
        coEvery { mockApi.getActionStatus("hermes-update") } answers {
            calls++
            Response.success(ActionStatusResponse(name = "hermes-update", running = true))
        }

        controller.open()
        controller.markStarted("hermes-update")
        tick()
        val callsAfterFirstPoll = calls

        controller.dismiss()
        assertFalse(controller.state.value.visible)

        repeat(3) { tick() }
        assertEquals(callsAfterFirstPoll, calls)
    }

    @Test
    fun `pushTrailingLines appends after the log without touching the phase`() {
        val controller = controller()
        coEvery { mockApi.getActionStatus("hermes-update") } returns
            Response.success(
                ActionStatusResponse(name = "hermes-update", running = false, exit_code = 0),
            )

        controller.open()
        controller.markStarted("hermes-update")
        tick()

        assertEquals(ActionProgressPhase.SUCCEEDED, controller.state.value.phase)
        assertTrue(
            controller.state.value.trailingLines
                .isEmpty(),
        )

        controller.pushTrailingLines(listOf("Outcome: success", "Version: 0.20.4 → 0.20.5"))

        val state = controller.state.value
        assertEquals(ActionProgressPhase.SUCCEEDED, state.phase)
        assertEquals(listOf("Outcome: success", "Version: 0.20.4 → 0.20.5"), state.trailingLines)
    }

    @Test
    fun `pushTrailingLines ignores empty input`() {
        val controller = controller()
        controller.open()
        controller.pushTrailingLines(emptyList())
        assertTrue(
            controller.state.value.trailingLines
                .isEmpty(),
        )
    }

    @Test
    fun `update preflight lists active work and waits for confirmation`() {
        val work = UpdateActiveWork(kind = "chat", session_id = "s1", profile = "default", title = "Draft")
        coEvery { mockApi.getUpdateActiveWork() } returns Response.success(UpdateActiveWorkResponse(listOf(work), 1))
        coEvery { mockApi.updateHermes() } returns
            Response.success(ActionResponse(ok = true, name = "hermes-update", action_id = "a1"))
        val controller = controller()

        controller.startUpdate()
        scope.runCurrent()
        assertEquals(ActionProgressPhase.CONFIRMING, controller.state.value.phase)
        assertEquals(listOf(work), controller.state.value.activeWork)
        io.mockk.coVerify(exactly = 0) { mockApi.updateHermes() }

        controller.confirmUpdate()
        scope.runCurrent()
        assertEquals(ActionProgressPhase.RUNNING, controller.state.value.phase)
        assertEquals("a1", controller.state.value.actionId)
    }

    @Test
    fun `update starts directly when preflight is empty or unsupported`() {
        coEvery { mockApi.getUpdateActiveWork() } returns Response.error(404, "missing".toResponseBody())
        coEvery { mockApi.updateHermes() } returns
            Response.success(ActionResponse(ok = true, name = "hermes-update", action_id = "a2"))
        val controller = controller()

        controller.startUpdate()
        scope.runCurrent()
        assertEquals(ActionProgressPhase.RUNNING, controller.state.value.phase)
        assertEquals("a2", controller.state.value.actionId)
        controller.confirmUpdate() // no-op outside CONFIRMING
        io.mockk.coVerify(exactly = 1) { mockApi.updateHermes() }
    }

    @Test
    fun `cancel is offered only while the server allows it and sends the action id`() {
        coEvery { mockApi.getActionStatus("hermes-update", actionId = "a3") } returnsMany
            listOf(
                Response.success(
                    ActionStatusResponse(
                        action_id = "a3",
                        running = true,
                        waiting_for_idle = true,
                        can_cancel = true,
                        active_work = listOf(UpdateActiveWork(kind = "cron")),
                    ),
                ),
                Response.success(ActionStatusResponse(action_id = "a3", running = false, cancelled = true)),
            )
        coEvery { mockApi.cancelHermesUpdate(any()) } returns
            Response.success(UpdateCancelResponse(ok = true, cancelled = true, pending_exit = true))
        val controller = controller()
        controller.open()
        assertFalse(controller.state.value.canCancel)
        controller.cancelUpdate() // ignored: nothing cancellable yet
        io.mockk.coVerify(exactly = 0) { mockApi.cancelHermesUpdate(any()) }

        controller.markUpdateStarted(ActionResponse(ok = true, name = "hermes-update", action_id = "a3"))
        tick()
        assertTrue(controller.state.value.canCancel)
        assertEquals(1, controller.state.value.activeWork.size)

        controller.cancelUpdate()
        scope.runCurrent()
        io.mockk.coVerify {
            mockApi.cancelHermesUpdate(
                com.m57.hermescontrol.data.model
                    .UpdateCancelRequest("a3"),
            )
        }
        assertEquals(ActionProgressPhase.CANCELLING, controller.state.value.phase)
        assertFalse(controller.state.value.canCancel)

        tick()
        assertEquals(ActionProgressPhase.CANCELLED, controller.state.value.phase)
        assertTrue(
            controller.state.value.activeWork
                .isEmpty(),
        )
    }

    @Test
    fun `refused cancel keeps tracking and shows the reason`() {
        coEvery { mockApi.getActionStatus("hermes-update", actionId = "a4") } returns
            Response.success(
                ActionStatusResponse(action_id = "a4", running = true, waiting_for_idle = true, can_cancel = true),
            )
        coEvery { mockApi.cancelHermesUpdate(any()) } returns
            Response.error(409, "{\"detail\":\"already committed\"}".toResponseBody())
        val controller = controller()
        controller.open()
        controller.markUpdateStarted(ActionResponse(ok = true, name = "hermes-update", action_id = "a4"))
        tick()
        controller.cancelUpdate()
        scope.runCurrent()
        assertEquals(ActionProgressPhase.WAITING_FOR_IDLE, controller.state.value.phase)
        assertTrue(controller.state.value.error != null)
    }

    @Test
    fun `onFinished is not called when dismissed mid-run`() {
        val controller = controller()
        coEvery { mockApi.getActionStatus("hermes-update") } returns
            Response.success(ActionStatusResponse(name = "hermes-update", running = true))

        controller.open()
        controller.markStarted("hermes-update")
        tick()
        controller.dismiss()
        repeat(3) { tick() }

        assertNull(finishedExitCode)
    }
}
