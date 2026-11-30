package com.m57.hermescontrol.ui.attention

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.R
import com.m57.hermescontrol.domain.hermes.AttentionItem
import com.m57.hermescontrol.domain.hermes.AttentionStatus
import com.m57.hermescontrol.domain.hermes.RequestRef
import com.m57.hermescontrol.navigation.AttentionDetailKey
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.chat.ApprovalInfo
import com.m57.hermescontrol.ui.chat.LocalNativeUiHost
import com.m57.hermescontrol.ui.common.PrimaryPillButton

@Composable
fun AttentionOpenButton(
    ref: RequestRef,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = { NavigationController.navigateTo(AttentionDetailKey(ref)) },
        modifier = modifier,
        shapes = ButtonDefaults.shapes(),
    ) {
        Text(stringResource(R.string.attention_open_details))
    }
}

@Composable
fun AttentionSummaryCard(
    item: AttentionItem,
    ready: Boolean,
) {
    val spacing = LocalSpacing.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(spacing.md), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            AttentionStatusLabel(item.status, ready)
            AttentionOpenButton(item.ref)
        }
    }
}

@Composable
fun AttentionStatusLabel(
    status: AttentionStatus,
    ready: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalHermesStatusColors.current
    val color =
        when (status) {
            AttentionStatus.CONFIRMED -> colors.success
            AttentionStatus.EXPIRED, AttentionStatus.UNKNOWN -> colors.warning
            else -> colors.info
        }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(LocalSpacing.current.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(
            stringResource(attentionStatusLabelRes(status, ready)),
            color = color,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

internal fun attentionStatusLabelRes(
    status: AttentionStatus,
    ready: Boolean,
): Int =
    when (status) {
        AttentionStatus.PENDING -> if (ready) R.string.attention_pending else R.string.attention_on_hold
        AttentionStatus.SUBMITTING -> R.string.attention_submitting
        AttentionStatus.CONFIRMED -> R.string.attention_confirmed
        AttentionStatus.EXPIRED -> R.string.attention_expired
        AttentionStatus.UNKNOWN -> R.string.attention_unknown_result
    }

/** True while a decision can still be made or is awaiting its acknowledgement. */
internal fun AttentionStatus.isOpenDecision(): Boolean =
    this == AttentionStatus.PENDING || this == AttentionStatus.SUBMITTING

/** The exact operation awaiting approval, shown verbatim in monospace. */
@Composable
internal fun ApprovalOperationBlock(
    text: String,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSpacing.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = spacing.sm, vertical = spacing.xs),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Chat-inline approval, decided in place: what is asked, why, the exact operation, two equal
 * buttons. A lost connection holds the card open instead of closing it; an ended request says so
 * and can be asked for again. Answered requests fold to one quiet line.
 */
@Composable
fun ApprovalRequestCard(
    info: ApprovalInfo,
    onRespond: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSpacing.current
    val operation = info.command?.takeIf { it.isNotBlank() }
    val description = info.description?.takeIf { it.isNotBlank() && it != operation }
    val openDetails = info.ref?.let { ref -> { NavigationController.navigateTo(AttentionDetailKey(ref)) } }
    val host = LocalNativeUiHost.current
    val summary = operation ?: description
    val ended = info.status == AttentionStatus.EXPIRED && info.ref != null && summary != null

    if (!info.status.isOpenDecision() && !info.held && !ended) {
        ClosedApprovalLine(info.status, info.decision, summary, openDetails, modifier)
        return
    }

    val scheme = MaterialTheme.colorScheme
    val canRespond = info.responseEnabled && info.status == AttentionStatus.PENDING
    Surface(
        modifier = modifier.fillMaxWidth().testTag("approval_request_card"),
        color = scheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(
                text =
                    stringResource(
                        if (ended) R.string.approval_ended_title else approvalHeadline(operation, description),
                    ),
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            description?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
            operation?.let { ExpandableOperation(it) }
            when {
                ended -> ApprovalNote(stringResource(R.string.approval_ended_note))
                info.status == AttentionStatus.SUBMITTING -> ApprovalNote(stringResource(R.string.attention_submitting))
                info.held || !info.responseEnabled -> ApprovalNote(stringResource(R.string.approval_held_note))
            }
            if (ended) {
                if (host != null) {
                    val retry = stringResource(R.string.approval_retry_message, summary.take(2000))
                    PrimaryPillButton(
                        onClick = { if (host.canSubmit) host.submit(retry) },
                        enabled = host.canSubmit,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("approval_card_retry"),
                    ) {
                        Text(stringResource(R.string.approval_retry))
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    FilledTonalButton(
                        onClick = { onRespond("deny") },
                        enabled = canRespond && info.offers("deny"),
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("approval_card_deny"),
                    ) {
                        Text(stringResource(R.string.attention_deny))
                    }
                    PrimaryPillButton(
                        onClick = { onRespond("once") },
                        enabled = canRespond && info.offers("once"),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("approval_card_once"),
                    ) {
                        Text(stringResource(R.string.attention_once))
                    }
                }
            }
            val offersAlways = !ended && info.choices?.contains("always") == true
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    if (offersAlways && openDetails != null) Arrangement.SpaceBetween else Arrangement.Center,
            ) {
                if (offersAlways) {
                    AlwaysAllowButton(
                        rules = info.patternKeys,
                        operation = summary,
                        enabled = canRespond,
                        onConfirm = { onRespond("always") },
                    )
                }
                if (openDetails != null) {
                    TextButton(
                        onClick = openDetails,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.onSurfaceVariant),
                    ) {
                        Text(stringResource(R.string.attention_details_short))
                    }
                }
            }
        }
    }
}

/** A lasting permission. Nothing is sent until the dialog has named what it will cover. */
@Composable
internal fun AlwaysAllowButton(
    rules: List<String>?,
    operation: String?,
    enabled: Boolean,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    TextButton(
        onClick = { confirming = true },
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 48.dp).testTag("approval_always"),
    ) {
        Text(stringResource(R.string.approval_always))
    }
    if (confirming) {
        val covered = rules?.filter(String::isNotBlank)?.distinct()?.takeIf { it.isNotEmpty() }
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.approval_always_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(LocalSpacing.current.sm),
                ) {
                    Text(stringResource(R.string.approval_always_body))
                    ApprovalOperationBlock(covered?.joinToString("\n") ?: operation.orEmpty())
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        onConfirm()
                    },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.testTag("approval_always_confirm"),
                ) {
                    Text(stringResource(R.string.approval_always))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/** Long commands start at six lines; the rest is one tap away, never cut for good. */
@Composable
private fun ExpandableOperation(text: String) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 6,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
            )
            if (overflows || expanded) {
                Text(
                    text = stringResource(if (expanded) R.string.approval_show_less else R.string.approval_show_all),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .padding(vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun ApprovalNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private fun ApprovalInfo.offers(choice: String): Boolean = choices?.let { choice in it } ?: true

@Composable
private fun ClosedApprovalLine(
    status: AttentionStatus,
    decision: String?,
    summary: String?,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val state =
        stringResource(
            when (status) {
                AttentionStatus.CONFIRMED -> {
                    when (decision) {
                        "once" -> R.string.approval_closed_allowed
                        "always" -> R.string.approval_closed_always
                        "deny" -> R.string.approval_closed_denied
                        else -> R.string.attention_closed_confirmed
                    }
                }

                AttentionStatus.EXPIRED -> {
                    R.string.attention_closed_expired
                }

                else -> {
                    R.string.attention_closed_unknown
                }
            },
        )
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
                .padding(vertical = LocalSpacing.current.xs)
                .testTag("approval_closed_line"),
        horizontalArrangement = Arrangement.spacedBy(LocalSpacing.current.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.attention_closed_label, state),
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
        summary?.let {
            Text(
                text = it,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } ?: Spacer(Modifier.weight(1f))
        if (onOpen != null) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.attention_open_details),
                tint = color,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
