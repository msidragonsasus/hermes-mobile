package com.m57.hermescontrol.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
data class SessionMessagesResponse(
    val messages: List<SessionMessage>,
    val offset: Int? = null,
    val total: Int? = null,
    val pagination: PaginationInfo? = null,
    val session_id: String? = null,
)

/**
 * Echo of the backend's pagination state for GET /api/sessions/{id}/messages
 * (hermes_cli/web_routers/sessions.py). Absent on legacy backends that
 * predate the `order` param — its presence also proves `order=latest` was
 * honored (issue #859).
 */
@Serializable
data class PaginationInfo(
    val limit: Int? = null,
    val offset: Int? = null,
    val order: String? = null,
    val returned: Int? = null,
)

@Serializable
data class SessionMessage(
    // The gateway's AUTOINCREMENT row id (hermes_state_common.py
    // messages.id) — stable, unique and never reused. Used as the chat-list
    // stable key under newest-anchored paging (issue #859).
    val id: Int? = null,
    val role: String? = null,
    val content: JsonElement? = null,
    val timestamp: JsonElement? = null,
    val type: String? = null,
    val reasoning: JsonElement? = null,
    val reasoning_text: JsonElement? = null,
    val tool_call_id: String? = null,
    val tool_calls: JsonElement? = null,
    /**
     * Timeline-marker tag (backend NS-656 lineage, issue #904): markers like
     * `model_switch` / `personality_switch` / `auto_continue` ride as
     * role=user rows so strict providers accept them mid-conversation, but
     * they are NOT user turns. Nullable/additive — old backends omit it.
     */
    val display_kind: String? = null,
    /** Display-only metadata for the marker (e.g. delegation result counts). */
    val display_metadata: JsonElement? = null,
    /** Authoritative display-only body; physical content remains available for export. */
    val display_content: JsonElement? = null,
    /**
     * Stable message identity across row rewrites. Context compression re-inserts the kept
     * transcript under NEW row ids and deactivates the old rows; the uid stays the same.
     */
    val message_uid: String? = null,
    val finish_reason: String? = null,
    val tool_name: String? = null,
) {
    val timestampText: String?
        get() = (timestamp as? JsonPrimitive)?.content

    val timestampEpochMs: Long?
        get() {
            val prim = timestamp as? JsonPrimitive ?: return null
            val asLong = prim.longOrNull
            if (asLong != null) {
                return if (asLong < 10_000_000_000L) asLong * 1000L else asLong
            }
            val asDouble = prim.doubleOrNull
            if (asDouble != null) {
                return (asDouble * 1000L).toLong()
            }
            return null
        }

    val contentText: String
        get() = messageContentText(content)

    val hasDisplayProjection: Boolean
        get() = display_content != null && display_content != JsonNull

    val displayContentText: String
        get() = if (hasDisplayProjection) messageContentText(display_content) else contentText

    val isModelOnly: Boolean
        get() = displayMetadataFlag("model_only")

    val isQueuedPrompt: Boolean
        get() = role == "user" && displayMetadataFlag("_queued_prompt")

    private fun displayMetadataFlag(key: String): Boolean {
        val metadata =
            when (val raw = display_metadata) {
                is JsonObject -> {
                    raw
                }

                is JsonPrimitive -> {
                    if (raw.isString) {
                        runCatching { Json.parseToJsonElement(raw.content) }.getOrNull() as? JsonObject
                    } else {
                        null
                    }
                }

                else -> {
                    null
                }
            }
        val flag = metadata?.get(key) as? JsonPrimitive
        return flag?.isString == false && flag.booleanOrNull == true
    }

    val reasoningText: String
        get() =
            when (val r = reasoning ?: reasoning_text) {
                is JsonPrimitive -> r.content
                null -> ""
                else -> r.toString()
            }

    val toolCallId: String
        get() = tool_call_id.orEmpty()
}
