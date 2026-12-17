package com.m57.hermescontrol.ui.chat.fullbleed

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.m57.hermescontrol.R
import com.m57.hermescontrol.botscreen.BotScreenOperationCard
import com.m57.hermescontrol.data.model.Attachment
import com.m57.hermescontrol.domain.hermes.DraftState
import com.m57.hermescontrol.theme.LocalChatFontScale
import com.m57.hermescontrol.ui.chat.CareerDataReferencePrompt
import com.m57.hermescontrol.ui.chat.ChatBubble
import com.m57.hermescontrol.ui.chat.ChatMessage
import com.m57.hermescontrol.ui.chat.ChatSearchState
import com.m57.hermescontrol.ui.chat.ChatUiState
import com.m57.hermescontrol.ui.chat.ChatViewModel
import com.m57.hermescontrol.ui.chat.ClarifyUi
import com.m57.hermescontrol.ui.chat.ImageViewerModel
import com.m57.hermescontrol.ui.chat.LocalNativeUiMessage
import com.m57.hermescontrol.ui.chat.MessageRole
import com.m57.hermescontrol.ui.chat.SPECIALIST_SETUP_REVIEW
import com.m57.hermescontrol.ui.chat.SpecialistChatState
import com.m57.hermescontrol.ui.chat.StreamingState
import com.m57.hermescontrol.ui.chat.UserMessageDeliveryStatus
import com.m57.hermescontrol.ui.chat.awaitsUserInput
import com.m57.hermescontrol.ui.chat.brainstorm.BrainstormCard
import com.m57.hermescontrol.ui.chat.components.ChatScrollController
import com.m57.hermescontrol.ui.chat.components.ClarifyBubble
import com.m57.hermescontrol.ui.chat.isApprovalTimelineRow
import com.m57.hermescontrol.ui.chat.isLivePreviewOf
import com.m57.hermescontrol.ui.chat.isSpecialistSetupText
import com.m57.hermescontrol.ui.common.EmptyState
import com.m57.hermescontrol.vault.VaultPromptCard
import com.m57.hermescontrol.vault.VaultPromptSheet
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.abs

private const val PENDING_CLARIFY_KEY = "clarify_bubble"
private const val SPECIALIST_SETTINGS_KEY = "specialist-settings"

@Composable
internal fun MainChatTimeline(
    state: ChatUiState,
    messages: List<ChatMessage>,
    agentDisplayName: String?,
    profileName: String,
    streaming: State<StreamingState>,
    headerHeight: Dp,
    scrollController: ChatScrollController,
    scrollPosition: MainChatScrollPosition,
    search: ChatSearchState,
    viewModel: ChatViewModel,
    onSaveAttachment: (Attachment) -> Unit,
    savingAttachmentPath: String?,
    onImageClick: (ImageViewerModel) -> Unit,
    specialistReview: (@Composable () -> Unit)? = null,
    specialistFooter: (@Composable () -> Unit)? = null,
    specialistCardsState: SpecialistChatState? = null,
    specialistWaiting: Boolean = false,
) {
    val listState = scrollPosition.listState
    val slot by remember(streaming) {
        derivedStateOf(structuralEqualityPolicy()) { streaming.value.streamingMessage?.mainChatStreamingSlot() }
    }
    val turnEnded by remember(streaming) {
        derivedStateOf { streaming.value.turnEnded }
    }
    val awaitingInput = state.awaitsUserInput()
    val activeLedger = state.responseLedger
    val historyAnswer =
        remember(messages, activeLedger.activeHistoryAnswerId) {
            messages.firstOrNull { it.id == activeLedger.activeHistoryAnswerId }
        }
    val showsLivePreview by remember(streaming, historyAnswer) {
        derivedStateOf(structuralEqualityPolicy()) {
            historyAnswer != null && streaming.value.streamingMessage?.isLivePreviewOf(historyAnswer) == true
        }
    }
    // A recovered ledger can keep an unfinished record; only live work shows the screen card.
    val showScreenOperation = !turnEnded && state.isConnected && (state.isAgentTyping || awaitingInput)
    val scope = viewModel.renderPlanningScope()
    val activeHasText =
        remember(messages, activeLedger) {
            val active = activeLedger.responses.singleOrNull { it.id == activeLedger.activeId }
            active != null &&
                messages.any {
                    it.role == MessageRole.ASSISTANT && it.isMainChatSearchable() && it.id in active.messageIds
                }
        }
    val hasPendingSendBubble = remember(messages) { messages.any { it.pendingDraftId != null } }
    val canWait =
        state.isAgentTyping && state.isConnected && !state.responseStatusUnknown && !awaitingInput && !activeHasText &&
            !hasPendingSendBubble
    val waiting by remember(streaming, canWait, specialistWaiting) {
        derivedStateOf(structuralEqualityPolicy()) {
            specialistWaiting || (canWait && !streaming.value.turnEnded && streaming.value.sealedOrphanIds.isEmpty())
        }
    }
    val activeMessageDraftIds = remember(messages) { messages.mapNotNull { it.pendingDraftId }.toSet() }
    val draftById = remember(state.outgoingDrafts) { state.outgoingDrafts.associateBy { it.id } }
    val pendingDraftRows =
        remember(state.outgoingDrafts, state.currentSessionId, activeMessageDraftIds) {
            state.outgoingDrafts
                .filter { it.id !in activeMessageDraftIds && it.savedSessionId == state.currentSessionId }
                .asReversed()
        }
    val rows =
        remember(
            scope,
            state.currentSessionId,
            messages,
            slot,
            activeLedger,
            awaitingInput,
            waiting,
            showsLivePreview,
            state.brainstormsById,
            showScreenOperation,
        ) {
            planMainChatTimeline(
                messages,
                slot,
                activeLedger,
                waiting,
                allowReplyActions = !awaitingInput,
                showsLivePreview = showsLivePreview,
                brainstormsById = state.brainstormsById,
                showScreenOperation = showScreenOperation,
            )
        }
    val clarify = state.clarifyRequest
    val pendingClarify =
        remember(clarify, messages) {
            clarify?.takeIf { it.ref == null && messages.none { message -> message.clarifyInfo == it } }
        }
    val quotedSources = remember(rows) { rows.resolveQuotedReplySources() }
    val messageCount = remember(rows, pendingDraftRows) {
        rows.count { it.message != null && !it.live } + pendingDraftRows.size
    }
    val hasSpecialistFooter = specialistFooter != null
    val vaultPrompt = state.vaultPrompt
    val vaultKey = vaultPrompt?.request?.id?.let { "vault-prompt:$it" }
    var vaultSheetOpen by remember(vaultPrompt?.scope, vaultPrompt?.request) { mutableStateOf(false) }
    val clarifyIndex = if (vaultKey == null) 0 else 1
    val specialistFooterIndex = clarifyIndex + (if (pendingClarify != null) 1 else 0)
    val pendingDraftStartIndex = specialistFooterIndex + (if (hasSpecialistFooter) 1 else 0)
    val leadingRows = pendingDraftStartIndex + pendingDraftRows.size
    val latestKey =
        when {
            vaultKey != null -> vaultKey
            pendingClarify != null -> PENDING_CLARIFY_KEY
            hasSpecialistFooter -> SPECIALIST_SETTINGS_KEY
            pendingDraftRows.isNotEmpty() -> "pending-draft-${pendingDraftRows.first().id}"
            else -> rows.firstOrNull()?.key
        }
    SideEffect {
        scrollPosition.onRowsChanged(latestKey, state.isLoading) { key ->
            when {
                key == vaultKey -> 0
                key == PENDING_CLARIFY_KEY && pendingClarify != null -> clarifyIndex
                key == SPECIALIST_SETTINGS_KEY && hasSpecialistFooter -> specialistFooterIndex
                key.startsWith("pending-draft-") -> {
                    val draftId = key.removePrefix("pending-draft-")
                    pendingDraftRows
                        .indexOfFirst { it.id == draftId }
                        .takeIf { it >= 0 }
                        ?.plus(pendingDraftStartIndex)
                }
                else -> rows.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.plus(leadingRows)
            }
        }
    }
    LaunchedEffect(scrollController, rows, pendingDraftRows, pendingClarify, specialistCardsState, vaultKey) {
        scrollController.onTailChanged(
            listOf(
                rows.firstOrNull()?.key,
                pendingDraftRows.firstOrNull()?.id,
                pendingClarify,
                specialistCardsState,
                vaultKey,
            ),
            messageCount,
        )
    }

    val topPadding = headerHeight + 8.dp
    val topPaddingPx = with(LocalDensity.current) { topPadding.roundToPx() }
    val matchId = search.currentMatchId
    val matchOffset = search.matchOffsets.getOrNull(search.currentIndex)
    val matchIndex = remember(rows, matchId) { matchId?.let { id -> rows.indexOfFirst { it.message?.id == id } } ?: -1 }
    // Scroll on match selection or when it first loads. Incoming rows can shift its index.
    LaunchedEffect(listState, matchId, matchOffset, search.query, search.isActive, topPaddingPx, matchIndex >= 0) {
        if (!search.isActive || matchOffset == null || matchId == null) return@LaunchedEffect
        val message = rows.getOrNull(matchIndex)?.message ?: return@LaunchedEffect
        scrollController.scrollToSearchMatch(
            matchIndex + leadingRows,
            matchOffset,
            message.content.length,
            obscuredTopPx = topPaddingPx,
        )
    }

    val density = LocalDensity.current
    val textScale = LocalChatFontScale.current
    val chatDensity = remember(density, textScale) { Density(density.density, density.fontScale * textScale) }
    val openingAttachmentPath = state.openingAttachmentPath
    val isLoadingOlder = state.isLoadingOlder
    val canPage by rememberUpdatedState(!state.isLoadingOlder && !state.isLoading)
    LaunchedEffect(listState, state.hasOlderMessages) {
        if (!state.hasOlderMessages) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val oldestVisible = layout.visibleItemsInfo.lastOrNull()
            if (canPage && layout.viewportSize.height > 0 && oldestVisible != null) {
                layout.totalItemsCount to (oldestVisible.index >= layout.totalItemsCount - 3)
            } else {
                null
            }
        }.filterNotNull()
            .distinctUntilChanged()
            .collect { (_, nearTop) ->
                if (nearTop && canPage) viewModel.loadOlderMessages()
            }
    }
    CompositionLocalProvider(LocalDensity provides chatDensity) {
        if (rows.isEmpty() && leadingRows == 0 && !state.isLoading && !state.hasOlderMessages) {
            Box(Modifier.fillMaxSize().padding(top = headerHeight), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = stringResource(R.string.chat_empty_title),
                    subtitle = stringResource(R.string.chat_empty_subtitle),
                )
            }
            return@CompositionLocalProvider
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().then(scrollPosition.touchObserver).testTag("main_chat_timeline"),
            reverseLayout = true,
            contentPadding = PaddingValues(top = topPadding, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        ) {
            if (vaultPrompt != null) {
                item(key = vaultKey) {
                    VaultPromptCard(
                        vaultPrompt,
                        onOpen = { vaultSheetOpen = true },
                        onDecline = { viewModel.respondToVaultPrompt(vaultPrompt, "") },
                    )
                }
            }
            if (pendingClarify != null) {
                item(key = PENDING_CLARIFY_KEY) { MainChatClarification(pendingClarify, viewModel) }
            }
            if (specialistFooter != null) {
                item(key = SPECIALIST_SETTINGS_KEY) { specialistFooter() }
            }
            items(pendingDraftRows, key = { "pending-draft-${it.id}" }, contentType = { "pending_draft" }) { draft ->
                val displayed = remember(draft.text) { CareerDataReferencePrompt.project(draft.text) }
                val draftMessage =
                    remember(draft.id, draft.text, draft.attachments, draft.createdAt) {
                        ChatMessage(
                            id = "pending-draft-${draft.id}",
                            role = MessageRole.USER,
                            content = displayed.text,
                            companyDataRefs = displayed.companyDataRefs,
                            timestamp = draft.createdAt,
                            attachments = draft.attachments.takeIf { it.isNotEmpty() },
                            pendingDraftId = draft.id,
                        )
                    }
                val deliveryStatus =
                    when {
                        draft.id in state.activeDraftIds || draft.state == DraftState.QUEUED ->
                            UserMessageDeliveryStatus.SENDING
                        draft.state == DraftState.UNKNOWN -> UserMessageDeliveryStatus.UNKNOWN
                        else -> UserMessageDeliveryStatus.DRAFT
                    }
                ChatBubble(
                    message = draftMessage,
                    onOpenAttachment = viewModel::openAttachment,
                    onSaveAttachment = onSaveAttachment,
                    savingAttachmentPath = savingAttachmentPath,
                    openingAttachmentPath = openingAttachmentPath,
                    canSaveAttachment = false,
                    onImageClick = onImageClick,
                    showTimestamp = false,
                    personalStyle = true,
                    deliveryStatus = deliveryStatus,
                    deliveryDraftId = draft.id,
                    onCancelSend = { viewModel.cancelOutgoingDraft(draft.id) },
                    onRetrySend =
                        if (deliveryStatus == UserMessageDeliveryStatus.DRAFT) {
                            { viewModel.queueDraft(draft.id) }
                        } else {
                            null
                        },
                )
            }
            items(rows, key = { it.key }, contentType = { it.message?.role }) { row ->
                val message =
                    if (row.live) {
                        streaming.value.streamingMessage?.takeIf { it.id == row.message?.id } ?: return@items
                    } else {
                        row.message
                    }
                val query =
                    if (message != null && search.isActive && message.id in search.matchedIds) search.query else ""
                val currentMatch = message != null && search.currentMatchId == message.id
                when {
                    row.screenOperation != null -> {
                        BotScreenOperationCard(profile = profileName, operation = row.screenOperation)
                    }

                    message == null -> {
                        MainChatWaitingBubble(listState)
                    }

                    message.id == SPECIALIST_SETUP_REVIEW -> {
                        specialistReview?.invoke()
                    }

                    message.clarifyInfo != null -> {
                        MainChatClarification(message.clarifyInfo, viewModel)
                    }

                    row.brainstorm != null -> {
                        BrainstormCard(snapshot = row.brainstorm, modifier = Modifier.padding(horizontal = 16.dp))
                    }

                    message.isApprovalTimelineRow() -> {
                        FullBleedSystemEvent(message, onRespondApproval = viewModel::respondToApproval)
                    }

                    message.role == MessageRole.USER -> {
                        val sourceIndex = quotedSources[row.key]
                        val replyAuthor =
                            when (sourceIndex?.let { rows[it].message?.role }) {
                                MessageRole.USER -> stringResource(R.string.chat_reply_self)
                                MessageRole.ASSISTANT -> agentDisplayName
                                else -> null
                            }
                        val pendingDraftId = message.pendingDraftId
                        val linkedDraft = pendingDraftId?.let { draftById[it] }
                        val deliveryStatus =
                            when {
                                pendingDraftId == null -> UserMessageDeliveryStatus.SENT
                                pendingDraftId in state.activeDraftIds -> UserMessageDeliveryStatus.SENDING
                                linkedDraft?.state == DraftState.QUEUED -> UserMessageDeliveryStatus.SENDING
                                linkedDraft?.state == DraftState.UNKNOWN -> UserMessageDeliveryStatus.UNKNOWN
                                linkedDraft?.state == DraftState.DRAFT -> UserMessageDeliveryStatus.DRAFT
                                else -> UserMessageDeliveryStatus.SENT
                            }
                        ChatBubble(
                            message = message,
                            searchQuery = query,
                            isCurrentMatch = currentMatch,
                            onOpenAttachment = viewModel::openAttachment,
                            onSaveAttachment = onSaveAttachment,
                            savingAttachmentPath = savingAttachmentPath,
                            openingAttachmentPath = openingAttachmentPath,
                            canSaveAttachment = savingAttachmentPath == null,
                            onImageClick = onImageClick,
                            showTimestamp = false,
                            personalStyle = true,
                            replyAuthor = replyAuthor,
                            onOpenQuotedMessage =
                                sourceIndex?.let { index ->
                                    { scrollController.scrollToItem(index + leadingRows, offset = 0) }
                                },
                            deliveryStatus = deliveryStatus,
                            deliveryDraftId = pendingDraftId,
                            onCancelSend =
                                if (deliveryStatus != UserMessageDeliveryStatus.SENT && pendingDraftId != null) {
                                    { viewModel.cancelOutgoingDraft(pendingDraftId) }
                                } else {
                                    null
                                },
                            onRetrySend =
                                if (deliveryStatus == UserMessageDeliveryStatus.DRAFT && pendingDraftId != null) {
                                    { viewModel.queueDraft(pendingDraftId) }
                                } else {
                                    null
                                },
                        )
                    }

                    else -> {
                        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                            CompositionLocalProvider(LocalNativeUiMessage provides row.nativeIdentity) {
                                FullBleedAgentMessage(
                                    message = message,
                                    actionMessage =
                                        if (row.live || message.isSpecialistSetupText()) {
                                            message
                                        } else {
                                            message.copy(
                                                content = row.reply?.text ?: message.content,
                                            )
                                        },
                                    showTurnHeader = false,
                                    isDarkTheme = false,
                                    searchQuery = query,
                                    isCurrentMatch = currentMatch,
                                    showReasoning = false,
                                    onOpenAttachment = viewModel::openAttachment,
                                    onSaveAttachment = onSaveAttachment,
                                    savingAttachmentPath = savingAttachmentPath,
                                    openingAttachmentPath = openingAttachmentPath,
                                    canSaveAttachment = savingAttachmentPath == null,
                                    onImageClick = onImageClick,
                                    modifier = Modifier.widthIn(max = maxWidth * 0.88f),
                                    showTimestamp = false,
                                    showFooter = false,
                                    allowInteractiveContent = !message.isSpecialistSetupText(),
                                    personalStyle = true,
                                )
                            }
                        }
                    }
                }
            }
            if (isLoadingOlder) {
                item(key = "loading-older") {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                    }
                }
            }
        }
        if (vaultPrompt != null && vaultSheetOpen) {
            VaultPromptSheet(
                vaultPrompt,
                onDismiss = { vaultSheetOpen = false },
                onRespond = { viewModel.respondToVaultPrompt(vaultPrompt, it) },
            )
        }
    }
}

@Composable
private fun MainChatClarification(
    request: ClarifyUi,
    viewModel: ChatViewModel,
) {
    ClarifyBubble(
        clarifyRequest = request,
        onRespondSingle = { viewModel.respondToClarify(request, it) },
        onRespondBatch = { viewModel.respondToClarifyBatch(request, it) },
        onDismiss = { viewModel.dismissClarify(request) },
    )
}

@Composable
private fun MainChatWaitingBubble(listState: LazyListState) {
    val visible by remember(listState) {
        derivedStateOf(structuralEqualityPolicy()) {
            val layout = listState.layoutInfo
            layout.visibleItemsInfo.any {
                it.key == MAIN_CHAT_WAITING_KEY &&
                    it.offset + it.size > layout.viewportStartOffset &&
                    it.offset < layout.viewportEndOffset - layout.afterContentPadding
            }
        }
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val position =
        if (visible && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
            rememberInfiniteTransition(label = "reply dots").animateFloat(
                initialValue = -1f,
                targetValue = 3f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Restart),
                label = "active dot",
            )
        } else {
            null
        }
    val label = stringResource(R.string.chat_waiting_for_reply)
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(
        Modifier
            .padding(start = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
            .size(width = 66.dp, height = 40.dp)
            .testTag(MAIN_CHAT_WAITING_KEY)
            .semantics { contentDescription = label },
    ) {
        for (index in 0..2) {
            val emphasis = position?.value?.let { (1f - abs(it - index)).coerceIn(0f, 1f) } ?: 0f
            drawCircle(
                color = dotColor.copy(alpha = 0.35f + 0.65f * emphasis),
                radius = 3.dp.toPx(),
                center = Offset(size.width / 2 + (index - 1) * 12.dp.toPx(), size.height / 2),
            )
        }
    }
}
