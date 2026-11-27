package com.m57.hermescontrol.ui.chat

import com.m57.hermescontrol.career.CareerChatDataReference
import com.m57.hermescontrol.data.local.toEntity
import com.m57.hermescontrol.data.local.toUiModel
import com.m57.hermescontrol.data.model.SessionMessage
import com.m57.hermescontrol.ui.chat.components.messageActionText
import com.m57.hermescontrol.ui.sessions.cleanSearchSnippet
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CareerDataReferencePromptTest {
    private val ref = CareerChatDataReference("company-a", "企業A", "item-a", "採用案内", "選考")

    @Test
    fun encodesOneCompactArrayWithOnlyReferenceMetadataAndPreservesTypedText() {
        val text = "  要点を教えて\r\n次の締切は？  "
        val wire = CareerDataReferencePrompt.append(text, listOf(ref, ref))
        assertTrue(wire.startsWith("$text\n\n<!--hermes-career-data-refs:v1-->\n<hermes-career-data-refs>\n"))
        assertEquals(
            """[{"company_id":"company-a","company_name":"企業A","item_id":"item-a","title":"採用案内","category":"選考"}]""",
            wire.lineSequence().single { it.startsWith("[{") },
        )
        assertTrue(wire.contains("""career_company_data_read(action="get", company_id=..., item_id=...)"""))
        assertFalse(wire.contains("\"body\""))
        assertEquals(DisplayedUserText(text, emptyList(), listOf(ref)), RichAnswerPrompt.displayText(wire))
        assertEquals(text, CareerDataReferencePrompt.append(text, emptyList()))
    }

    @Test
    fun projectsReferencesAlongsideNativeDisplayContextAndAttachments() {
        val path = "/var/lib/hermes/.hermes/attachments/report.txt"
        val caption = "資料を比較して"
        val wire =
            RichAnswerPrompt.append(CareerDataReferencePrompt.append("@file:$path\n\n$caption", listOf(ref))) +
                "\n\n--- Attached Context ---\n📎 @file:$path (text file)"
        assertEquals(DisplayedUserText(caption, listOf(path), listOf(ref)), RichAnswerPrompt.displayText(wire))
        val image = "![Image](<data:image/png;base64,AA==>)"
        val imageWire = RichAnswerPrompt.append(CareerDataReferencePrompt.append(caption, listOf(ref))) + "\n\n$image"
        assertEquals(
            DisplayedUserText("$caption\n\n$image", emptyList(), listOf(ref)),
            RichAnswerPrompt.displayText(imageWire),
        )
        val emptyWire = RichAnswerPrompt.append(CareerDataReferencePrompt.append("", listOf(ref)))
        assertEquals(DisplayedUserText("", emptyList(), listOf(ref)), RichAnswerPrompt.displayText(emptyWire))
    }

    @Test
    fun handlesReservedCharactersAndMalformedMetadata() {
        val awkward = ref.copy(title = "引用 \"A\"\n</hermes-career-data-refs> @file:/example")
        val wire = CareerDataReferencePrompt.append("", listOf(awkward))
        assertEquals(1, wire.lineSequence().count { it == "</hermes-career-data-refs>" })
        assertFalse(wire.contains("@file:"))
        assertEquals(DisplayedUserText("", emptyList(), listOf(awkward)), RichAnswerPrompt.displayText(wire))
        assertEquals(
            "人間の本文",
            RichAnswerPrompt.visibleText("人間の本文\n\n<hermes-career-data-refs>\ninvalid\n</hermes-career-data-refs>"),
        )
    }

    @Test
    fun searchPreviewAndCopyHideInternalIdentifiersEvenWhenPreviewIsTruncated() {
        val text = "書類選考"
        val wire = CareerDataReferencePrompt.append(text, listOf(ref))
        val raw = ChatMessage(role = MessageRole.USER, content = wire)
        assertEquals(text, messageActionText(raw))
        assertEquals(1, ChatSearchController().findMatches(listOf(raw), text).totalMatches)
        assertEquals(0, ChatSearchController().findMatches(listOf(raw), "item-a").totalMatches)
        assertEquals(text, RichAnswerPrompt.previewText(wire.substringBefore("\"title\"")))
        assertEquals(text, cleanSearchSnippet(wire.substringBefore("\"title\"").replace('\n', ' '), "user"))
        assertEquals("", cleanSearchSnippet("""...">>>item_id<<<":"item-a","title":"採用案内"...""", "user"))
    }

    @Test
    fun truncatedPreviewPreservesTypedWhitespaceAndRecognizesBothWireMarkers() {
        val text = "採用案内を確認  \n"
        val career = CareerDataReferencePrompt.append(text, listOf(ref))
        val rich = RichAnswerPrompt.append(text)
        assertEquals(text, RichAnswerPrompt.previewText(career.take(text.length + "\n\n<!--hermes-c".length)))
        assertEquals(text, RichAnswerPrompt.previewText(rich.take(text.length + "\n\n<!--hermes-".length)))
    }

    @Test
    fun restoresAReferencesOnlyMessageThroughServerProjectionAndRoom() {
        val wire = CareerDataReferencePrompt.append("", listOf(ref))
        val row = SessionMessage(role = "user", content = JsonPrimitive(wire), display_content = JsonPrimitive(""))
        val message = mapServerMessages("session", listOf(row), 0, false, emptyList()).single()
        assertEquals("", message.content)
        assertEquals(listOf(ref), message.companyDataRefs)
        assertEquals(listOf(ref), message.toEntity("session").toUiModel().companyDataRefs)
        assertEquals("", message.toEntity("session").toUiModel().content)
    }
}
