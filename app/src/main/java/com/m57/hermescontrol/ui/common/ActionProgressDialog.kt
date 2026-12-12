package com.m57.hermescontrol.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.model.UpdateActiveWork
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing

/**
 * Reusable progress popup for backend actions tracked by
 * [ActionProgressController]: spinner while running, the live log tail
 * (monospace, auto-scrolled to the newest lines), then a success or failure
 * state with the exit code when the action finishes.
 *
 * Dismissing is always allowed and is cancel-safe — it stops tracking via
 * [ActionProgressController.dismiss]; the backend action keeps running.
 *
 * @param controller the tracker backing this dialog (e.g. owned by a
 *   ViewModel with `viewModelScope`).
 * @param title short human title for the action being tracked, e.g.
 *   "Software update".
 * @param onDismiss optional override; defaults to [ActionProgressController.dismiss].
 * @param onOpenSession opens a chat listed as active update work; defaults to
 *   the shared chat navigation and closes the dialog (the update keeps running).
 */
@Composable
fun ActionProgressDialog(
    controller: ActionProgressController,
    title: String,
    onDismiss: (() -> Unit)? = null,
    onOpenSession: ((UpdateActiveWork) -> Unit)? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (!state.visible) return

    val dismiss = onDismiss ?: controller::dismiss
    val openSession =
        onOpenSession ?: { work: UpdateActiveWork ->
            work.session_id?.let { NavigationController.openChatSession(it, profileName = work.profile) }
            dismiss()
        }
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                // Status row: spinner / success / failure + phase text
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    when (state.phase) {
                        ActionProgressPhase.STARTING,
                        ActionProgressPhase.RUNNING,
                        ActionProgressPhase.WAITING_FOR_IDLE,
                        ActionProgressPhase.CANCELLING,
                        -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        }

                        ActionProgressPhase.CONFIRMING -> {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = statusColors.warning,
                            )
                        }

                        ActionProgressPhase.SUCCEEDED -> {
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = statusColors.success,
                            )
                        }

                        ActionProgressPhase.CANCELLED,
                        ActionProgressPhase.UNKNOWN,
                        ActionProgressPhase.FAILED,
                        -> {
                            Icon(
                                Icons.Filled.Error,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = statusColors.error,
                            )
                        }
                    }
                    // Delegated property — capture locally so the smart cast works.
                    val exitCode = state.exitCode
                    Text(
                        text =
                            when (state.phase) {
                                ActionProgressPhase.STARTING -> {
                                    stringResource(R.string.action_progress_starting)
                                }

                                ActionProgressPhase.CONFIRMING -> {
                                    stringResource(R.string.update_active_work_title)
                                }

                                ActionProgressPhase.RUNNING -> {
                                    stringResource(R.string.action_progress_running)
                                }

                                ActionProgressPhase.WAITING_FOR_IDLE -> {
                                    stringResource(R.string.action_progress_waiting_for_idle)
                                }

                                ActionProgressPhase.CANCELLING -> {
                                    stringResource(R.string.action_progress_cancelling)
                                }

                                ActionProgressPhase.CANCELLED -> {
                                    stringResource(R.string.action_progress_cancelled)
                                }

                                ActionProgressPhase.UNKNOWN -> {
                                    stringResource(R.string.action_progress_unknown)
                                }

                                ActionProgressPhase.SUCCEEDED -> {
                                    stringResource(R.string.action_progress_succeeded)
                                }

                                ActionProgressPhase.FAILED -> {
                                    if (exitCode != null) {
                                        stringResource(R.string.action_progress_failed_exit, exitCode)
                                    } else {
                                        stringResource(R.string.action_progress_failed)
                                    }
                                }
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (state.phase == ActionProgressPhase.CONFIRMING) {
                    Text(
                        text = stringResource(R.string.update_active_work_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                // Work holding the update: preflight list, then the live drain list.
                if (state.activeWork.isNotEmpty() && !state.phase.isTerminal()) {
                    ActiveWorkList(state.activeWork, openSession)
                }

                // Live log tail (newest lines; backend returns the last `lines=N`)
                if (state.lines.isNotEmpty()) {
                    val scrollState = rememberScrollState()
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors =
                            CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(scrollState)
                                    .padding(spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            state.lines.takeLast(15).forEach { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    // Keep the newest lines in view as the tail grows.
                    LaunchedEffect(state.lines.size) {
                        scrollState.scrollTo(scrollState.maxValue)
                    }
                }

                state.error?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColors.error,
                    )
                }

                // Host-appended trailing block (e.g. update receipt summary),
                // shown after the log tail once the action has finished.
                if (state.trailingLines.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = spacing.sm),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        state.trailingLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (state.phase == ActionProgressPhase.CONFIRMING) {
                TextButton(onClick = controller::confirmUpdate, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.update_anyway))
                }
            } else {
                TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.action_done))
                }
            }
        },
        dismissButton = {
            when {
                state.phase == ActionProgressPhase.CONFIRMING -> {
                    TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }

                state.canCancel -> {
                    TextButton(onClick = controller::cancelUpdate, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.update_cancel_action), color = statusColors.error)
                    }
                }
            }
        },
    )
}

@Composable
private fun ActiveWorkList(
    work: List<UpdateActiveWork>,
    onOpenSession: (UpdateActiveWork) -> Unit,
) {
    val openChatLabel = stringResource(R.string.update_work_open_chat)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState()),
    ) {
        work.forEach { item ->
            val kindLabel = stringResource(item.kindLabelRes())
            val details =
                listOfNotNull(
                    kindLabel.takeIf { item.title != null },
                    item.current_tool?.takeIf { it.isNotBlank() },
                    item.elapsed_s?.let { stringResource(R.string.update_work_elapsed_min, (it / 60).toInt()) },
                    stringResource(R.string.update_work_waiting_for_user).takeIf { item.waiting_for_user == true },
                ).joinToString(" · ")
            val canOpen = !item.session_id.isNullOrBlank()
            ListItem(
                headlineContent = {
                    Text(
                        text = item.title?.takeIf { it.isNotBlank() } ?: kindLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                    )
                },
                supportingContent =
                    details.takeIf { it.isNotEmpty() }?.let {
                        { Text(it, style = MaterialTheme.typography.bodySmall) }
                    },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier =
                    if (canOpen) {
                        Modifier.clickable(onClickLabel = openChatLabel) { onOpenSession(item) }
                    } else {
                        Modifier
                    },
            )
        }
    }
}

private fun UpdateActiveWork.kindLabelRes(): Int =
    when (kind) {
        "chat", "managed" -> R.string.update_work_kind_chat
        "delegation" -> R.string.update_work_kind_delegation
        "process" -> R.string.update_work_kind_process
        "cron" -> R.string.update_work_kind_cron
        "side_agent" -> R.string.update_work_kind_side_agent
        else -> R.string.update_work_kind_other
    }
