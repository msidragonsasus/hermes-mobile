package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.ui.chat.fullbleed.AgentEntry
import com.m57.hermescontrol.ui.chat.fullbleed.ChatTurn
import com.m57.hermescontrol.ui.chat.fullbleed.ReplyFooter
import com.m57.hermescontrol.ui.chat.fullbleed.currentMatchMessageId
import com.m57.hermescontrol.ui.chat.fullbleed.groupIntoTurns
import com.m57.hermescontrol.ui.chat.fullbleed.groupIntoTurnsWithStreaming
import com.m57.hermescontrol.ui.chat.fullbleed.matchedMessageIds
import com.m57.hermescontrol.ui.chat.fullbleed.messageIdToLazyIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FullBleedTurnsTest {
    private fun msg(
        id: String,
        role: MessageRole,
        content: String = "c-$id",
        toolStatus: ToolStatus? = null,
        isStreaming: Boolean = false,
    ) = ChatMessage(id = id, role = role, content = content, toolStatus = toolStatus, isStreaming = isStreaming)

    private fun entries(vararg e: AgentEntry) = ChatTurn.Agent(e.toList())

    @Test
    fun `search indices count one visible screen row per turn`() {
        val user = msg("user", MessageRole.USER)
        val first = msg("screen-first", MessageRole.TOOL).copy(toolName = "computer_use")
        val second = first.copy(id = "screen-second")
        val brainstorm = msg("brainstorm", MessageRole.TOOL, """{"brainstorm_id":"b"}""")
        val answer = msg("answer", MessageRole.ASSISTANT)
        val turns = groupIntoTurns(listOf(user, first, brainstorm, second, answer))

        assertEquals(
            mapOf("user" to 0, "screen-first" to 1, "brainstorm" to 2, "answer" to 3),
            messageIdToLazyIndex(turns),
        )
    }

    @Test
    fun `empty list produces no turns`() {
        assertEquals(emptyList<ChatTurn>(), groupIntoTurns(emptyList()))
    }

    @Test
    fun `single user message is its own turn`() {
        val m = msg("u1", MessageRole.USER)
        assertEquals(listOf<ChatTurn>(ChatTurn.User(m)), groupIntoTurns(listOf(m)))
    }

    @Test
    fun `single assistant message is an agent turn with prose`() {
        val m = msg("a1", MessageRole.ASSISTANT)
        assertEquals(listOf<ChatTurn>(entries(AgentEntry.Prose(m))), groupIntoTurns(listOf(m)))
    }

    @Test
    fun `user then assistant-tool-assistant groups into user turn plus agent turn`() {
        val u = msg("u1", MessageRole.USER)
        val a1 = msg("a1", MessageRole.ASSISTANT)
        val t = msg("t1", MessageRole.TOOL, toolStatus = ToolStatus.COMPLETED)
        val a2 = msg("a2", MessageRole.ASSISTANT)
        val result = groupIntoTurns(listOf(u, a1, t, a2))
        assertEquals(
            listOf(
                ChatTurn.User(u),
                entries(AgentEntry.Prose(a1), AgentEntry.ToolRow(t), AgentEntry.Prose(a2)),
            ),
            result,
        )
    }

    @Test
    fun `two consecutive user messages produce two user turns`() {
        val u1 = msg("u1", MessageRole.USER)
        val u2 = msg("u2", MessageRole.USER)
        assertEquals(listOf(ChatTurn.User(u1), ChatTurn.User(u2)), groupIntoTurns(listOf(u1, u2)))
    }

    @Test
    fun `leading tool and system messages before any assistant become an agent turn`() {
        val t = msg("t0", MessageRole.TOOL, toolStatus = ToolStatus.COMPLETED)
        val s = msg("s0", MessageRole.SYSTEM)
        val a = msg("a0", MessageRole.ASSISTANT)
        val result = groupIntoTurns(listOf(t, s, a))
        assertEquals(
            listOf(entries(AgentEntry.ToolRow(t), AgentEntry.SystemEvent(s), AgentEntry.Prose(a))),
            result,
        )
    }

    @Test
    fun `system event is preserved as a SystemEvent entry not prose`() {
        val s = msg("s1", MessageRole.SYSTEM, content = "Self-improvement review: patched skill")
        val result = groupIntoTurns(listOf(s))
        assertEquals(listOf(entries(AgentEntry.SystemEvent(s))), result)
    }

    @Test
    fun `display_kind marker is a SystemEvent entry not a user turn`() {
        val marker =
            msg("m1", MessageRole.USER, content = "[System: The active model has changed to gpt-5]")
                .copy(displayKind = "model_switch")
        val result = groupIntoTurns(listOf(marker))
        assertEquals(listOf<ChatTurn>(entries(AgentEntry.SystemEvent(marker))), result)
    }

    @Test
    fun `max-iterations nudge is a SystemEvent not a user bubble`() {
        // Backend persists the max-iterations notice as a plain role=user row
        // with NO display_kind (it's stripped on SessionDB persistence); the
        // mobile must still treat it as a system event so it renders with the
        // distinct system design instead of a fake user bubble.
        val content =
            "You've reached the maximum number of tool-calling iterations allowed. " +
                "Please provide a final response."
        val nudge = msg("n1", MessageRole.USER, content = content)
        val result = groupIntoTurns(listOf(nudge))
        assertEquals(
            listOf<ChatTurn>(
                entries(AgentEntry.SystemEvent(nudge.copy(displayKind = "max_iterations_reached"))),
            ),
            result,
        )
    }

    @Test
    fun `marker between assistant and user does not close the agent turn`() {
        val a = msg("a1", MessageRole.ASSISTANT)
        val marker =
            msg("m1", MessageRole.USER, content = "marker")
                .copy(displayKind = "personality_switch")
        val u = msg("u1", MessageRole.USER)
        val result = groupIntoTurns(listOf(a, marker, u))
        assertEquals(
            listOf(
                entries(AgentEntry.Prose(a), AgentEntry.SystemEvent(marker)),
                ChatTurn.User(u),
            ),
            result,
        )
    }

    @Test
    fun `marker only closes nothing and trailing marker lands in agent turn`() {
        val u = msg("u1", MessageRole.USER)
        val marker =
            msg("m1", MessageRole.USER, content = "marker")
                .copy(displayKind = "auto_continue")
        val result = groupIntoTurns(listOf(u, marker))
        assertEquals(
            listOf(ChatTurn.User(u), entries(AgentEntry.SystemEvent(marker))),
            result,
        )
    }

    @Test
    fun `user message closes the current agent turn`() {
        val a1 = msg("a1", MessageRole.ASSISTANT)
        val u = msg("u1", MessageRole.USER)
        val a2 = msg("a2", MessageRole.ASSISTANT)
        val result = groupIntoTurns(listOf(a1, u, a2))
        assertEquals(
            listOf(
                entries(AgentEntry.Prose(a1)),
                ChatTurn.User(u),
                entries(AgentEntry.Prose(a2)),
            ),
            result,
        )
    }

    // ── groupIntoTurnsWithStreaming ────────────────────────────────────────

    @Test
    fun `null streaming message falls back to plain grouping`() {
        val u = msg("u1", MessageRole.USER)
        val a = msg("a1", MessageRole.ASSISTANT)
        assertEquals(
            groupIntoTurns(listOf(u, a)),
            groupIntoTurnsWithStreaming(listOf(u, a), null),
        )
    }

    @Test
    fun `streaming prose appends to the current agent turn`() {
        val u = msg("u1", MessageRole.USER)
        val t = msg("t1", MessageRole.TOOL, toolStatus = ToolStatus.COMPLETED)
        val s = msg("s1", MessageRole.ASSISTANT, content = "partial", isStreaming = true)
        val result = groupIntoTurnsWithStreaming(listOf(u, t), s)
        assertEquals(
            listOf(ChatTurn.User(u), entries(AgentEntry.ToolRow(t), AgentEntry.Prose(s))),
            result,
        )
    }

    @Test
    fun `streaming prose after a user turn opens a new agent turn`() {
        val u = msg("u1", MessageRole.USER)
        val s = msg("s1", MessageRole.ASSISTANT, content = "partial", isStreaming = true)
        val result = groupIntoTurnsWithStreaming(listOf(u), s)
        assertEquals(
            listOf(ChatTurn.User(u), entries(AgentEntry.Prose(s))),
            result,
        )
    }

    @Test
    fun `streaming message already present in messages is not duplicated`() {
        val u = msg("u1", MessageRole.USER)
        val s = msg("s1", MessageRole.ASSISTANT, content = "done", isStreaming = false)
        // Commit race: the same id exists in both messages and streamingMessage.
        val result = groupIntoTurnsWithStreaming(listOf(u, s), s.copy(isStreaming = true))
        assertEquals(
            listOf(ChatTurn.User(u), entries(AgentEntry.Prose(s))),
            result,
        )
    }

    @Test
    fun `empty messages with streaming produce a single agent turn`() {
        val s = msg("s1", MessageRole.ASSISTANT, content = "partial", isStreaming = true)
        assertEquals(listOf(entries(AgentEntry.Prose(s))), groupIntoTurnsWithStreaming(emptyList(), s))
    }

    // ── messageIdToLazyIndex ───────────────────────────────────────────────

    @Test
    fun `lazy index maps simple user turns one to one`() {
        val u1 = msg("u1", MessageRole.USER)
        val u2 = msg("u2", MessageRole.USER)
        val map = messageIdToLazyIndex(groupIntoTurns(listOf(u1, u2)))
        assertEquals(2, map.size)
        assertEquals(0, map["u1"])
        assertEquals(1, map["u2"])
    }

    @Test
    fun `lazy index accounts for the reasoning hoist item`() {
        val a1 = ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = "prose", reasoningText = "thinking")
        val t1 = msg("t1", MessageRole.TOOL)
        val a2 = msg("a2", MessageRole.ASSISTANT)
        val map = messageIdToLazyIndex(groupIntoTurns(listOf(a1, t1, a2)))
        // Tab header at 0, answer prose at 1 and 2. Tools are hidden by default.
        assertEquals(1, map["a1"])
        assertEquals(2, map["a2"])
        // Hidden tool rows are not searchable.
        assertNull(map["t1"])
    }

    @Test
    fun `lazy index offsets by leading items`() {
        val u1 = msg("u1", MessageRole.USER)
        val u2 = msg("u2", MessageRole.USER)
        // loading-older spinner occupies lazy item 0.
        val map = messageIdToLazyIndex(groupIntoTurns(listOf(u1, u2)), leadingItems = 1)
        assertEquals(1, map["u1"])
        assertEquals(2, map["u2"])
    }

    // ── Footer row offsets ────────────────────────────────────────────────

    @Test
    fun `folded activity with history footer and pagination offsets next reply`() {
        val a1 = msg("a1", MessageRole.ASSISTANT).copy(reasoningText = "reasoning")
        val t = msg("t", MessageRole.TOOL)
        val a2 = msg("a2", MessageRole.ASSISTANT)
        val u = msg("u", MessageRole.USER)
        val b = msg("b", MessageRole.ASSISTANT)
        val turns = groupIntoTurns(listOf(a1, t, a2, u, b))
        val map = messageIdToLazyIndex(turns, leadingItems = 1, replyFooters = listOf(ReplyFooter("a", 1L), null, null))
        // spinner 0, activity 1, a1 2, a2 3, historical footer 4, user 5, answer 6.
        assertEquals(mapOf("a1" to 2, "a2" to 3, "u" to 5, "b" to 6), map)
    }

    @Test
    fun `expanded activity counts all reasoning and tool rows before historical footer`() {
        val a1 = msg("a1", MessageRole.ASSISTANT).copy(reasoningText = "first reasoning")
        val a2 = msg("a2", MessageRole.ASSISTANT).copy(reasoningText = "second reasoning")
        val tool = msg("tool", MessageRole.TOOL)
        val system = msg("system", MessageRole.SYSTEM)
        val u = msg("u", MessageRole.USER)
        val b = msg("b", MessageRole.ASSISTANT)
        val turns = groupIntoTurns(listOf(a1, tool, system, a2, u, b))
        val map =
            messageIdToLazyIndex(
                turns,
                leadingItems = 1,
                expandedTurns = setOf("a1"),
                replyFooters = listOf(ReplyFooter("a", 1L), null, ReplyFooter("b", 2L)),
            )
        // spinner 0; activity 1; reasoning 2,3; a1 4; tool 5; system 6; a2 7;
        // footer 8; user 9; b 10; final footer 11 (not a searchable message).
        assertEquals(mapOf("a1" to 4, "system" to 6, "a2" to 7, "u" to 9, "b" to 10), map)
        assertNull(map["tool"])
    }

    @Test
    fun `multiple preceding footer rows accumulate without shifting their own answer`() {
        val turns =
            groupIntoTurns(
                listOf(
                    msg("a", MessageRole.ASSISTANT),
                    msg("u1", MessageRole.USER),
                    msg("b", MessageRole.ASSISTANT),
                    msg("u2", MessageRole.USER),
                    msg("c", MessageRole.ASSISTANT),
                ),
            )
        val footers = listOf(ReplyFooter("a", 1L), null, ReplyFooter("b", 2L), null, null)
        assertEquals(
            mapOf("a" to 0, "u1" to 2, "b" to 3, "u2" to 5, "c" to 6),
            messageIdToLazyIndex(turns, replyFooters = footers),
        )
    }

    @Test
    fun `omitted or short footer plan keeps old callers and absent rows unchanged`() {
        val turns = groupIntoTurns(listOf(msg("a", MessageRole.ASSISTANT), msg("u", MessageRole.USER)))
        assertEquals(mapOf("a" to 0, "u" to 1), messageIdToLazyIndex(turns))
        assertEquals(mapOf("a" to 0, "u" to 1), messageIdToLazyIndex(turns, replyFooters = listOf(null)))
        assertEquals(
            mapOf("a" to 0, "u" to 2),
            messageIdToLazyIndex(turns, replyFooters = listOf(ReplyFooter("a", 1L))),
        )
    }

    @Test
    fun `user turn never consumes a footer even if malformed aligned plan includes one`() {
        val turns = groupIntoTurns(listOf(msg("u", MessageRole.USER), msg("a", MessageRole.ASSISTANT)))
        assertEquals(
            mapOf("u" to 1, "a" to 2),
            messageIdToLazyIndex(turns, leadingItems = 1, replyFooters = listOf(ReplyFooter("ignored", 1L))),
        )
    }

    @Test
    fun `folded approval tool still occupies a row before footer`() {
        val a = msg("a", MessageRole.ASSISTANT)
        val tool = msg("approval", MessageRole.TOOL).copy(approvalInfo = ApprovalInfo(null, null, null))
        val u = msg("u", MessageRole.USER)
        val turns = groupIntoTurns(listOf(a, tool, u))
        // activity 0; prose 1; visible approval 2; footer 3; user 4.
        assertEquals(
            mapOf("a" to 1, "u" to 4),
            messageIdToLazyIndex(turns, replyFooters = listOf(ReplyFooter("a", 1L))),
        )
    }

    // ── currentMatchMessageId / matchedMessageIds ─────────────────────────

    @Test
    fun `currentMatchMessageId resolves once for the current index`() {
        val u1 = msg("u1", MessageRole.USER)
        val a1 = msg("a1", MessageRole.ASSISTANT)
        val msgs = listOf(u1, a1)
        assertEquals("a1", currentMatchMessageId(msgs, listOf(0, 1), 1))
        assertEquals("u1", currentMatchMessageId(msgs, listOf(0, 1), 0))
        assertNull(currentMatchMessageId(msgs, listOf(0, 1), -1))
        assertNull(currentMatchMessageId(msgs, emptyList(), 0))
        assertNull(currentMatchMessageId(msgs, listOf(9), 0))
    }

    @Test
    fun `matchedMessageIds returns unique ids for match indices`() {
        val u1 = msg("u1", MessageRole.USER)
        val a1 = msg("a1", MessageRole.ASSISTANT)
        val a2 = msg("a2", MessageRole.ASSISTANT)
        val msgs = listOf(u1, a1, a2)
        assertEquals(setOf("u1", "a2"), matchedMessageIds(msgs, listOf(0, 2, 0)))
        assertEquals(emptySet<String>(), matchedMessageIds(msgs, listOf(9)))
    }
}
