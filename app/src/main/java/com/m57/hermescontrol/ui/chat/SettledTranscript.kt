package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.data.model.SessionMessage

/**
 * Finished history is the server's: its newest page decides which rows exist and in what order.
 *
 * Reconciliation binds rows by receipts and ids. Work that overlaps a running turn (a queued send,
 * a background completion, context compression, a lost completion) can leave local rows no binding
 * describes: two replies streamed into one bubble, a rewritten row under its old id, a replayed
 * reply. This last pass works on the settled part of the page only:
 * - page rows take the page order;
 * - a local user or assistant copy is dropped only when page rows already show everything it says;
 * - anything the page does not show (an unsent message, an interim note) stays, placed
 *   by its time; system rows and approvals keep their place.
 * Rows of the turn that is still running are not touched.
 */
internal fun settleTranscript(
    state: ChatUiState,
    target: String,
    session: String,
    raw: List<SessionMessage>,
    live: Boolean,
    running: Set<String>,
    pinned: Set<String>,
): ChatUiState {
    val addressed = raw.filter { (it.id ?: 0) > 0 }
    val times = addressed.mapNotNull { it.timestampEpochMs }
    // Without real times there is no page interval to settle.
    if (times.size != addressed.size || times.distinct().size < 2) return state
    val settledEnd =
        if (live) {
            addressed.indexOfLast { it.role == "assistant" && it.finish_reason == "stop" }
        } else {
            addressed.lastIndex
        }
    if (settledEnd < 0) return state
    val positions = addressed.indices.associateBy { addressed[it].id!!.toLong() }
    val ledger = state.responseLedger
    val addressesByAlias =
        ledger.aliases.entries
            .mapNotNull { (row, id) -> row.toLongOrNull()?.let { id to it } }
            .groupBy({ it.first }, { it.second })
    val pageIds = addressed.associate { canonicalMessageId(target, session, it.id!!.toLong()) to it.id.toLong() }

    fun position(message: ChatMessage): Int? =
        (listOfNotNull(pageIds[message.id]) + addressesByAlias[message.id].orEmpty())
            .mapNotNull(positions::get)
            .maxOrNull()

    val pageRows = state.messages.mapNotNull { message -> position(message)?.let { message to it } }
    // One displayed row per address; the server-addressed copy is the spare when an alias shows it too.
    val shown =
        pageRows
            .groupBy { it.second }
            .mapValues { (_, copies) -> (copies.firstOrNull { it.first.id !in pageIds } ?: copies.first()).first }
    val spare = pageRows.filter { (message, at) -> shown.getValue(at) !== message }.mapTo(HashSet()) { it.first.id }
    val settledShown = shown.filterKeys { it <= settledEnd }.toSortedMap()
    if (settledShown.isEmpty()) return state

    val from = addressed.minOf { it.timestampEpochMs!! }
    val until = if (live) addressed[settledEnd].timestampEpochMs!! else Long.MAX_VALUE
    val coverage =
        SettledCoverage(
            settledShown.map { (at, message) ->
                SettledRow(addressed[at].timestampEpochMs!!, message, addressed[at].displayContentText)
            },
        )

    val before = mutableListOf<ChatMessage>()
    val leftovers = mutableListOf<ChatMessage>()
    val tail = mutableListOf<ChatMessage>()
    val dropped = mutableSetOf<String>()
    val shownIds = shown.entries.associate { (at, message) -> message.id to at }
    val lowest = positions.keys.min()
    val pinnedAfter = mutableListOf<Pair<Int, ChatMessage>>()
    var lastPage = -1
    for (message in state.messages) {
        val at = shownIds[message.id]
        when {
            message.id in spare && at == null -> {
                dropped += message.id
            }

            at != null && at <= settledEnd -> {
                lastPage = at
            }

            at != null || message.id in running || message.isStreaming -> {
                tail += message
            }

            message.id in pinned || message.role == MessageRole.SYSTEM -> {
                if (lastPage < 0) before += message else pinnedAfter += lastPage to message
            }

            message.timestamp > until -> {
                tail += message
            }

            message.timestamp < from -> {
                if (lastPage >= 0 && message.timestamp <= 0) pinnedAfter += lastPage to message else before += message
            }

            coverage.shows(message) -> {
                dropped += message.id
            }

            (canonicalRowOf(message.id, target, session) ?: Long.MAX_VALUE) < lowest -> {
                before += message
            }

            else -> {
                leftovers += message
            }
        }
    }

    val following = pinnedAfter.groupBy({ it.first }, { it.second })
    val settled =
        settledShown
            .flatMap { (at, message) ->
                val time = addressed[at].timestampEpochMs!!
                (listOf(message) + following[at].orEmpty()).map { time to it }
            }.toMutableList()
    for (message in leftovers) {
        val slot = settled.indexOfLast { (time, _) -> time <= message.timestamp } + 1
        settled.add(slot, message.timestamp to message)
    }
    val messages =
        before +
            settled.map { (_, message) ->
                coverage.reasoning[message.id]
                    ?.takeIf { message.reasoningText.isBlank() && !message.hasServerDisplayProjection }
                    ?.let { message.copy(reasoningText = it) } ?: message
            } + tail
    val ordered = ledger.serverOrderedUserIds + settledShown.values.filter { it.role == MessageRole.USER }.map { it.id }
    if (dropped.isEmpty() && messages == state.messages && ordered == ledger.serverOrderedUserIds) return state
    return state.copy(
        messages = messages,
        responseLedger =
            ledger.copy(
                serverOrderedUserIds = ordered,
                aliases = ledger.aliases.filterValues { it !in dropped },
                pendingInputs = ledger.pendingInputs - dropped,
                responses =
                    if (dropped.isEmpty()) {
                        ledger.responses
                    } else {
                        ledger.responses.map { record ->
                            record.copy(
                                messageIds = record.messageIds.filterNot { it in dropped },
                                userIds = record.userIds.filterNot { it in dropped },
                            )
                        }
                    },
            ),
    )
}

/** A displayed page row. [source] is its stored text, which still has the file lines a bubble hides. */
private class SettledRow(
    val time: Long,
    val message: ChatMessage,
    val source: String,
)

/** Answers whether the displayed page rows already hold everything a local copy says. */
private class SettledCoverage(
    rows: List<SettledRow>,
) {
    private val users =
        rows
            .filter { it.message.role == MessageRole.USER }
            .mapTo(mutableListOf()) { Reply(it.time, listOf(compact(it.message.content)), it.message) }
    private val replies =
        rows
            .filter { it.message.role == MessageRole.ASSISTANT }
            .map { row ->
                // A live copy can still hold the file lines that the stored row shows as files.
                val bodies = listOf(row.source, row.message.content).map(::compact).filter { it.isNotEmpty() }
                Reply(row.time, bodies.distinct().sortedByDescending { it.length }, row.message)
            }.filter { it.bodies.isNotEmpty() }
    private val toolCalls =
        rows.mapNotNullTo(HashSet()) { row ->
            row.message.toolCallId.takeIf { row.message.role == MessageRole.TOOL && it.isNotBlank() }
        }

    /** Reasoning of dropped copies, for the row that now stands for them. */
    val reasoning = mutableMapOf<String, String>()

    private class Reply(
        val time: Long,
        val bodies: List<String>,
        val message: ChatMessage,
    )

    fun shows(message: ChatMessage): Boolean {
        if (message.approvalInfo != null || message.clarifyInfo != null || message.toolOutputRiskData != null) {
            return false
        }
        return when (message.role) {
            MessageRole.USER -> showsUser(message)
            MessageRole.ASSISTANT -> message.displayKind == null && showsReply(message)
            MessageRole.TOOL -> message.toolCallId in toolCalls
            else -> false
        }
    }

    /** Equal text is the same send only when the server stored it after the local tap; one row covers one copy. */
    private fun showsUser(message: ChatMessage): Boolean {
        val body = compact(message.content)
        val match =
            users.firstOrNull { row ->
                row.message.displayKind == message.displayKind && row.bodies.single() == body &&
                    row.time >= message.timestamp - CLOCK_SKEW_MS && keepsAttachments(message, listOf(row.message))
            } ?: return false
        users.remove(match)
        return true
    }

    private fun showsReply(message: ChatMessage): Boolean {
        var rest = compact(message.content)
        // Nothing to compare: it may hold reasoning or files the page does not.
        if (rest.isEmpty()) return false
        val near = replies.filter { it.time >= message.timestamp - REPLAY_WINDOW_MS }
        val used = mutableListOf<ChatMessage>()
        // Replies streamed into one bubble: remove each whole reply it contains.
        for (reply in near.sortedByDescending { it.bodies.first().length }) {
            val body = reply.bodies.firstOrNull { it in rest } ?: continue
            val at = rest.indexOf(body)
            rest = rest.removeRange(at, at + body.length)
            used += reply.message
        }
        if (rest.isNotEmpty()) {
            // A cut-off start of one more reply.
            val cut =
                near.firstOrNull { reply ->
                    reply.message !in used && reply.bodies.any { it.startsWith(rest) }
                } ?: return false
            used += cut.message
        }
        if (!keepsAttachments(message, used)) return false
        if (message.reasoningText.isNotBlank()) reasoning.putIfAbsent(used.first().id, message.reasoningText)
        return true
    }

    private fun keepsAttachments(
        message: ChatMessage,
        rows: List<ChatMessage>,
    ): Boolean {
        val kept = rows.flatMap { it.attachments.orEmpty() }.mapTo(HashSet()) { it.name }
        return message.attachments.orEmpty().all { it.name in kept }
    }

    private fun compact(text: String): String = compactReplyText(text)
}

/** Reply text without the differences that rendering, storage and streaming add. */
internal fun compactReplyText(text: String): String =
    RichAnswerPrompt.visibleText(text).filterNot { it.isWhitespace() || it == '*' || it == '`' }

/** The server stored [live] as a finished reply, so nothing more can be streamed into it. */
internal fun storesFinishedReply(
    page: List<SessionMessage>,
    live: ChatMessage,
): Boolean {
    val body = compactReplyText(live.content)
    if (body.isEmpty()) return false
    return page.any { row ->
        if (row.role != "assistant" || row.finish_reason != "stop") return@any false
        val storedAt = row.timestampEpochMs ?: return@any false
        if (storedAt < live.timestamp - CLOCK_SKEW_MS) return@any false
        val stored = compactReplyText(row.displayContentText)
        // The connection may have dropped before the end of the reply arrived.
        stored == body || (body.length >= MIN_CUT_REPLY && stored.startsWith(body))
    }
}

private const val MIN_CUT_REPLY = 20

private const val CLOCK_SKEW_MS = 5_000L

/** A reply replayed after a reconnect carries its arrival time, later than the stored row. */
private const val REPLAY_WINDOW_MS = 30 * 60 * 1000L
