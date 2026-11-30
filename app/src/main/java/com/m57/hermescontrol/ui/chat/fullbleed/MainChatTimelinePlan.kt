package com.m57.hermescontrol.ui.chat.fullbleed

import com.m57.hermescontrol.botscreen.isScreenTool
import com.m57.hermescontrol.data.model.BrainstormSnapshot
import com.m57.hermescontrol.ui.chat.ChatMessage
import com.m57.hermescontrol.ui.chat.MessageRole
import com.m57.hermescontrol.ui.chat.ResponseLedger
import com.m57.hermescontrol.ui.chat.RichAnswerPrompt
import com.m57.hermescontrol.ui.chat.SPECIALIST_SETUP_REVIEW
import com.m57.hermescontrol.ui.chat.brainstorm.BrainstormParser
import com.m57.hermescontrol.ui.chat.components.messageActionText
import com.m57.hermescontrol.ui.chat.components.parseQuotedReply
import com.m57.hermescontrol.ui.chat.isApprovalTimelineRow
import com.m57.hermescontrol.ui.chat.nativeUiKey

internal data class MainChatRow(
    val key: String,
    val message: ChatMessage? = null,
    val live: Boolean = false,
    val nativeIdentity: String? = null,
    val reply: ReplyFooter? = null,
    val brainstorm: BrainstormSnapshot? = null,
    val screenOperation: ChatMessage? = null,
)

/** One key for the whole conversation, so at most one screen card can exist. */
internal const val SCREEN_OPERATION_KEY = "screen-operation"

internal const val MAIN_CHAT_WAITING_KEY = "main-chat-waiting"

/** A lazy slot changes only when live prose first appears, commits or moves to a new segment. */
internal fun ChatMessage.mainChatStreamingSlot(): ChatMessage? =
    if (displayKind == null && role == MessageRole.ASSISTANT &&
        (content.isNotBlank() || !attachments.isNullOrEmpty())
    ) {
        ChatMessage(id = id, role = role, content = "", timestamp = 0L, isStreaming = isStreaming)
    } else {
        null
    }

internal fun ChatMessage.isMainChatSearchable(): Boolean =
    when (role) {
        MessageRole.USER -> (displayKind == null && !isSyntheticSystemRow()) || displayKind == "steer"
        MessageRole.ASSISTANT -> displayKind == null && content.isNotBlank()
        else -> false
    }

/**
 * Between two syncs a live bubble and its stored row can be in the list together. Show one of them
 * now; the next reconciliation binds them. Only the tail is checked and one row hides one bubble.
 */
internal fun hideEchoes(messages: List<ChatMessage>): List<ChatMessage> {
    val start = (messages.size - ECHO_TAIL).coerceAtLeast(0)
    val tail = messages.subList(start, messages.size)

    fun comparable(message: ChatMessage) =
        message.displayKind == null && message.approvalInfo == null && message.clarifyInfo == null &&
            message.content.isNotBlank() && (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT)

    fun body(message: ChatMessage) = RichAnswerPrompt.visibleText(message.content).filterNot(Char::isWhitespace)
    val stored =
        tail.filter { it.id.startsWith("canonical:") && comparable(it) }.map { it to body(it) }.toMutableList()
    if (stored.isEmpty()) return messages
    val hidden = mutableSetOf<String>()
    for (local in tail) {
        if (!liveBubbleId.matches(local.id) || !comparable(local)) continue
        val text = body(local)
        val echo =
            stored.firstOrNull { (row, rowText) ->
                row.role == local.role && rowText == text &&
                    row.timestamp in (local.timestamp - ECHO_SKEW_MS)..(local.timestamp + ECHO_WINDOW_MS)
            } ?: continue
        stored.remove(echo)
        // The live bubble may hold files or reasoning the stored row does not.
        hidden += echo.first.id
    }
    return if (hidden.isEmpty()) messages else messages.filterNot { it.id in hidden }
}

private const val ECHO_TAIL = 80
private const val ECHO_SKEW_MS = 60_000L
private const val ECHO_WINDOW_MS = 60 * 60 * 1000L
private val liveBubbleId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** The newest screen tool call of the unfinished response. Finished turns have none. */
internal fun activeScreenOperation(
    messages: List<ChatMessage>,
    ledger: ResponseLedger,
): ChatMessage? {
    val active =
        ledger.responses.singleOrNull {
            it.id == ledger.activeId && it.finishedAt == null && it.authority.terminals.isEmpty()
        } ?: return null
    val ids = active.messageIds.toSet()
    return messages.lastOrNull { it.role == MessageRole.TOOL && it.id in ids && isScreenTool(it.toolName) }
}

/**
 * Use the canonical turn planner to align picks from the transcript with their user prompts.
 * Build turns in reading order, then return newest-first lazy indices for the reversed column.
 * The live slot carries identity only. The visible lazy item reads the latest text itself.
 */
internal fun planMainChatTimeline(
    messages: List<ChatMessage>,
    streamingSlot: ChatMessage?,
    ledger: ResponseLedger,
    waitingForFirstText: Boolean,
    allowReplyActions: Boolean = true,
    showsLivePreview: Boolean = false,
    brainstormsById: Map<String, BrainstormSnapshot> = emptyMap(),
    showScreenOperation: Boolean = false,
): List<MainChatRow> {
    val turns = groupIntoTurnsWithStreaming(hideEchoes(messages), streamingSlot, ledger, showsLivePreview)
    val duplicateBrainstormIds = BrainstormParser.duplicateBrainstormMessageIds(turns)
    val mergedBrainstorms = BrainstormParser.collectMergedFromMessages(messages, brainstormsById)
    val actionLedger =
        if (allowReplyActions) {
            ledger
        } else {
            ledger.copy(
                responses = ledger.responses.filterNot { it.id == ledger.activeId },
            )
        }
    val footers = turns.replyFooters(ReplyLifecycle(ledger = actionLedger))
    return buildList {
        var nativeTurnAnchor = "leading"
        turns.forEachIndexed { index, turn ->
            when (turn) {
                is ChatTurn.User -> {
                    val message = turn.message
                    nativeTurnAnchor =
                        nativeUiKey(message.timestamp.toString(), RichAnswerPrompt.visibleText(message.content))
                    add(MainChatRow("user-${message.id}", message))
                }

                is ChatTurn.Agent -> {
                    var proseIndex = 0
                    for (entry in turn.entries) {
                        when (entry) {
                            is AgentEntry.Prose -> {
                                val message = entry.message
                                val nativeIdentity = nativeUiKey(nativeTurnAnchor, (proseIndex++).toString())
                                val live = message === streamingSlot
                                if (live || message.content.isNotBlank() || !message.attachments.isNullOrEmpty()) {
                                    add(
                                        MainChatRow(
                                            "prose-${message.id}",
                                            message,
                                            live,
                                            nativeIdentity,
                                            footers[index],
                                        ),
                                    )
                                }
                            }

                            is AgentEntry.SystemEvent -> {
                                val message = entry.message
                                if (message.role == MessageRole.USER && message.displayKind == "steer") {
                                    add(MainChatRow("user-${message.id}", message))
                                } else if (message.id == SPECIALIST_SETUP_REVIEW || message.isApprovalTimelineRow() ||
                                    message.clarifyInfo != null
                                ) {
                                    add(MainChatRow("sys-${message.id}", message))
                                }
                            }

                            is AgentEntry.ToolRow -> {
                                val message = entry.message
                                if (message.id !in duplicateBrainstormIds) {
                                    val snapshot = BrainstormParser.resolveForToolMessage(message, mergedBrainstorms)
                                    if (snapshot != null) {
                                        add(MainChatRow("brainstorm-" + message.id, message, brainstorm = snapshot))
                                    }
                                }
                            }

                            is AgentEntry.ConnectionEvents -> {
                                continue
                            }
                        }
                    }
                }
            }
        }
        if (showScreenOperation) {
            activeScreenOperation(messages, ledger)?.let {
                add(MainChatRow(SCREEN_OPERATION_KEY, message = null, screenOperation = it))
            }
        }
        if (waitingForFirstText && streamingSlot == null) add(MainChatRow(MAIN_CHAT_WAITING_KEY))
    }.asReversed()
}

private data class QuotedMessageSource(
    val identity: String,
    val index: Int,
)

/** The wire quote has no source ID. Resolve it against unambiguous earlier messages only. */
internal fun List<MainChatRow>.resolveQuotedReplySources(): Map<String, Int> {
    val quotes = mutableMapOf<String, String>()
    for (row in this) {
        val message = row.message?.takeIf { it.role == MessageRole.USER } ?: continue
        parseQuotedReply(message.content)?.let { quotes[row.key] = it.quote }
    }
    if (quotes.isEmpty()) return emptyMap()

    val wanted = quotes.values.toHashSet()
    val sources = mutableMapOf<String, QuotedMessageSource?>()
    val resolved = mutableMapOf<String, Int>()

    fun indexText(
        text: String,
        source: QuotedMessageSource,
    ) {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized !in wanted) return
        val previous = sources[normalized]
        if (previous?.identity == source.identity) return
        sources[normalized] = if (normalized in sources) null else source
    }

    for (index in indices.reversed()) {
        val row = this[index]
        val message = row.message ?: continue
        quotes[row.key]?.let { sources[it] }?.let { resolved[row.key] = it.index }
        if (row.live || message.isStreaming ||
            (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT)
        ) {
            continue
        }
        val source = QuotedMessageSource(row.reply?.responseId?.takeIf { it.isNotBlank() } ?: message.id, index)
        indexText(messageActionText(message), source)
        row.reply?.let { indexText(it.text, source) }
    }
    return resolved
}
