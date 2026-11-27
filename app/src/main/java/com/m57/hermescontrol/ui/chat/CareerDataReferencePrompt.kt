package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.career.CareerChatDataReference
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Company data context shared by outgoing drafts, the wire prompt, and restored history. */
internal object CareerDataReferencePrompt {
    private const val MARKER = "<!--hermes-career-data-refs:v1-->"
    private const val OPEN = "<hermes-career-data-refs>"
    private const val CLOSE = "</hermes-career-data-refs>"
    private const val INSTRUCTION =
        "Read referenced items as needed via career_company_data_read(action=\"get\", company_id=..., item_id=...). " +
            "If no request is given, summarize the items."

    private val json = Json { ignoreUnknownKeys = true }
    private val referenceList = ListSerializer(CareerChatDataReference.serializer())
    private val envelope =
        Regex("(?:\\r?\\n){0,2}(?:$MARKER\\s+)?$OPEN\\s*(.*?)\\s*$CLOSE", RegexOption.DOT_MATCHES_ALL)
    private val previewStart = Regex("(?:$MARKER|$OPEN|</?hermes-career-data-refs|<!--hermes-career-data-refs)")
    private val snippetField = Regex("\"(?:company_id|company_name|item_id)\"\\s*:")
    private val lineSeparator = Regex("(?:\\r?\\n){1,2}\\z")

    fun append(
        text: String,
        refs: List<CareerChatDataReference>,
    ): String {
        if (refs.isEmpty()) return text
        // Keep metadata inside the JSON envelope and out of the gateway's inline attachment syntax.
        val payload =
            json
                .encodeToString(refs.distinctBy { it.key })
                .replace("<", "\\u003c")
                .replace("@", "\\u0040")
        val separator = if (text.isEmpty()) "" else "\n\n"
        return "$text$separator$MARKER\n$OPEN\n$payload\n$INSTRUCTION\n$CLOSE"
    }

    fun project(text: String): DisplayedUserText {
        if (OPEN !in text || CLOSE !in text) return DisplayedUserText(text, emptyList())
        val refs = mutableListOf<CareerChatDataReference>()
        val visible =
            envelope
                .replace(text) { block ->
                    val payload = block.groupValues[1].removeSuffix(INSTRUCTION).trimEnd()
                    val decoded = runCatching { json.decodeFromString(referenceList, payload) }.getOrNull()
                    refs += decoded.orEmpty().filter { it.companyId.isNotBlank() && it.itemId.isNotBlank() }
                    ""
                }.trimLeadingEnvelopeSeparator(text)
        return DisplayedUserText(visible, emptyList(), refs.distinctBy { it.key })
    }

    private fun String.trimLeadingEnvelopeSeparator(original: String): String =
        if (original.startsWith(MARKER) || original.startsWith(OPEN)) trimStart('\r', '\n') else this

    fun previewText(text: String): String {
        val start = previewStart.find(text)?.range?.first ?: partialMarkerStart(text) ?: return text
        val head = text.substring(0, start)
        val boundary = lineSeparator.find(head)?.range?.first
        return if (boundary != null) head.substring(0, boundary) else head.trimEnd()
    }

    private fun partialMarkerStart(text: String): Int? =
        listOf(MARKER, OPEN).firstNotNullOfOrNull { marker ->
            // A truncated mobile display marker shares the initial "<!--hermes-" prefix.
            val distinctPrefixLength = marker.indexOf("career") + 1
            (marker.length - 1 downTo distinctPrefixLength).firstNotNullOfOrNull { length ->
                (text.length - length).takeIf { it >= 0 && text.endsWith(marker.take(length)) }
            }
        }

    fun searchSnippetText(text: String): String {
        if (!text.startsWith("...")) return text
        if (CLOSE in text) return text.substringAfter(CLOSE).trimStart()
        return if (snippetField.containsMatchIn(text) || INSTRUCTION in text) "" else text
    }
}
