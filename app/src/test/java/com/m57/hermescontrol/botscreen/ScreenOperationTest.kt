package com.m57.hermescontrol.botscreen

import com.m57.hermescontrol.R
import com.m57.hermescontrol.ui.attention.approvalHeadline
import com.m57.hermescontrol.ui.chat.ChatMessage
import com.m57.hermescontrol.ui.chat.MessageRole
import com.m57.hermescontrol.ui.chat.NativeUiProtocol
import com.m57.hermescontrol.ui.chat.RepliesSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOperationTest {
    private fun action(
        tool: String,
        args: String,
    ) = screenAction(ChatMessage(role = MessageRole.TOOL, toolName = tool, content = """{"args":$args}"""))

    @Test
    fun namesTheActionWithoutLeakingTypedTextOrUrls() {
        assertEquals(
            ScreenAction(R.string.bot_screen_action_open_site, "example.com"),
            action("browser_navigate", """{"url":"https://www.example.com/a?token=secret"}"""),
        )
        assertEquals(
            ScreenAction(R.string.bot_screen_action_type),
            action("computer_use", """{"action":"type","text":"secret"}"""),
        )
        assertEquals(
            R.string.bot_screen_action_generic,
            screenAction(ChatMessage(role = MessageRole.TOOL, toolName = "computer_use", content = "broken")).label,
        )
    }

    @Test
    fun theBotsOwnDescriptionIsOneBoundedLine() {
        val described = action("browser_scroll", """{"direction":"down","intent":"記事を\n下へ読んでいます"}""")
        assertEquals("記事を 下へ読んでいます", described.intent)
        assertEquals(R.string.bot_screen_action_scroll, described.label)
    }

    @Test
    fun approvalHeadlineNamesTheKindOfOperation() {
        assertEquals(R.string.approval_ask_delete, approvalHeadline("rm -rf build", "recursive delete"))
        assertEquals(R.string.approval_ask_screen, approvalHeadline("computer_use: click", null))
        assertEquals(R.string.approval_ask_command, approvalHeadline("python job.py", null))
    }

    @Test
    fun repliesNeedDistinctShortAnswers() {
        fun parse(options: String) =
            NativeUiProtocol.parse("""{"v":1,"id":"a","type":"replies","title":"どちら？","options":$options}""", true)
        assertEquals(listOf("はい", "いいえ"), (parse("""["はい","いいえ"]""").components.single() as RepliesSpec).options)
        assertTrue(parse("""["はい","はい"]""").rejected)
        assertTrue(parse("""["はい"]""").rejected)
    }
}
