package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.data.model.SessionMessage
import com.m57.hermescontrol.ui.chat.fullbleed.planMainChatTimeline
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reconciliation runs on the main thread: a long cached chat must not stall opening it. */
class TranscriptScaleTest {
    private val target = "target-with-a-realistic-length-0123456789abcdef0123456789abcdef"
    private val session = "local-73d21238515fa21ecce4c5c904751a8a697018b870bfc55a82617ae12fe84c98"
    private val start = 1_796_000_000L

    private fun rows(
        firstId: Int,
        count: Int,
        firstAt: Int,
        uid: String,
    ) = (0 until count).map { i ->
        val role = listOf("user", "assistant", "tool", "assistant")[i % 4]
        SessionMessage(
            id = firstId + i,
            role = role,
            content = JsonPrimitive(if (i % 4 == 1) "" else "message ${firstAt + i} " + "text ".repeat(40)),
            timestamp = JsonPrimitive((start + firstAt + i).toDouble()),
            tool_call_id = if (role == "tool") "call-${firstAt + i}" else null,
            finish_reason = if (i % 4 == 3) "stop" else null,
            message_uid = "$uid-${firstAt + i}",
        )
    }

    @Test
    fun aRewrittenPageOverALongCachedChatReconcilesQuickly() {
        val old = rows(1, 2000, 0, "u")
        val cached =
            old.chunked(200).fold(ChatUiState(currentSessionId = session)) { state, page ->
                state.copy(
                    messages =
                        state.messages +
                            page.map { row ->
                                ChatMessage(
                                    id = canonicalMessageId(target, session, row.id!!.toLong()),
                                    role = MessageRole.valueOf(row.role!!.uppercase()),
                                    content = (row.content as JsonPrimitive).content,
                                    timestamp = row.timestampEpochMs!!,
                                    toolCallId = row.tool_call_id.orEmpty(),
                                )
                            },
                )
            }
        val live =
            (0 until 300).map { i ->
                ChatMessage(
                    id = "00000000-0000-0000-0000-" + i.toString().padStart(12, '0'),
                    role = if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                    content = "live $i " + "text ".repeat(40),
                    timestamp = (start + 1800 + i) * 1000,
                )
            }
        val ledger =
            ResponseLedger(
                canonicalRoles = old.associate { it.id!!.toLong() to it.role!! },
                canonicalVisibleRows = old.map { it.id!!.toLong() },
                responses =
                    live.chunked(2).mapIndexed { i, turn ->
                        ResponseRecord(
                            id = "r$i",
                            userIds = listOf(turn[0].id),
                            messageIds = listOf(turn[1].id),
                            finishedAt = 1L,
                        )
                    },
            )
        val state = cached.copy(messages = cached.messages + live, responseLedger = ledger)
        val rewritten = rows(5001, 200, 1800, "new")

        var result = state
        val first = measure { result = reconcileTranscript(state, target, session, rewritten, 0, true) }
        val second = measure { result = reconcileTranscript(result, target, session, rewritten, 0, true) }
        val plan = measure { planMainChatTimeline(result.messages, null, result.responseLedger, false) }
        println("scale first=$first second=$second plan=$plan rows=${result.messages.size}")
        assertTrue("first=$first second=$second plan=$plan", first < 1500 && second < 1500 && plan < 500)
    }

    @Test
    fun aReconciledTranscriptIsPublishedOnlyOverTheStateItWasComputedFrom() {
        val before = ChatUiState(currentSessionId = session, messages = listOf(message("a")))
        val result = before.copy(messages = before.messages + message("b"))
        val otherFieldChanged = before.copy(isLoading = true)
        assertTrue(otherFieldChanged.hasTranscriptOf(before))
        assertEquals(result.messages, otherFieldChanged.withTranscriptOf(result).messages)
        assertTrue(otherFieldChanged.withTranscriptOf(result).isLoading)
        // A live row that arrived meanwhile must never be overwritten.
        assertFalse(before.copy(messages = before.messages + message("live")).hasTranscriptOf(before))
        assertFalse(before.copy(isAgentTyping = true).hasTranscriptOf(before))
        assertFalse(before.copy(responseLedger = ResponseLedger(activeId = "r")).hasTranscriptOf(before))
    }

    @Test
    fun stateKeysKeepTheirStoredValues() {
        assertEquals(
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest("1:a3:日本語".toByteArray())
                .joinToString("") { "%02x".format(it) },
            nativeUiKey("a", "日本語"),
        )
    }

    private fun message(id: String) = ChatMessage(id = id, role = MessageRole.ASSISTANT, content = id, timestamp = 1L)

    private fun measure(block: () -> Unit): Long {
        val from = System.nanoTime()
        block()
        return (System.nanoTime() - from) / 1_000_000
    }
}
