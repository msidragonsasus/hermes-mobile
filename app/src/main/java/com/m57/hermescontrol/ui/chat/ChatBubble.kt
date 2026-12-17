package com.m57.hermescontrol.ui.chat

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.model.Attachment
import com.m57.hermescontrol.theme.HermesStatusColors
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.theme.onColorFor
import com.m57.hermescontrol.ui.chat.components.CollapsiblePromptBody
import com.m57.hermescontrol.ui.chat.components.CompanyDataReferenceChip
import com.m57.hermescontrol.ui.chat.components.MessageActionHost
import com.m57.hermescontrol.ui.chat.components.parseQuotedReply
import com.m57.hermescontrol.ui.chat.components.quotePreviewText
import com.m57.hermescontrol.util.BidiUtils
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class UserMessageDeliveryStatus {
    SENT,
    SENDING,
    DRAFT,
    UNKNOWN,
}

/**
 * The user-message bubble — the universal anchor in the full-bleed chat
 * renderer (issue #866). Agent prose renders full-bleed; user messages keep
 * this bubble so the conversation stays scannable.
 */
@Composable
fun ChatBubble(
    message: ChatMessage,
    searchQuery: String = "",
    isCurrentMatch: Boolean = false,
    onOpenAttachment: (Attachment) -> Unit = {},
    onSaveAttachment: (Attachment) -> Unit = {},
    savingAttachmentPath: String? = null,
    openingAttachmentPath: String? = null,
    canSaveAttachment: Boolean = true,
    onImageClick: (ImageViewerModel) -> Unit = {},
    modifier: Modifier = Modifier,
    showTimestamp: Boolean = true,
    personalStyle: Boolean = false,
    replyAuthor: String? = null,
    onOpenQuotedMessage: (() -> Unit)? = null,
    deliveryStatus: UserMessageDeliveryStatus = UserMessageDeliveryStatus.SENT,
    deliveryDraftId: String? = null,
    onCancelSend: (() -> Unit)? = null,
    onRetrySend: (() -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = true,
        enter = fadeIn() + expandVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        val statusColors = LocalHermesStatusColors.current
        val displayed = remember(message.content) { RichAnswerPrompt.displayText(message.content) }
        val content = displayed.text
        val companyDataRefs = message.companyDataRefs.ifEmpty { displayed.companyDataRefs }
        val reply =
            remember(content, personalStyle) { if (personalStyle) parseQuotedReply(content) else null }
        val body = reply?.body ?: content
        val highlightedText =
            remember(body, searchQuery, isCurrentMatch, statusColors) {
                if (searchQuery.isNotBlank()) {
                    buildHighlightedString(body, searchQuery, isCurrentMatch, statusColors)
                } else {
                    AnnotatedString(body)
                }
            }
        val quotedText =
            remember(reply, searchQuery, isCurrentMatch, statusColors) {
                reply?.let {
                    val text = quotePreviewText(it.quote)
                    if (searchQuery.isNotBlank()) {
                        buildHighlightedString(text, searchQuery, isCurrentMatch, statusColors)
                    } else {
                        AnnotatedString(text)
                    }
                }
            }
        val attachments = message.attachments.orEmpty()
        val hasInlineImages = attachments.any { it.isImage }
        val colors = MaterialTheme.colorScheme
        val isPendingDelivery = deliveryStatus != UserMessageDeliveryStatus.SENT
        val baseBubbleColor = if (personalStyle) colors.primary else colors.secondaryContainer
        val bubbleColor = if (isPendingDelivery) baseBubbleColor.copy(alpha = 0.14f) else baseBubbleColor
        val bubbleBorder =
            when (deliveryStatus) {
                UserMessageDeliveryStatus.SENT -> null
                UserMessageDeliveryStatus.UNKNOWN -> BorderStroke(1.dp, statusColors.warning.copy(alpha = 0.45f))
                else -> BorderStroke(1.dp, baseBubbleColor.copy(alpha = 0.30f))
            }
        val textColor =
            if (isPendingDelivery) {
                colors.onSurface.copy(alpha = 0.78f)
            } else if (personalStyle) {
                colors.onPrimary
            } else {
                colors.onSecondaryContainer
            }
        val selectionColor =
            remember(personalStyle, isPendingDelivery, bubbleColor, textColor, colors.inversePrimary) {
                val fill = bubbleColor.luminance()
                val accent = colors.inversePrimary.luminance()
                val contrast = (maxOf(fill, accent) + 0.05f) / (minOf(fill, accent) + 0.05f)
                // Prefer an accent that's visible past the rounded edge, with a fallback for shared palette roles.
                if (personalStyle && !isPendingDelivery && contrast >= 3f) colors.inversePrimary else textColor
            }
        val bodyStyle =
            if (personalStyle) {
                MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 26.sp)
            } else {
                MaterialTheme.typography.bodyLarge
            }
        val isRtl = remember(body) { BidiUtils.isRtlText(body) }
        val direction = if (isRtl) LayoutDirection.Rtl else LocalLayoutDirection.current
        BoxWithConstraints(
            modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            val maxBubbleWidth = maxWidth * if (personalStyle) 0.88f else 0.80f
            Column(
                modifier = Modifier.widthIn(max = maxBubbleWidth),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MessageActionHost(
                    message = message,
                    selectionColors =
                        TextSelectionColors(
                            handleColor = selectionColor,
                            backgroundColor = selectionColor.copy(alpha = 0.35f),
                        ),
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Column(
                            Modifier.testTag("chat_bubble_user"),
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(if (quotedText == null) 6.dp else 2.dp),
                        ) {
                            // One renderer preserves attachment order and the existing open/save contract.
                            val renderAttachments: @Composable (Color) -> Unit = { color ->
                                Column(
                                    modifier = if (isPendingDelivery) Modifier.alpha(0.72f) else Modifier,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    horizontalAlignment = Alignment.End,
                                ) {
                                    attachments.forEach { attachment ->
                                        InlineAttachment(
                                            attachment = attachment,
                                            textColor = color,
                                            onOpen = onOpenAttachment,
                                            onSave = onSaveAttachment,
                                            savingPath = savingAttachmentPath,
                                            openingPath = openingAttachmentPath,
                                            canSave = canSaveAttachment,
                                            onImageClick = onImageClick,
                                        )
                                    }
                                }
                            }
                            if (quotedText != null) {
                                val preview: @Composable () -> Unit = {
                                    SentReplyPreview(quotedText, replyAuthor, onOpenQuotedMessage)
                                }
                                if (body.isBlank()) preview() else DisableSelection(content = preview)
                            }
                            if (body.isNotBlank() || (!hasInlineImages && attachments.isNotEmpty())) {
                                Surface(
                                    shape =
                                        if (personalStyle) {
                                            RoundedCornerShape(26.dp)
                                        } else {
                                            RoundedCornerShape(
                                                topStart = 22.dp,
                                                topEnd = 22.dp,
                                                bottomStart = 22.dp,
                                                bottomEnd = 6.dp,
                                            )
                                        },
                                    color = bubbleColor,
                                    border = bubbleBorder,
                                    modifier = Modifier.testTag("chat_user_text_surface"),
                                ) {
                                    Column(
                                        Modifier.padding(
                                            horizontal = if (personalStyle) 20.dp else 16.dp,
                                            vertical = 10.dp,
                                        ),
                                    ) {
                                        if (body.isNotBlank()) {
                                            CollapsiblePromptBody(
                                                text = highlightedText,
                                                messageId = message.id,
                                                content = body,
                                                role = message.role,
                                                surfaceColor = bubbleColor,
                                                currentSearchMatch = searchQuery.isNotBlank() && isCurrentMatch,
                                                selectionEnabled = false,
                                                color = textColor,
                                                style =
                                                    bodyStyle.copy(
                                                        textDirection =
                                                            if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                                    ),
                                            )
                                        }
                                        if (!hasInlineImages && attachments.isNotEmpty()) {
                                            if (body.isNotBlank()) Spacer(Modifier.height(6.dp))
                                            renderAttachments(textColor)
                                        }
                                        if (!hasInlineImages && !message.isStreaming && !isPendingDelivery &&
                                            showTimestamp
                                        ) {
                                            UserMessageTimestamp(
                                                message,
                                                textColor.copy(alpha = 0.6f),
                                                Modifier.align(Alignment.End).padding(top = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (companyDataRefs.isNotEmpty()) {
                                FlowRow(
                                    modifier = if (isPendingDelivery) Modifier.alpha(0.72f) else Modifier,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    companyDataRefs.forEach { ref -> CompanyDataReferenceChip(ref) }
                                }
                                if (body.isBlank() && attachments.isEmpty() && !message.isStreaming &&
                                    !isPendingDelivery && showTimestamp
                                ) {
                                    UserMessageTimestamp(message, colors.onSurfaceVariant)
                                }
                            }
                            if (hasInlineImages) {
                                // Media sits directly on the page, with no tinted bubble or empty text row.
                                renderAttachments(MaterialTheme.colorScheme.onSurface)
                                if (!message.isStreaming && !isPendingDelivery && showTimestamp) {
                                    UserMessageTimestamp(message, MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                if (isPendingDelivery) {
                    UserMessageDeliveryRow(
                        deliveryStatus = deliveryStatus,
                        draftId = deliveryDraftId,
                        statusColors = statusColors,
                        onCancelSend = onCancelSend,
                        onRetrySend = onRetrySend,
                    )
                }
            }
        }
    }
}

@Composable
private fun UserMessageDeliveryRow(
    deliveryStatus: UserMessageDeliveryStatus,
    draftId: String?,
    statusColors: HermesStatusColors,
    onCancelSend: (() -> Unit)?,
    onRetrySend: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .padding(horizontal = 4.dp)
                .then(if (draftId != null) Modifier.testTag("chat_delivery_status_$draftId") else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (deliveryStatus) {
            UserMessageDeliveryStatus.SENDING -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.draft_inline_sending),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
                if (onCancelSend != null) {
                    TextButton(
                        onClick = onCancelSend,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 32.dp)
                                .then(if (draftId != null) Modifier.testTag("draft-cancel-$draftId") else Modifier),
                    ) {
                        Text(
                            text = stringResource(R.string.draft_inline_cancel),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }

            UserMessageDeliveryStatus.DRAFT -> {
                Text(
                    text = stringResource(R.string.draft_not_sent),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
                if (onRetrySend != null) {
                    TextButton(
                        onClick = onRetrySend,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 32.dp)
                                .then(if (draftId != null) Modifier.testTag("draft-retry-$draftId") else Modifier),
                    ) {
                        Text(
                            text = stringResource(R.string.draft_inline_retry),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                if (onCancelSend != null) {
                    TextButton(
                        onClick = onCancelSend,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 32.dp)
                                .then(if (draftId != null) Modifier.testTag("draft-cancel-$draftId") else Modifier),
                    ) {
                        Text(
                            text = stringResource(R.string.draft_inline_remove),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }

            UserMessageDeliveryStatus.UNKNOWN -> {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = statusColors.warning,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.draft_inline_unknown),
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColors.warning,
                )
                if (onCancelSend != null) {
                    TextButton(
                        onClick = onCancelSend,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 32.dp)
                                .then(if (draftId != null) Modifier.testTag("draft-cancel-$draftId") else Modifier),
                    ) {
                        Text(
                            text = stringResource(R.string.draft_inline_remove),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }

            UserMessageDeliveryStatus.SENT -> Unit
        }
    }
}

@Composable
private fun SentReplyPreview(
    quote: AnnotatedString,
    author: String?,
    onOpen: (() -> Unit)?,
) {
    val spacing = LocalSpacing.current
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.Reply,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = colors.onSurfaceVariant,
            )
            Text(
                text =
                    if (author == null) {
                        stringResource(R.string.chat_sent_reply)
                    } else {
                        stringResource(R.string.chat_sent_reply_author, author)
                    },
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val opening =
            if (onOpen == null) {
                Modifier
            } else {
                Modifier
                    .clip(
                        shape,
                    ).clickable(onClickLabel = stringResource(R.string.chat_reply_jump_to_source), onClick = onOpen)
            }
        Surface(
            modifier = opening.testTag("chat_sent_reply_quote"),
            shape = shape,
            color = colors.surfaceContainerHigh,
            contentColor = colors.onSurfaceVariant,
        ) {
            Text(
                text = quote,
                modifier = Modifier.padding(horizontal = spacing.md, vertical = spacing.sm),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UserMessageTimestamp(
    message: ChatMessage,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        formatTimestamp(message.timestamp, DateFormat.is24HourFormat(LocalContext.current)),
        modifier = modifier,
        color = color,
        style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
private fun SelfImprovementReviewCard(
    content: String,
    modifier: Modifier = Modifier,
) {
    val cleanText =
        content
            .removePrefix("💾")
            .replace(Regex("^\\s*Self-improvement review:\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
    val isSkill =
        cleanText.contains("skill", ignoreCase = true) ||
            cleanText.contains("SKILL.md", ignoreCase = true)
    val icon: ImageVector = if (isSkill) Icons.Filled.Build else Icons.Filled.Psychology
    val title =
        if (isSkill) {
            "Self-Improvement Review • Skill Patched"
        } else {
            "Self-Improvement Review • Memory Updated"
        }

    Card(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("self_improvement_review_card"),
        shape = RoundedCornerShape(10.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = cleanText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SystemBubble(
    message: ChatMessage,
    onRespondApproval: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    if (message.content.contains("Self-improvement review:", ignoreCase = true)) {
        SelfImprovementReviewCard(content = message.content, modifier = modifier)
        return
    }

    val approvalInfo = message.approvalInfo
    if (approvalInfo != null) {
        com.m57.hermescontrol.ui.attention.ApprovalRequestCard(
            info = approvalInfo,
            onRespond = { action -> onRespondApproval(message.id, action) },
            modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        return
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message.content,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
        )
    }
}

internal fun formatTimestamp(
    timestamp: Long,
    is24Hour: Boolean,
): String {
    val pattern = if (is24Hour) "HH:mm" else "h:mm a"
    return DateTimeFormatter
        .ofPattern(pattern)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(timestamp))
}

/**
 * Build an AnnotatedString with search matches highlighted.
 */
private fun buildHighlightedString(
    text: String,
    query: String,
    isCurrentMatch: Boolean = false,
    statusColors: HermesStatusColors,
): AnnotatedString {
    val (highlightColor, highlightText) =
        if (isCurrentMatch) {
            statusColors.warning to statusColors.onWarning
        } else {
            statusColors.warningContainer to onColorFor(statusColors.warningContainer)
        }
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val matchEnd = text.indexOf(query, i, ignoreCase = true)
            if (matchEnd == -1) {
                // No more matches — append the rest
                append(text.substring(i))
                i = text.length
            } else {
                // Append text before the match
                if (matchEnd > i) {
                    append(text.substring(i, matchEnd))
                }
                // Append the match highlighted
                withStyle(SpanStyle(background = highlightColor, color = highlightText)) {
                    append(text.substring(matchEnd, matchEnd + query.length))
                }
                i = matchEnd + query.length
            }
        }
    }
}

/**
 * Renders an attachment inline inside a chat bubble.
 * Images are displayed as thumbnails; other files show a compact card.
 */
@Composable
internal fun InlineAttachment(
    attachment: Attachment,
    textColor: Color,
    onOpen: (Attachment) -> Unit,
    onSave: (Attachment) -> Unit,
    savingPath: String?,
    openingPath: String?,
    canSave: Boolean,
    onImageClick: (ImageViewerModel) -> Unit,
) {
    val attachmentPath = attachment.gatewayUrl?.let(::gatewayPathFromUrl) ?: attachment.name
    val isSaving = savingPath != null && savingPath == attachmentPath
    val isOpening = openingPath != null && openingPath == attachmentPath
    val clickable = Modifier.clickable { onOpen(attachment) }
    if (attachment.isVideo) {
        var showVideoDialog by remember { mutableStateOf(false) }
        com.m57.hermescontrol.ui.chat.components.InlineVideoPlayer(
            videoUri = attachment.uri,
            onFullScreenClick = { showVideoDialog = true },
        )
        if (showVideoDialog) {
            com.m57.hermescontrol.ui.chat.components.VideoViewerDialog(
                videoUri = attachment.uri,
                onDismissRequest = { showVideoDialog = false },
            )
        }
    } else if (attachment.isImage) {
        // Image / GIF attachment — show thumbnail with GIF badge & tap-to-play animation.
        com.m57.hermescontrol.ui.chat.components.GifImageThumbnail(
            model = attachment.uri,
            contentDescription = attachment.name,
            isGif = attachment.isGif,
            onClick = {
                onImageClick(
                    ImageViewerModel(
                        model = attachment.uri,
                        name = attachment.name,
                        mimeType = if (attachment.isGif) "image/gif" else attachment.mimeType,
                    ),
                )
            },
        )
    } else {
        // Non-image file — native save picker on the trailing action.
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = textColor.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, textColor.copy(alpha = 0.16f)),
            modifier = clickable,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                        contentDescription = null,
                        modifier = Modifier.padding(9.dp).size(20.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = attachment.name,
                        color = textColor,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = attachment.formattedSize,
                        color = textColor.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (isOpening) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }
                if (attachment.gatewayUrl != null) {
                    IconButton(
                        onClick = { onSave(attachment) },
                        enabled = canSave,
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = stringResource(R.string.chat_save_attachment, attachment.name),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}
