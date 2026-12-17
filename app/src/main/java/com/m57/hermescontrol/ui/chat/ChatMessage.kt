package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.career.CareerChatDataReference
import com.m57.hermescontrol.data.model.Attachment
import com.m57.hermescontrol.domain.hermes.AttentionStatus
import com.m57.hermescontrol.domain.hermes.RequestRef
import java.util.UUID

/**
 * Metadata for a [ChatMessage] that represents an approval request.
 * When present, the UI renders approval buttons inline.
 * Request identity and controls are transient. The transcript may cache a settled status for display.
 */
data class ApprovalInfo(
    val command: String?,
    val description: String?,
    val patternKeys: List<String>?,
    /** Backend `request_id` — sent back in `approval.respond` to pin the exact pending. */
    val requestId: String? = null,
    /** Backend-advertised choices (`once`/`session`/`always`/`deny`). Null = legacy Run/Deny. */
    val choices: List<String>? = null,
    /** False → hide "Always allow" (tirith warning, desktop parity). */
    val allowPermanent: Boolean? = null,
    /** True → Smart DENY override, once/deny only. */
    val smartDenied: Boolean? = null,
    val ref: RequestRef? = null,
    val status: AttentionStatus = AttentionStatus.PENDING,
    val responseEnabled: Boolean = false,
    /** Connection lost before any answer was sent: keep the card open until the request is observed again. */
    val held: Boolean = false,
    /** The choice this device sent; shown only once the server confirmed it. */
    val decision: String? = null,
)

internal const val APPROVAL_MESSAGE_PREFIX = "承認が必要です\n"

internal fun ChatMessage.isApprovalTimelineRow(): Boolean =
    role == MessageRole.SYSTEM &&
        (approvalInfo != null || (!id.startsWith("canonical:") && content.startsWith(APPROVAL_MESSAGE_PREFIX)))

internal fun ChatMessage.settledApprovalStatus(): AttentionStatus? =
    approvalInfo?.status?.takeIf { it == AttentionStatus.CONFIRMED || it == AttentionStatus.EXPIRED }

/**
 * Risk metadata from the backend's [tool.output_risk] WS event.
 * Attached to the tool [ChatMessage] so the UI can render a security chip.
 * Transient — not persisted to SQLite.
 */
data class ToolOutputRiskData(
    val risk: String, // "low" | "medium" | "high"
    val findings: List<String>,
    val redacted: Boolean,
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val content: String,
    val reasoningText: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false,
    val toolName: String? = null,
    val toolStatus: ToolStatus? = null,
    /**
     * Gateway tool call id (`call_00_...`, from `tool.start` payload `tool_id`
     * / REST `tool_call_id`). The REST transcript and the WS stream carry the
     * SAME id for one tool call, so it is the robust 1:1 identity for
     * deduplicating tool rows (issue #842) — result-content canonicalization
     * fails for MCP/web tools because the REST side stores the payload as raw
     * `<untrusted_tool_result>` text, not JSON.
     */
    val toolCallId: String = "",
    val approvalInfo: ApprovalInfo? = null,
    /** Transient clarify request data — when present, renders [ClarifyBubble] inline. */
    val clarifyInfo: ClarifyUi? = null,
    /** Files attached to this message — shown inline in the bubble. */
    val attachments: List<Attachment>? = null,
    /**
     * Risk metadata from [tool.output_risk] WS event.
     * When risk is "medium"/"high" or redacted is true, the UI shows a ⚠ chip.
     * Transient — not persisted to SQLite.
     */
    val toolOutputRiskData: ToolOutputRiskData? = null,
    /**
     * Live preview/progress text from the backend's [tool.progress] WS event.
     * Transient — not persisted to SQLite.
     */
    val progressPreview: String? = null,
    /**
     * Timeline-marker tag carried from the backend's `display_kind`
     * (issue #904): `model_switch` / `personality_switch` / `auto_continue`
     * ride as role=user rows but are NOT user input — the chat list renders
     * them as centered timeline chips instead of user bubbles.
     */
    val displayKind: String? = null,
    /**
     * Timestamp (ms) when the assistant message finished streaming.
     * When present, rendered at the bottom beside the copy button.
     */
    val finishTimestamp: Long? = null,
    /** Original visible source observed before MEDIA display stripping; never a transport URL or reply proof. */
    val sourceBody: String? = null,
    /** Fresh REST display authority; only its selected body/hidden marker is cached. */
    val hasServerDisplayProjection: Boolean = false,
    val companyDataRefs: List<CareerChatDataReference> = emptyList(),
    /** Non-null while this optimistic user bubble belongs to an in-flight outgoing queue item. */
    val pendingDraftId: String? = null,
)

/** Project only observed source text into the existing body column; never recover stale prose. */
internal fun ChatMessage.bodyForStorage(): String {
    if (companyDataRefs.isNotEmpty()) return CareerDataReferencePrompt.append(content, companyDataRefs)
    val source = sourceBody ?: return content
    if (source == content || HostMediaExtractor.strip(source) == content) return source
    // A copied hint can outlive a prose edit. Keep newer prose and only the known file directives.
    val currentPaths = HostMediaExtractor.extract(content).map { it.path }.toSet()
    val missing = HostMediaExtractor.extract(source).distinctBy { it.path }.filterNot { it.path in currentPaths }
    return if (missing.isEmpty()) content else content + "\n" + missing.joinToString("\n") { it.match }
}

internal fun ChatMessage.sourceMediaPaths(): Set<String> =
    HostMediaExtractor.extract(bodyForStorage()).map { it.path }.toSet()

/**
 * Single live transcript log entry for subagent execution.
 */
data class SubagentLogLine(
    val timestamp: Long = System.currentTimeMillis(),
    val text: String,
    val isError: Boolean = false,
    val isSummary: Boolean = false,
)

/**
 * Representation of a single task/todo item in the agent's plan.
 */
data class TodoItem(
    val id: String,
    val content: String,
    val status: String = "pending", // "pending" | "in_progress" | "completed" | "cancelled"
    val parent: String? = null,
) {
    val isCompleted: Boolean get() = status == "completed" || status == "done"
    val isInProgress: Boolean get() = status == "in_progress" || status == "running"
    val isCancelled: Boolean get() = status == "cancelled" || status == "failed"
    val isPending: Boolean get() = status == "pending" || status == "queued"
    val isSubtask: Boolean get() = !parent.isNullOrBlank()
}

/**
 * Representation of subagent execution details for transient UI indicators.
 *
 * Events: `subagent.spawn_requested`, `subagent.start`, `subagent.progress`, `subagent.complete`
 */
data class SubagentIndicator(
    val type: String, // subagent.spawn_requested / start / progress / complete
    val goal: String? = null,
    val taskIndex: Int? = null,
    val taskCount: Int? = null,
    val text: String? = null, // preview line
    val status: String? = null, // running / queued / completed / failed
    val summary: String? = null, // complete only
    val subagentId: String? = null,
    val logs: List<SubagentLogLine> = emptyList(),
    val durationSeconds: Double? = null,
    val model: String? = null,
    val childSessionId: String? = null,
) {
    val isComplete: Boolean get() =
        !isFailed && !isCancelled &&
            (type == "subagent.complete" || status in setOf("completed", "done", "success"))
    val isFailed: Boolean get() = status in setOf("failed", "interrupted", "error", "timeout")
    val isCancelled: Boolean get() = status == "cancelled" || status == "stopped" || status == "canceled"
    val isSteered: Boolean get() = status == "steered"
    val isQueued: Boolean get() = status == "queued"
    val isRunning: Boolean get() = !isComplete && !isFailed && !isCancelled && !isQueued
    val isTerminal: Boolean get() = isComplete || isFailed || isCancelled
}

enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM,
    TOOL,
}

enum class ToolStatus {
    RUNNING,
    COMPLETED,
    FAILED,
}
