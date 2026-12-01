package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.data.model.SessionMessage
import com.m57.hermescontrol.ui.chat.fullbleed.hideEchoes
import com.m57.hermescontrol.ui.chat.fullbleed.planMainChatTimeline
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Built from a real busy conversation: background turns, a queued send, mid-turn compression. */
class SettledTranscriptTest {
    private val target = "target"
    private val session = "session"
    private val demo = "デモは成功。ライブ画面に表示された。"
    private val window = "最初のウィンドウは正常終了した。"
    private val keyring = "キーリングは金庫みたいなもの。\n\nCancelで閉じてOK。"

    private fun row(
        id: Int,
        at: Int,
        role: String,
        text: String,
        finish: String? = if (role == "assistant") "stop" else null,
        uid: String = "uid-$id",
    ) = SessionMessage(
        id = id,
        role = role,
        content = JsonPrimitive(text),
        timestamp = JsonPrimitive(1_796_000_000.0 + at),
        finish_reason = finish,
        message_uid = uid,
    )

    private fun local(
        at: Int,
        role: MessageRole,
        text: String,
        id: String,
    ) = ChatMessage(id = uuid(id), role = role, content = text, timestamp = (1_796_000_000L + at) * 1000)

    private fun uuid(tail: String) = "00000000-0000-0000-0000-" + tail.padStart(12, '0')

    private val page =
        listOf(
            row(97, 100, "user", "見せてよ"),
            row(98, 110, "assistant", demo),
            row(99, 120, "assistant", window),
            row(100, 121, "user", "キーリングってなに"),
            row(101, 130, "assistant", keyring),
            row(102, 200, "user", "ES書くべ"),
            row(103, 300, "assistant", "設問29はこう書ける。"),
        )

    private fun reconcile(
        state: ChatUiState,
        rows: List<SessionMessage> = page,
    ) = reconcileTranscript(state, target, session, rows, 0, true)

    private fun ChatUiState.texts() = messages.map { it.content }

    private val server = page.map { (it.content as JsonPrimitive).content }

    @Test
    fun mergedReplayedAndRewrittenCopiesAreShownOnce() {
        val state =
            ChatUiState(
                currentSessionId = session,
                messages =
                    listOf(
                        // The same row under the id it had before compression, never observed with its uid.
                        ChatMessage(
                            id = canonicalMessageId(target, session, 12),
                            role = MessageRole.ASSISTANT,
                            content = demo,
                            timestamp = 1_796_000_110_000L,
                        ),
                        local(119, MessageRole.USER, "キーリングってなに", "1"),
                        local(105, MessageRole.ASSISTANT, demo + window, "2"),
                        local(125, MessageRole.ASSISTANT, "キーリングは金庫みたいなもの。", "3"),
                        local(190, MessageRole.USER, "ES書くべ", "4"),
                        local(310, MessageRole.ASSISTANT, keyring, "5"),
                    ),
            )
        val once = reconcile(state)
        assertEquals(server, once.texts())
        assertEquals(server, reconcile(once).texts())
    }

    @Test
    fun repliesMergedAcrossReconnectsAreDroppedEvenWithFileLines() {
        val files = "PDFはA4一枚で確認済み。\n\nMEDIA:/srv/files/第11回.pdf\n\nMEDIA:/srv/files/第11回.docx"
        val middle = "中盤の追加確認は、承認が必要なため止まった。"
        val start = "前半の追加確認も、承認が必要なため止まった。"
        val all = "全編の追加確認は完了していない。"
        val rows =
            listOf(
                row(1, 0, "user", "文字起こしを読め"),
                row(2, 460, "assistant", files),
                row(3, 470, "assistant", middle),
                row(4, 490, "assistant", start),
                row(5, 500, "assistant", all),
            )
        // The stored row shows its file lines as files; the merged live copy still has the lines.
        val shown =
            rows.map { stored ->
                ChatMessage(
                    id = canonicalMessageId(target, session, stored.id!!.toLong()),
                    role = MessageRole.valueOf(stored.role!!.uppercase()),
                    content = (stored.content as JsonPrimitive).content.substringBefore("MEDIA:").trim(),
                    timestamp = stored.timestampEpochMs!!,
                )
            }
        val merged = local(455, MessageRole.ASSISTANT, files + start + all, "1")
        val state = ChatUiState(currentSessionId = session, messages = shown.take(1) + merged + shown.drop(1))
        val settled = settleTranscript(state, target, session, rows, live = false, emptySet(), emptySet())
        assertEquals(shown, settled.messages)
    }

    @Test
    fun aLiveReplyEndsWhenItsFinishedRowIsStored() {
        val live = local(125, MessageRole.ASSISTANT, keyring, "1")
        assertEquals(true, storesFinishedReply(page, live))
        val cut = live.copy(content = keyring.take(24))
        val longer = row(1, 130, "assistant", keyring + "続きの説明がまだある。".repeat(2))
        assertEquals(true, storesFinishedReply(listOf(longer), cut))
        // Interim commentary, an older equal reply and a short start say nothing about this one.
        assertEquals(false, storesFinishedReply(listOf(row(1, 130, "assistant", keyring, finish = "tool_calls")), live))
        assertEquals(false, storesFinishedReply(listOf(row(1, 60, "assistant", keyring)), live))
        assertEquals(false, storesFinishedReply(page, live.copy(content = "キー")))
    }

    @Test
    fun aReplyOwnedByTheWrongTurnStillFollowsItsOwnQuestion() {
        val first = reconcile(ChatUiState(currentSessionId = session))
        val ids = first.messages.map { it.id }
        val misowned =
            first.copy(
                messages = first.messages.reversed(),
                responseLedger =
                    first.responseLedger.copy(
                        responses =
                            listOf(
                                ResponseRecord(id = "a", userIds = listOf(ids[3]), messageIds = listOf(ids[6])),
                                ResponseRecord(id = "b", userIds = listOf(ids[5]), serverFollowUp = true),
                            ),
                    ),
            )
        val settled = reconcile(misowned)
        assertEquals(server, settled.texts())
        assertEquals(
            server,
            planMainChatTimeline(settled.messages, null, settled.responseLedger, false)
                .asReversed()
                .mapNotNull { it.message?.content },
        )
    }

    @Test
    fun whatTheServerDoesNotHoldIsKeptInItsPlace() {
        val state =
            ChatUiState(
                currentSessionId = session,
                messages =
                    listOf(
                        local(205, MessageRole.ASSISTANT, "設問を読んでいます。", "6"),
                        local(400, MessageRole.USER, "ES書くべ", "7"),
                    ),
            )
        assertEquals(
            server.dropLast(1) + "設問を読んでいます。" + server.last() + "ES書くべ",
            reconcile(state).texts(),
        )
    }

    @Test
    fun aStoredCopyThatArrivesBeforeItsBindingIsNotShownTwice() {
        val reply = local(150, MessageRole.ASSISTANT, demo, "11")
        val copy = reply.copy(id = canonicalMessageId(target, session, 98), timestamp = reply.timestamp + 20_000)
        val other = copy.copy(id = canonicalMessageId(target, session, 99), timestamp = reply.timestamp + 90_000)
        assertEquals(listOf(reply, other), hideEchoes(listOf(reply, copy, other)))
    }

    @Test
    fun reasoningOfADroppedCopyMovesToTheStoredReply() {
        val copy = local(105, MessageRole.ASSISTANT, demo + window, "12").copy(reasoningText = "trace")
        val once = reconcile(ChatUiState(currentSessionId = session, messages = listOf(copy)))
        assertEquals(1, once.messages.count { it.reasoningText == "trace" && it.content in listOf(demo, window) })
        assertEquals(once.messages, reconcile(once).messages)
    }

    @Test
    fun theRunningTurnIsLeftAloneWhileEarlierTurnsSettle() {
        val running = page.dropLast(1)
        val state =
            ChatUiState(
                currentSessionId = session,
                isAgentTyping = true,
                messages =
                    listOf(
                        local(105, MessageRole.ASSISTANT, demo + window, "8"),
                        local(199, MessageRole.USER, "ES書くべ", "9"),
                        local(210, MessageRole.ASSISTANT, "設問29は", "10"),
                    ),
            )
        val texts = reconcile(state, running).texts()
        assertEquals(1, texts.count { it == demo })
        assertEquals(0, texts.count { it == demo + window })
        assertEquals(1, texts.count { it == "設問29は" })
    }
}
