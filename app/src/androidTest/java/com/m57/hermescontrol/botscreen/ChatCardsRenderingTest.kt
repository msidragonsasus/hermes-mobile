package com.m57.hermescontrol.botscreen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.m57.hermescontrol.data.ws.DisplayLease
import com.m57.hermescontrol.data.ws.DisplayStatus
import com.m57.hermescontrol.domain.hermes.AttentionStatus
import com.m57.hermescontrol.domain.hermes.ConnectionScope
import com.m57.hermescontrol.domain.hermes.RequestRef
import com.m57.hermescontrol.domain.hermes.SessionRef
import com.m57.hermescontrol.theme.HermesControlTheme
import com.m57.hermescontrol.theme.ThemePreference
import com.m57.hermescontrol.ui.attention.ApprovalRequestCard
import com.m57.hermescontrol.ui.chat.ApprovalInfo
import com.m57.hermescontrol.ui.chat.ChatMessage
import com.m57.hermescontrol.ui.chat.ClarifyUi
import com.m57.hermescontrol.ui.chat.MessageRole
import com.m57.hermescontrol.ui.chat.components.ClarifyBubble
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** Renders the chat cards and keeps a screenshot in the app cache for visual review. */
class ChatCardsRenderingTest {
    @get:Rule val compose = createComposeRule()
    private val ref =
        RequestRef(ConnectionScope("synthetic", "c", "p", "proc", 1), SessionRef("runtime"), "request")

    private fun jpeg(): String {
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.WHITE)
        val out = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun save(name: String) {
        val image = compose.onNodeWithTag("cards").captureToImage().asAndroidBitmap()
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.externalCacheDir
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun browserOperationShowsTheStepAndOpensTheScreen() {
        val status =
            DisplayStatus("default", "k", true, true, true, null, false, false, DisplayLease(false, null, 1))
        var opened = 0
        compose.setContent {
            HermesControlTheme(themePreference = ThemePreference.DARK) {
                Column(Modifier.testTag("cards").background(MaterialTheme.colorScheme.background).padding(8.dp)) {
                    BotScreenOperationContent(
                        BotScreenUiState(status = status, jpegDataUrl = jpeg()),
                        ChatMessage(
                            role = MessageRole.TOOL,
                            toolName = "browser_navigate",
                            content = """{"args":{"url":"https://ja.wikipedia.org/wiki/x"}}""",
                        ),
                    ) { opened++ }
                }
            }
        }
        compose.onNodeWithTag("bot_screen_operation_card").assertIsDisplayed()
        compose.waitForIdle()
        Thread.sleep(800)
        save("card-screen")
        compose.onNodeWithText("ja.wikipedia.org", substring = true).assertIsDisplayed()
        compose
            .onNodeWithText(
                InstrumentationRegistry.getInstrumentation().targetContext.getString(
                    com.m57.hermescontrol.R.string.bot_screen_open_browser,
                ),
            ).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun approvalAndQuestionCardsRender() {
        val approval =
            ApprovalInfo(
                "rm -rf build/output",
                "recursive delete",
                listOf("recursive delete"),
                choices = listOf("once", "session", "always", "deny"),
                ref = ref,
                responseEnabled = true,
            )
        val answers = mutableListOf<String>()
        val question =
            ClarifyUi(
                text = "どちらを出しますか。",
                options = listOf("ビジネスコンサルタントで出す", "アクチュアリーで出す", "どちらも見送る"),
                questionId = "q",
                ref = ref,
                responseEnabled = true,
                questionStates = mapOf("q" to AttentionStatus.PENDING),
            )
        compose.setContent {
            HermesControlTheme(themePreference = ThemePreference.DARK) {
                Column(
                    Modifier.testTag("cards").background(MaterialTheme.colorScheme.background).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ApprovalRequestCard(approval, { answers += it })
                    ClarifyBubble(question, {}, {}, {})
                }
            }
        }
        compose.onNodeWithTag("approval_card_once").assertIsDisplayed()
        compose.onNodeWithText("アクチュアリーで出す").assertIsDisplayed()
        save("card-approval")
        compose.onNodeWithTag("approval_always").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), answers) }
        compose.onNodeWithTag("approval_always_confirm").performClick()
        compose.runOnIdle { assertEquals(listOf("always"), answers) }
    }
}
