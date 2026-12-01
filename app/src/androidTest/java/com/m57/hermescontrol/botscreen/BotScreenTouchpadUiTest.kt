package com.m57.hermescontrol.botscreen

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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
        val clicks = mutableListOf<TouchpadButton>()
        val buttonEvents = mutableListOf<Pair<TouchpadButton, Boolean>>()
        val sentTexts = mutableListOf<String>()
        val ctrlChars = mutableListOf<Char>()
        val specialKeys = mutableListOf<Pair<RemoteSpecialKey, Boolean>>()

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

        override fun sendText(text: String) {
            sentTexts += text
        }

        override fun sendCtrlCharacter(char: Char) {
            ctrlChars += char
        }

        override fun sendSpecialKey(
            key: RemoteSpecialKey,
            ctrl: Boolean,
        ) {
            specialKeys += key to ctrl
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
                    displaySlot = { _, _, _, _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("bot_screen_touchpad").assertIsDisplayed()
        compose.onNodeWithText(context().getString(R.string.bot_screen_touchpad_locked)).assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_keyboard_toggle").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_touchpad_surface").performClick()
        compose.onNodeWithTag("bot_screen_display_touchpad").performClick()
        compose.runOnIdle {
            assertTrue(controller.clicks.isEmpty())
            assertTrue(controller.buttonEvents.isEmpty())
        }
    }

    @Test
    fun activeControlSwitchesBetweenTouchpadAndKeyboardDock() {
        val controller = FakeController()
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
                    imeVisibleOverride = false,
                    initialController = controller,
                    displaySlot = { _, _, _, _, _ -> },
                )
            }
        }

        compose.onNodeWithTag("bot_screen_touchpad").assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_keyboard_bar").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_touchpad_left").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_touchpad_right").assertDoesNotExist()
        // The pad and the live picture take the same gestures: tap, and two-finger tap for the right button.
        for (tag in listOf("bot_screen_touchpad_surface", "bot_screen_display_touchpad")) {
            compose.onNodeWithTag(tag).performTouchInput { click() }
            compose.onNodeWithTag(tag).performTouchInput {
                down(0, center)
                down(1, center + Offset(60f, 0f))
                advanceEventTime(60)
                up(1)
                up(0)
            }
        }
        compose.runOnIdle {
            assertEquals(
                listOf(TouchpadButton.LEFT, TouchpadButton.RIGHT, TouchpadButton.LEFT, TouchpadButton.RIGHT),
                controller.clicks,
            )
            assertTrue(controller.buttonEvents.isEmpty())
        }

        compose.onNodeWithTag("bot_screen_keyboard_toggle").performClick()
        compose.onNodeWithTag("bot_screen_touchpad").assertDoesNotExist()
        compose.onNodeWithTag("bot_screen_keyboard_bar").assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_text_input").assertIsDisplayed()

        compose.onNodeWithTag("bot_screen_text_input").performTextInput("こんにちは")
        compose.onNodeWithTag("bot_screen_text_send").performClick()

        compose.onNodeWithTag("bot_screen_key_ctrl").assertIsNotSelected()
        compose.onNodeWithTag("bot_screen_key_ctrl").performClick()
        compose.onNodeWithTag("bot_screen_key_ctrl").assertIsSelected()
        compose.onNodeWithTag("bot_screen_text_input").performTextInput("c")
        compose.onNodeWithTag("bot_screen_key_ctrl").assertIsNotSelected()

        compose.onNodeWithTag("bot_screen_key_backspace").performClick()
        compose.onNodeWithTag("bot_screen_key_enter").performClick()
        compose.onNodeWithTag("bot_screen_key_esc").performClick()

        compose.runOnIdle {
            assertEquals(listOf("こんにちは"), controller.sentTexts)
            assertEquals(listOf('c'), controller.ctrlChars)
            assertEquals(
                listOf(
                    RemoteSpecialKey.BACKSPACE to false,
                    RemoteSpecialKey.ENTER to false,
                    RemoteSpecialKey.ESCAPE to false,
                ),
                controller.specialKeys,
            )
        }

        compose.onNodeWithTag("bot_screen_keyboard_to_touchpad").performClick()
        compose.onNodeWithTag("bot_screen_touchpad").assertIsDisplayed()
        compose.onNodeWithTag("bot_screen_keyboard_bar").assertDoesNotExist()
    }
}
