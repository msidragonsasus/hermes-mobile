package com.m57.hermescontrol.botscreen

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.ws.DisplayControl
import com.m57.hermescontrol.data.ws.DisplayLease
import com.m57.hermescontrol.data.ws.DisplayStatus
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BotScreenTouchpadUiTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakeController : BotScreenController {
        var openKeyboardCount = 0
        var hideKeyboardCount = 0
        val clicks = mutableListOf<TouchpadButton>()
        val buttonEvents = mutableListOf<Pair<TouchpadButton, Boolean>>()
        val specialKeys = mutableListOf<Pair<RemoteSpecialKey, Boolean>>()
        val ctrlStates = mutableListOf<Boolean>()

        override fun openKeyboard() {
            openKeyboardCount++
        }

        override fun hideKeyboard() {
            hideKeyboardCount++
        }

        override fun movePointerBy(
            dx: Float,
            dy: Float,
        ) = Unit

        override fun clickPointer(button: TouchpadButton) {
            clicks += button
        }

        override fun setPointerButton(
            button: TouchpadButton,
            down: Boolean,
        ) {
            buttonEvents += button to down
        }

        override fun scrollPointer(
            dxSteps: Int,
            dySteps: Int,
        ) = Unit

        override fun sendSpecialKey(
            key: RemoteSpecialKey,
            ctrl: Boolean,
        ) {
            specialKeys += key to ctrl
        }

        override fun setCtrlModifier(active: Boolean) {
            ctrlStates += active
        }
    }

    private class FakeStream : BotScreenStream {
        override val frames = Channel<ByteString>()
        override val ended = MutableStateFlow<StreamEnd?>(null)

        override fun send(bytes: ByteString): Boolean = true

        override fun disconnect() = Unit

        override fun fail() = Unit
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun status(human: Boolean) =
        DisplayStatus(
            profile = "default",
            profileKey = "/hermes/default",
            supported = true,
            installed = true,
            running = true,
            installCommand = null,
            startBlocked = false,
            needsSandboxSetup = false,
            lease = DisplayLease(human = human, viewerHash = if (human) "viewer" else null, epoch = 1L),
        )

    @Test
    fun observingModeShowsLockedTouchpadWithoutSendingClicksOrShowingKeyboardToggle() {
        val controller = FakeController()
        val uiState =
            BotScreenUiState(
                status = status(human = false),
                lease = status(human = false).lease,
                control = DisplayControl.BOT,
                stream = FakeStream(),
                streaming = true,
            )
        compose.setContent {
            MaterialTheme {
                BotLiveContent(
                    title = "Hermes",
                    snapshot = uiState,
                    onBack = {},
                    onStart = {},
                    onReconnect = {},
                    onTakeOver = {},
                    onHandBack = {},
                    onForceHandBack = {},
                    onConnected = {},
                    imeVisibleOverride = false,
                    initialController = controller,
                    displaySlot = { _, _, _, _, _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("bot_screen_touchpad").assertIsDisplayed()
        compose.onNodeWithText(context().getString(R.string.bot_screen_touchpad_locked)).assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_keyboard_toggle").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_touchpad_left").performClick()
        compose.runOnIdle {
            assertTrue(controller.clicks.isEmpty())
            assertTrue(controller.buttonEvents.isEmpty())
        }
    }

    @Test
    fun activeControlSwitchesBetweenTouchpadAndKeyboardBarWithIme() {
        val controller = FakeController()
        val imeVisible = mutableStateOf(false)
        val humanLease = DisplayLease(human = true, viewerHash = "viewer", epoch = 2L)
        val uiState =
            BotScreenUiState(
                status = status(human = true).copy(lease = humanLease),
                lease = humanLease,
                control = DisplayControl.YOU,
                stream = FakeStream(),
                streaming = true,
            )

        compose.setContent {
            MaterialTheme {
                BotLiveContent(
                    title = "Hermes",
                    snapshot = uiState,
                    onBack = {},
                    onStart = {},
                    onReconnect = {},
                    onTakeOver = {},
                    onHandBack = {},
                    onForceHandBack = {},
                    onConnected = {},
                    imeVisibleOverride = imeVisible.value,
                    initialController = controller,
                    displaySlot = { _, _, _, _, _, _ -> },
                )
            }
        }

        compose.onNodeWithTag("bot_screen_touchpad").assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_keyboard_bar").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_touchpad_left").performClick()
        compose.onNodeWithTag("bot_screen_touchpad_right").performClick()
        compose.onNodeWithTag("bot_screen_touchpad_left").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("bot_screen_touchpad_right").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("bot_screen_keyboard_toggle").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(
                    TouchpadButton.LEFT to true,
                    TouchpadButton.LEFT to false,
                    TouchpadButton.RIGHT to true,
                    TouchpadButton.RIGHT to false,
                ),
                controller.buttonEvents,
            )
            assertEquals(listOf(TouchpadButton.LEFT, TouchpadButton.RIGHT), controller.clicks)
            assertEquals(1, controller.openKeyboardCount)
            imeVisible.value = true
        }

        compose.onNodeWithTag("bot_screen_touchpad").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_keyboard_bar").assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_key_ctrl").assertIsNotSelected()
        compose.onNodeWithTag("bot_screen_key_ctrl").performClick()
        compose.onNodeWithTag("bot_screen_key_ctrl").assertIsSelected()
        compose.onNodeWithTag("bot_screen_key_esc").performClick()
        compose.onNodeWithTag("bot_screen_key_ctrl").assertIsNotSelected()
        compose.onNodeWithTag("bot_screen_key_tab").performClick()
        compose.onNodeWithTag("bot_screen_keyboard_to_touchpad").performClick()

        compose.runOnIdle {
            assertEquals(listOf(true, false), controller.ctrlStates)
            assertEquals(
                listOf(RemoteSpecialKey.ESCAPE to true, RemoteSpecialKey.TAB to false),
                controller.specialKeys,
            )
            assertEquals(1, controller.hideKeyboardCount)
        }
    }
}
