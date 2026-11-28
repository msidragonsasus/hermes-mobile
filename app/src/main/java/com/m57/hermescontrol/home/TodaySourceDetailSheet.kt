package com.m57.hermescontrol.home

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.career.linkedMailBody
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.PrimaryPillButton
import com.m57.hermescontrol.ui.common.StatusBadge
import com.m57.hermescontrol.ui.common.StatusBadgeType
import kotlinx.coroutines.launch
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * What a mail or manaba row knows before its source loads. The sheet reads the live task by
 * [taskId] from the plan so its controls always act on the server's current state.
 */
internal data class TodaySourceTarget(
    val taskId: String,
    val title: String,
    val source: String,
    val deadline: String? = null,
    val reason: String? = null,
    val url: String? = null,
)

internal fun TodayTask.sourceTarget(): TodaySourceTarget =
    TodaySourceTarget(
        taskId = id,
        title = if (source == "gmail") mailCopy().title else title,
        source = source,
        deadline = deadline,
        reason = reason.takeIf { it.isNotBlank() },
        url = url.takeIf { it.isNotBlank() },
    )

/** Sources whose content the server can return through `todayTaskSource`. */
internal val TODAY_SOURCE_READABLE = setOf("gmail", "manaba", "today_home")

private fun TodayPlan.findTask(id: String): TodayTask? = (tasks + review_tasks + dismissed_tasks).firstOrNull { it.id == id }

/** Mail headers arrive as RFC 1123 text, manaba as ISO; both read as `今日 14:05`, never raw ISO. */
private fun todaySourceTime(value: String): String {
    val text = value.trim()
    val parsed =
        runCatching { OffsetDateTime.parse(text) }
            .recoverCatching { ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toOffsetDateTime() }
            .getOrNull()
    return parsed?.let { todayShortTime(it.toString()) } ?: text
}

private fun safeExternalUrl(value: String?): String? =
    value?.trim()?.takeIf { raw ->
        runCatching {
            val uri = URI(raw)
            uri.scheme == "https" && uri.host != null && uri.userInfo == null
        }.getOrDefault(false)
    }

/**
 * In-app reader for the mail or manaba assignment behind a Today task (user decision
 * 2026-11-28: a mail tap never leaves the app). The browser is only an explicit escape hatch.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TodaySourceDetailSheet(
    target: TodaySourceTarget,
    todayPlan: TodayPlanState,
    now: Instant,
    onAfterMutation: () -> Unit,
    onDismiss: () -> Unit,
) {
    val spacing = LocalSpacing.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val clipboard = LocalClipboard.current
    val uriHandler = LocalUriHandler.current
    val coroutine = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var reload by remember(target.taskId) { mutableIntStateOf(0) }
    var loading by remember(target.taskId) { mutableStateOf(true) }
    var source by remember(target.taskId) { mutableStateOf<TodayTaskSourceResponse?>(null) }
    var loadFailed by remember(target.taskId) { mutableStateOf(false) }
    var confirmation by remember(target.taskId) { mutableStateOf<Pair<String, TodayChange?>?>(null) }
    var copied by remember(target.taskId) { mutableStateOf(false) }

    LaunchedEffect(target.taskId, reload) {
        loading = true
        todayPlan
            .loadTaskSource(target.taskId, forceRefresh = reload > 0)
            .onSuccess {
                source = it
                loadFailed = false
            }.onFailure { loadFailed = true }
        loading = false
    }

    val task = todayPlan.plan?.findTask(target.taskId)
    val pending = task?.let { todayPlan.pending[it.id] }
    val failure = task?.let { todayPlan.failures[it.id] }
    val isManaba = (source?.source ?: target.source) == "manaba"
    val title =
        source?.subject?.takeIf { it.isNotBlank() }
            ?: source?.title?.takeIf { it.isNotBlank() }
            ?: target.title
    val body =
        source?.body?.takeIf { it.isNotBlank() }
            ?: source?.snippet?.takeIf { it.isNotBlank() }
            ?: target.reason.orEmpty()
    val excerpt = (source?.quote?.takeIf { it.isNotBlank() } ?: source?.reason?.takeIf { it.isNotBlank() })
    val externalUrl = safeExternalUrl(source?.url?.takeIf { it.isNotBlank() } ?: target.url)

    fun apply(change: TodayChange) {
        val current = task ?: return
        coroutine.launch {
            confirmation = null
            if (todayPlan.writeWithResult(current, change)) {
                onAfterMutation()
                confirmation =
                    when (change) {
                        TodayChange.Interest(false) -> "対象外にしました" to TodayChange.Interest(true)
                        TodayChange.Interest(true) -> "やることに追加しました" to null
                        TodayChange.Done(true) -> "完了にしました" to TodayChange.Done(false)
                        else -> "未完了に戻しました" to null
                    }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        modifier = Modifier.testTag("today_source_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = spacing.lg, end = spacing.lg, bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            StatusBadge(text = if (isManaba) "manaba" else "メール", status = StatusBadgeType.NEUTRAL)
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("today_source_title"))
            val facts =
                buildList {
                    source?.from?.takeIf { it.isNotBlank() }?.let { add("差出人" to it) }
                    source?.to?.takeIf { it.isNotBlank() }?.let { add("宛先" to it) }
                    source?.date?.takeIf { it.isNotBlank() }?.let { add((if (isManaba) "掲載" else "受信") to todaySourceTime(it)) }
                    (task?.deadline ?: target.deadline)?.let { todayDeadline(it) }?.let { add("期限" to it.label(now)) }
                }
            facts.forEach { (label, value) ->
                Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    Text(label, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 1.dp))
                    Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("today_source_loading"))
            excerpt?.takeIf { it != body }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.small)
                            .padding(horizontal = spacing.md, vertical = spacing.sm),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (loadFailed) {
                InlineNotice(
                    text =
                        if (body.isBlank()) {
                            "本文を読み込めませんでした。"
                        } else {
                            "本文を読み込めませんでした。保存済みの要約を表示しています。"
                        },
                    tone = NoticeTone.Warning,
                    actionLabel = "再読込",
                    onAction = { reload++ },
                )
            }
            if (body.isNotBlank()) {
                SelectionContainer(Modifier.testTag("today_source_body")) {
                    Text(linkedMailBody(body), style = MaterialTheme.typography.bodyLarge)
                }
            } else if (!loading && !loadFailed) {
                Text("本文はありません。", style = MaterialTheme.typography.bodyMedium, color = muted)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (pending != null) {
                Text("保存中…", style = MaterialTheme.typography.bodySmall, color = muted)
            }
            failure?.let {
                Row(
                    Modifier.fillMaxWidth().testTag("today_source_error"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    Icon(
                        Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        it.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    if (!it.unavailable) {
                        TextButton(onClick = { apply(it.change) }, enabled = pending == null) { Text("再試行") }
                    }
                }
            }
            confirmation?.let { (text, undo) ->
                InlineNotice(
                    text = text,
                    actionLabel = undo?.let { "元に戻す" },
                    onAction = undo?.let { change -> { apply(change) } },
                )
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                val idle = pending == null
                if (task != null) {
                    val dismissed = task.reviewReason() == "dismissed"
                    val actionable = task.actionability == TODAY_ACTIONABLE && !dismissed
                    when {
                        dismissed -> {
                            PrimaryPillButton(onClick = { apply(TodayChange.Interest(true)) }, enabled = idle) {
                                Text("やることに戻す")
                            }
                        }

                        actionable -> {
                            PrimaryPillButton(
                                onClick = { apply(TodayChange.Done(!task.done)) },
                                enabled = idle,
                                modifier = Modifier.testTag("today_source_done"),
                            ) { Text(if (task.done) "未完了に戻す" else "完了にする") }
                            TextButton(
                                onClick = { apply(TodayChange.Interest(false)) },
                                enabled = idle,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("today_source_dismiss"),
                            ) { Text("対象外") }
                        }

                        else -> {
                            if (task.canAdd(now)) {
                                PrimaryPillButton(
                                    onClick = { apply(TodayChange.Interest(true)) },
                                    enabled = idle,
                                    modifier = Modifier.testTag("today_source_add"),
                                ) { Text("やることに追加") }
                            }
                            TextButton(
                                onClick = { apply(TodayChange.Interest(false)) },
                                enabled = idle,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("today_source_dismiss"),
                            ) { Text("対象外") }
                        }
                    }
                }
                TextButton(
                    onClick = {
                        coroutine.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, "$title\n\n$body")))
                            copied = true
                        }
                    },
                    enabled = body.isNotBlank(),
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(if (copied) "コピーしました" else "本文をコピー") }
                if (externalUrl != null) {
                    TextButton(
                        onClick = { runCatching { uriHandler.openUri(externalUrl) } },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("today_source_external"),
                    ) { Text(if (isManaba) "Webで開く" else "Gmailで開く") }
                }
            }
        }
    }
}
