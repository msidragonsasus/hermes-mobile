package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.model.Attachment
import com.m57.hermescontrol.data.model.AttachmentSource
import com.m57.hermescontrol.data.model.SessionMessage
import com.m57.hermescontrol.data.remote.GatewayFileClient

/**
 * Maps REST transcript rows ([SessionMessage]) into UI [ChatMessage]s.
 *
 * Verbatim extraction of ChatViewModel.mapServerMessages (corral 2 of the
 * 2026-08 delegate refactor). Pure with respect to the VM: it reads the live
 * message list supplied by the caller and one paging-mode flag — no state
 * mutation, no I/O beyond URL construction.
 */
internal fun mapServerMessages(
    sessionId: String,
    messages: List<SessionMessage>,
    offset: Int,
    latestPaging: Boolean,
    liveMessages: List<ChatMessage>,
): List<ChatMessage> {
    val existingReasoningMap =
        liveMessages
            .filter { it.reasoningText.isNotBlank() && it.displayKind != "hidden" && !it.hasServerDisplayProjection }
            .associateBy { it.content }

    // Older REST transcripts omit tool names. Match their results to live rows so
    // their identity and rich payload survive a refresh. Issue #771.
    val liveToolByResult = linkedMapOf<String, ChatMessage>()
    liveMessages
        .filter { it.role == MessageRole.TOOL }
        .sortedBy { it.id.startsWith("rest-") } // prefer live WS copies
        .forEach { msg ->
            canonicalToolResultKey(msg.content)?.let { key ->
                liveToolByResult.putIfAbsent(key, msg)
            }
        }

    // Issue #842: REST transcript rows carry the gateway's `tool_call_id`
    // — prefer matching live bubbles by that 1:1 identity. It works for
    // EVERY tool shape, including MCP/web rows whose REST copy is raw
    // `<untrusted_tool_result>` text with no JSON key to canonicalize.
    val liveToolByCallId = linkedMapOf<String, ChatMessage>()
    liveMessages
        .filter { it.role == MessageRole.TOOL && it.toolCallId.isNotBlank() }
        .sortedBy { it.id.startsWith("rest-") } // prefer live WS copies
        .forEach { msg ->
            liveToolByCallId.putIfAbsent(msg.toolCallId, msg)
        }

    val mapped = mutableListOf<ChatMessage>()
    // The gateway stores a reasoning-model's thinking as its OWN assistant
    // row (content = "", reasoning = trace) directly before the answer row.
    // Rendering that as a standalone empty assistant bubble is the
    // "reasoning box in a separate bubble" artifact — fold it into the
    // next assistant message with content instead. Issue #771.
    var pendingReasoning: String? = null

    messages.forEachIndexed { index, msg ->
        val role =
            when (msg.role?.lowercase()) {
                "user" -> MessageRole.USER
                "system" -> MessageRole.SYSTEM
                "tool" -> MessageRole.TOOL
                else -> MessageRole.ASSISTANT
            }
        val globalIndex = offset + index
        // Issue #859: under newest-anchored paging use the server's
        // AUTOINCREMENT row id as the stable key — from-end positions shift
        // as the transcript grows and would collide across hydrations
        // (distinctBy would silently drop the newest copy). Legacy paging
        // keeps the absolute-position key its count-based sync math needs.
        val restId =
            if (latestPaging) {
                msg.id?.let { "rest-$sessionId-$it" } ?: "rest-$sessionId-$globalIndex"
            } else {
                "rest-$sessionId-$globalIndex"
            }
        val timestamp =
            msg.timestampText
                ?.toDoubleOrNull()
                ?.times(1000)
                ?.toLong()
                ?: System.currentTimeMillis()

        val liveTool =
            if (role == MessageRole.TOOL) {
                liveToolByCallId[msg.toolCallId]
                    ?: canonicalToolResultKey(msg.contentText)?.let(liveToolByResult::get)
            } else {
                null
            }
        val hidden = msg.display_kind == "hidden" || msg.isModelOnly
        val projected = hidden || msg.hasDisplayProjection
        val displayedUser =
            if (role == MessageRole.USER && !hidden) RichAnswerPrompt.displayText(msg.displayContentText) else null
        val companyDataRefs =
            displayedUser?.companyDataRefs.orEmpty().ifEmpty {
                if (displayedUser != null && msg.hasDisplayProjection) {
                    CareerDataReferencePrompt.project(msg.contentText).companyDataRefs
                } else {
                    emptyList()
                }
            }
        // Keep a same-ID tombstone so a refresh overwrites an older visible cache row.
        if (hidden || (msg.hasDisplayProjection && msg.displayContentText.isBlank() && companyDataRefs.isEmpty())) {
            mapped.add(
                ChatMessage(
                    id = liveTool?.id ?: restId,
                    role = role,
                    content = "",
                    toolName = liveTool?.toolName,
                    toolCallId = msg.toolCallId,
                    timestamp = timestamp,
                    displayKind = "hidden",
                    hasServerDisplayProjection = true,
                ),
            )
            return@forEachIndexed
        }

        // User rows drop what the app/server wrapped around the typed text; prefixed attachment
        // refs come back as cards below.
        val rawContent = displayedUser?.text ?: msg.displayContentText
        val rowReasoning =
            if (projected) {
                ""
            } else if (msg.reasoningText.isNotBlank()) {
                msg.reasoningText
            } else {
                existingReasoningMap[rawContent]?.reasoningText.orEmpty()
            }

        // Empty assistant row — two cases stored by the gateway:
        //  1. Reasoning-only: thinking-model split storage (content = "",
        //     reasoning = trace). Stash the trace and fold it into the
        //     next assistant message that has content (issue #771).
        //  2. Tool-call placeholder: non-reasoning models emit content = ""
        //     with tool_calls metadata and no reasoning. These carry no
        //     user-visible text and must not render as empty bubbles
        //     (issue #956).
        if (role == MessageRole.ASSISTANT && rawContent.isBlank()) {
            if (rowReasoning.isNotBlank()) {
                pendingReasoning = rowReasoning
            }
            return@forEachIndexed
        }

        var finalContent = rawContent
        var attachments: List<Attachment>? = displayedUser?.fileRefs?.let(::gatewayAttachments)
        if (role == MessageRole.ASSISTANT && rawContent.contains("MEDIA:")) {
            val items = HostMediaExtractor.extract(rawContent)
            if (items.isNotEmpty()) {
                finalContent = HostMediaExtractor.strip(rawContent)
                attachments = gatewayAttachments(items.map { it.path })
            }
        }

        val finalReasoning =
            if (projected) {
                ""
            } else if (rowReasoning.isNotBlank()) {
                rowReasoning
            } else if (role == MessageRole.ASSISTANT && pendingReasoning != null) {
                pendingReasoning.also { pendingReasoning = null }
            } else {
                ""
            }

        val message =
            ChatMessage(
                id = restId,
                role = role,
                content = finalContent,
                reasoningText = finalReasoning,
                toolName = msg.tool_name?.takeIf { role == MessageRole.TOOL && it.isNotBlank() },
                toolCallId = msg.toolCallId,
                attachments = attachments,
                timestamp = timestamp,
                isStreaming = false,
                displayKind = msg.display_kind,
                hasServerDisplayProjection = projected,
                companyDataRefs = companyDataRefs,
            )
        // Reuse live tool identity so the projected body overwrites its cached UUID row.
        mapped.add(if (liveTool != null) preferServerDisplayProjection(message, liveTool) else message)
    }

    // A reasoning-only row with no following answer (interrupted turn):
    // don't drop the trace — attach it to the last assistant message.
    if (pendingReasoning != null) {
        val lastAssistantIdx =
            mapped.indexOfLast {
                it.role == MessageRole.ASSISTANT && it.displayKind != "hidden" && !it.hasServerDisplayProjection
            }
        if (lastAssistantIdx >= 0) {
            val target = mapped[lastAssistantIdx]
            if (target.reasoningText.isBlank()) {
                mapped[lastAssistantIdx] = target.copy(reasoningText = pendingReasoning)
            }
        }
    }

    return mapped
}

/** Host files as authenticated gateway cards; paths the gateway cannot serve are skipped. */
private fun gatewayAttachments(paths: List<String>): List<Attachment>? {
    if (paths.isEmpty()) return null
    val baseUrl = AuthManager.getBaseUrl()
    val token = AuthManager.getToken().orEmpty()
    return paths
        .mapNotNull { path ->
            val url = GatewayFileClient.buildMediaUrl(baseUrl, token, path) ?: return@mapNotNull null
            Attachment(
                uri = url,
                name = mediaNameFromPath(path),
                mimeType = mediaMimeForPath(path),
                size = 0,
                gatewayUrl = url,
                source = AttachmentSource.GATEWAY,
            )
        }.takeIf { it.isNotEmpty() }
}
