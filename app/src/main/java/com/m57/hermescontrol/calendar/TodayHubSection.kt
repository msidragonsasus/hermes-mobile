package com.m57.hermescontrol.calendar

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.career.CareerScreenKey
import com.m57.hermescontrol.home.HomeFoldRow
import com.m57.hermescontrol.home.ManabaLoginKey
import com.m57.hermescontrol.home.TodayChange
import com.m57.hermescontrol.home.TodayDeadline
import com.m57.hermescontrol.home.TodayPlan
import com.m57.hermescontrol.home.TodayPlanState
import com.m57.hermescontrol.home.TodayRowFailure
import com.m57.hermescontrol.home.TodaySourceDetailSheet
import com.m57.hermescontrol.home.TodaySourceTarget
import com.m57.hermescontrol.home.TodayTask
import com.m57.hermescontrol.home.canAdd
import com.m57.hermescontrol.home.groups
import com.m57.hermescontrol.home.mailCopy
import com.m57.hermescontrol.home.reviewReason
import com.m57.hermescontrol.home.sourceTarget
import com.m57.hermescontrol.home.todayCoverageLabel
import com.m57.hermescontrol.home.todayDeadline
import com.m57.hermescontrol.home.todayReviewLabel
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.CompactListRow
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SectionHeader
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val HUB_TITLE_NORM_RE = Regex("[\\s　・\\-_/()（）【】\\[\\]]+")
private val HUB_CLOCK_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.JAPAN)
private val TODAY_HOME_SOURCES = setOf("today_home", "manaba", "gmail")

internal data class MergedTodayHub(
    val schedule: List<CalendarEntry>,
    val tasks: List<TodayHubTask>,
    val overdue: List<TodayHubTask>,
    val done: List<TodayHubTask>,
    val openReview: List<TodayTask>,
    val totalReviewCount: Int,
)

private fun normalizeHubKey(text: String): String = HUB_TITLE_NORM_RE.replace(text.lowercase(Locale.ROOT), "").take(48)

private fun deadlineDayOf(raw: String?): String = raw?.trim()?.takeIf { it.length >= 10 }?.take(10).orEmpty()

private fun todayTaskDisplayTitle(task: TodayTask): String =
    if (task.source == "gmail") task.mailCopy().title else task.title.trim()

private fun todayTaskToHubTask(
    task: TodayTask,
    overdue: Boolean,
    calendarEntryId: String?,
): TodayHubTask {
    val src = task.source.ifBlank { "gmail" }
    val displayTitle = todayTaskDisplayTitle(task)
    val note =
        if (src == "gmail") {
            task.mailCopy().facts.firstOrNull() ?: task.reason.trim().ifBlank { null }
        } else {
            listOfNotNull(
                task.source_title.trim().takeIf { it.isNotBlank() && it != displayTitle },
                task.reason.trim().takeIf { it.isNotBlank() },
            ).joinToString(" · ").ifBlank { null }
        }
    return TodayHubTask(
        id = "today:${task.id}",
        rawId = task.id,
        title = displayTitle,
        source = src,
        sourceLabel = if (src == "manaba") "manaba" else "メール",
        deadline = task.deadline?.trim()?.ifBlank { null },
        priority = task.priority.coerceIn(1, 3),
        done = task.done,
        overdue = overdue,
        inCalendar = calendarEntryId != null,
        calendarEntryId = calendarEntryId,
        url = task.url.trim().ifBlank { null },
        note = note,
        canToggleDone = true,
        canDelete = false,
    )
}

private fun todayTaskDueTodayEntry(
    task: TodayTask,
    today: LocalDate,
): CalendarEntry? {
    val parsed = todayDeadline(task.deadline) ?: return null
    val (start, end) =
        when (parsed) {
            is TodayDeadline.Day -> {
                if (parsed.date != today) return null
                "${today}T23:00" to "${today}T23:59"
            }

            is TodayDeadline.At -> {
                val zdt = parsed.instant.atZone(CALENDAR_ZONE)
                if (zdt.toLocalDate() != today) return null
                val startStr = zdt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))
                val endZdt = zdt.plusMinutes(30)
                val endStr =
                    if (endZdt.toLocalDate() == today) {
                        endZdt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))
                    } else {
                        "${today}T23:59"
                    }
                startStr to endStr
            }

            TodayDeadline.Unknown -> return null
        }
    val title = todayTaskDisplayTitle(task)
    if (title.isBlank()) return null
    return CalendarEntry(
        id = "deadline:today:${task.id}",
        kind = "deadline",
        title = title,
        start = start,
        end = end,
        source = "today_home",
        sourceRef = "today_home:${task.id}",
        url = task.url.trim().ifBlank { null },
        note = task.reason.trim().ifBlank { null },
        completed = task.done,
        readonly = true,
    )
}

internal fun mergeTodayHubWithPlan(
    hub: TodayHubResponse,
    baseSchedule: List<CalendarEntry>,
    plan: TodayPlan?,
    now: Instant,
    today: LocalDate,
): MergedTodayHub {
    if (plan == null) {
        return MergedTodayHub(
            schedule = baseSchedule,
            tasks = hub.tasks,
            overdue = hub.overdue,
            done = hub.done,
            openReview = emptyList(),
            totalReviewCount = hub.reviewCount,
        )
    }

    val groups = plan.groups(now)
    val hubCalendarByRawId =
        buildMap {
            (hub.tasks + hub.overdue + hub.done).forEach { t ->
                if (t.source in TODAY_HOME_SOURCES && t.inCalendar && !t.calendarEntryId.isNullOrBlank()) {
                    put(t.rawId, t.calendarEntryId)
                }
            }
            baseSchedule.forEach { e ->
                val ref = e.sourceRef
                if (ref != null && ref.startsWith("today_home:")) {
                    put(ref.removePrefix("today_home:"), e.id)
                }
            }
        }

    // Keep manual + career tasks from hub; use live todayPlan as authoritative for manaba/gmail.
    val baseActive = hub.tasks.filterNot { it.source in TODAY_HOME_SOURCES }.toMutableList()
    val baseOverdue = hub.overdue.filterNot { it.source in TODAY_HOME_SOURCES }.toMutableList()
    val baseDone = hub.done.filterNot { it.source in TODAY_HOME_SOURCES }.toMutableList()

    val seen = HashSet<Pair<String, String>>()
    (baseActive + baseOverdue + baseDone).forEach { t ->
        val norm = normalizeHubKey(t.title)
        if (norm.isNotEmpty()) seen.add(norm to deadlineDayOf(t.deadline))
    }

    fun register(
        task: TodayTask,
        overdue: Boolean,
        target: MutableList<TodayHubTask>,
    ) {
        val converted = todayTaskToHubTask(task, overdue, hubCalendarByRawId[task.id])
        val fp = normalizeHubKey(converted.title) to deadlineDayOf(converted.deadline)
        if (fp.first.isNotEmpty() && !seen.add(fp)) return
        target.add(converted)
    }

    groups.today.forEach { register(it, overdue = false, target = baseActive) }
    groups.overdue.forEach { register(it, overdue = true, target = baseOverdue) }
    groups.done.forEach { register(it, overdue = false, target = baseDone) }

    baseActive.sortWith(compareBy<TodayHubTask>({ it.priority }, { deadlineDayOf(it.deadline).ifEmpty { "9999-12-31" } }, { it.id }))
    baseOverdue.sortWith(compareByDescending<TodayHubTask> { deadlineDayOf(it.deadline) }.thenBy { it.id })

    // Project today-due actionable mail/manaba tasks into today's schedule if not already synced.
    val schedule = baseSchedule.toMutableList()
    val scheduleRefs = baseSchedule.mapNotNull { it.sourceRef }.toMutableSet()
    val scheduleTitles = baseSchedule.map { normalizeHubKey(it.title) }.filter { it.isNotEmpty() }.toMutableSet()
    groups.today.forEach { task ->
        val ref = "today_home:${task.id}"
        if (ref in scheduleRefs) return@forEach
        val entry = todayTaskDueTodayEntry(task, today) ?: return@forEach
        val norm = normalizeHubKey(entry.title)
        if (norm.isNotEmpty() && norm in scheduleTitles) return@forEach
        schedule.add(entry)
        scheduleRefs.add(ref)
        if (norm.isNotEmpty()) scheduleTitles.add(norm)
    }
    schedule.sortWith(compareBy<CalendarEntry>({ it.start }, { it.id }))

    val openReview = groups.review.filter { it.canAdd(now) }
    return MergedTodayHub(
        schedule = schedule,
        tasks = baseActive,
        overdue = baseOverdue,
        done = baseDone,
        openReview = openReview,
        totalReviewCount = groups.review.size,
    )
}

/** A confirmed Today change, shown inline under the list with an exact undo where one exists. */
private data class HubConfirmation(
    val taskId: String,
    val message: String,
    val undo: TodayChange?,
)

private fun TodayPlan.taskById(id: String): TodayTask? = (tasks + review_tasks + dismissed_tasks).firstOrNull { it.id == id }

/**
 * Home's 「今日やること」 (user decision 2026-11-28, "ゴチャゴチャしてて訳分からん"): the month
 * calendar above it is the schedule, so this block lists work only. Mail and manaba rows open
 * the in-app reader; 追加 / 除外 report saving, failure and undo on the affected row.
 */
@Composable
internal fun TodayHubHomeBlock(
    hubSource: TodayHubSource,
    todayPlan: TodayPlanState,
    now: Instant,
    blockedByAuth: Boolean = false,
    offline: Boolean = false,
    onConfigureToday: () -> Unit = {},
    onTodayPlanMutated: () -> Unit = {},
    todayPlanFallback: @Composable () -> Unit,
) {
    val hub = hubSource.hub
    val spacing = LocalSpacing.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val coroutine = rememberCoroutineScope()
    val today = remember(now) { now.atZone(CALENDAR_ZONE).toLocalDate() }
    var showQuickAdd by remember { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    var showAllReview by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<HubConfirmation?>(null) }
    var sourceTarget by remember { mutableStateOf<TodaySourceTarget?>(null) }

    // Graceful fallback when connecting to an older server without /today-hub
    if (hub == null) {
        todayPlanFallback()
        return
    }

    val livePlan = if (todayPlan.settings?.enabled == false) null else todayPlan.plan
    val merged =
        remember(hub, hubSource.mergedSchedule, livePlan, now, today) {
            mergeTodayHubWithPlan(
                hub = hub,
                baseSchedule = hubSource.mergedSchedule,
                plan = livePlan,
                now = now,
                today = today,
            )
        }
    val groups = remember(livePlan, now) { livePlan?.groups(now) }
    val excluded = groups?.excluded.orEmpty()
    val closedReview = groups?.review.orEmpty().filterNot { it.canAdd(now) }

    /** The one write path for mail/manaba rows: saving state, row error, then inline undo. */
    fun write(
        task: TodayTask,
        change: TodayChange,
    ) {
        coroutine.launch {
            confirmation = null
            if (todayPlan.writeWithResult(task, change)) {
                onTodayPlanMutated()
                confirmation =
                    when (change) {
                        TodayChange.Interest(false) -> HubConfirmation(task.id, "対象外にしました", TodayChange.Interest(true))
                        TodayChange.Interest(true) -> HubConfirmation(task.id, "やることに追加しました", TodayChange.Interest(false))
                        TodayChange.Done(true) -> HubConfirmation(task.id, "完了にしました", TodayChange.Done(false))
                        else -> null
                    }
            }
        }
    }

    fun openSource(task: TodayHubTask) {
        sourceTarget =
            livePlan?.taskById(task.rawId)?.sourceTarget()
                ?: TodaySourceTarget(task.rawId, task.title, task.source, task.deadline, task.note, task.url)
    }

    val running = todayPlan.plan?.state == "running"
    val autoCheckEnabled = todayPlan.settings?.enabled != false
    val canRefresh = todayPlan.settings?.enabled == true && !todayPlan.busy && !blockedByAuth && !offline && !running

    Column(modifier = Modifier.fillMaxWidth().testTag("today_hub_root")) {
        SectionHeader(
            title = "今日やること",
            contentPadding = PaddingValues(top = spacing.lg, bottom = spacing.xs),
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (autoCheckEnabled) {
                        IconButton(
                            onClick = {
                                coroutine.launch {
                                    todayPlan.refresh()
                                    onTodayPlanMutated()
                                }
                            },
                            enabled = canRefresh,
                            modifier = Modifier.testTag("today_hub_refresh_mail"),
                        ) {
                            Icon(
                                Icons.Outlined.Refresh,
                                contentDescription = "メール・課題を今すぐ確認",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    TextButton(
                        onClick = { showQuickAdd = true },
                        modifier = Modifier.testTag("today_hub_add_todo"),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("追加")
                    }
                }
            },
        )

        // One quiet status line: progress while checking, otherwise the last check time.
        if (running) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = spacing.xs))
            Text("メール・課題を確認しています…", style = MaterialTheme.typography.bodySmall, color = muted)
        } else if (autoCheckEnabled) {
            val checkedAtRaw = todayPlan.plan?.checked_at?.takeIf { it.isNotBlank() } ?: hub.todayPlanMeta.checkedAt
            Text(
                text =
                    formatCheckedAtJa(checkedAtRaw, today)?.let { "メール・課題 最終確認 $it" }
                        ?: "メール・課題 まだ確認していません",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "メール・manaba の自動確認は未設定です",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onConfigureToday) { Text("設定") }
            }
        }

        // At most one notice: a source that needs the user, with the action that fixes it.
        val attention =
            todayPlan.plan?.coverage.orEmpty().filter {
                it.state in setOf("auth_required", "setup_required", "failed")
            }
        val manabaLogin = attention.firstOrNull { it.id == "manaba" && it.state in setOf("auth_required", "setup_required") }
        if (autoCheckEnabled && attention.isNotEmpty()) {
            Spacer(Modifier.height(spacing.xs))
            if (manabaLogin != null && todayPlan.signingInToManaba) {
                Text("manaba に自動ログインしています…", style = MaterialTheme.typography.bodySmall, color = muted)
            } else if (manabaLogin != null) {
                InlineNotice(
                    text = "manaba：${todayCoverageLabel(manabaLogin.state)}",
                    tone = NoticeTone.Warning,
                    actionLabel = "ログイン",
                    onAction = { NavigationController.navigateTo(ManabaLoginKey(todayPlan.settings?.manaba_url)) },
                    modifier = Modifier.testTag("today_hub_manaba_login"),
                )
            } else {
                InlineNotice(
                    text = attention.joinToString(" · ") { "${it.label}：${todayCoverageLabel(it.state)}" },
                    tone = NoticeTone.Warning,
                    actionLabel = "詳細",
                    onAction = { showDetails = true },
                )
            }
        }

        actionError?.let { msg ->
            Spacer(Modifier.height(spacing.xs))
            InlineNotice(text = msg, tone = NoticeTone.Error, actionLabel = "閉じる", onAction = { actionError = null })
        }

        val toggleTask: (TodayHubTask, Boolean) -> Unit = { task, done ->
            if (task.source == "manual") {
                coroutine.launch {
                    actionError = null
                    hubSource.toggleTodoDone(task.rawId, done).onFailure { actionError = calendarErrorMessage(it) }
                }
            } else if (task.source in TODAY_HOME_SOURCES) {
                val target = livePlan?.taskById(task.rawId)
                if (target == null) {
                    actionError = "最新の一覧を読み込んでから、もう一度お試しください。"
                } else {
                    write(target, TodayChange.Done(done))
                }
            }
        }

        @Composable
        fun taskRow(task: TodayHubTask) {
            val planTask = if (task.source in TODAY_HOME_SOURCES) livePlan?.taskById(task.rawId) else null
            TodayHubTaskRow(
                task = task,
                busy = hubSource.saving || task.rawId in todayPlan.pending,
                pendingText = todayPlan.pending[task.rawId]?.let(::hubPendingText),
                failure = planTask?.let { todayPlan.failures[it.id] },
                onToggleDone = { toggleTask(task, !task.done) },
                onDelete =
                    if (task.canDelete) {
                        {
                            coroutine.launch {
                                actionError = null
                                hubSource.deleteTodo(task.rawId).onFailure { actionError = calendarErrorMessage(it) }
                            }
                        }
                    } else {
                        null
                    },
                onDismiss = planTask?.takeIf { !task.done }?.let { { write(it, TodayChange.Interest(false)) } },
                onRetry = planTask?.let { t -> { todayPlan.failures[t.id]?.let { write(t, it.change) } } },
                onOpen =
                    when {
                        task.source in TODAY_HOME_SOURCES -> ({ openSource(task) })
                        task.source == "career" -> ({ NavigationController.navigateTo(CareerScreenKey) })
                        task.source == "manual" && task.canToggleDone -> ({ toggleTask(task, !task.done) })
                        else -> null
                    },
            )
        }

        if (merged.overdue.isNotEmpty()) {
            Text(
                text = "期限超過（${merged.overdue.size}件）",
                style = MaterialTheme.typography.labelMedium,
                color = LocalHermesStatusColors.current.error,
                modifier = Modifier.padding(top = spacing.sm, bottom = 2.dp),
            )
            merged.overdue.forEach { taskRow(it) }
        }

        if (merged.tasks.isEmpty() && merged.overdue.isEmpty()) {
            Text(
                text =
                    when {
                        merged.openReview.isNotEmpty() -> "確定したやることはありません。下の候補から必要なものを追加できます。"
                        merged.done.isNotEmpty() -> "今日のやることはすべて完了しました"
                        else -> "今日やることはまだありません"
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = muted,
                modifier = Modifier.padding(vertical = spacing.sm),
            )
        } else {
            merged.tasks.forEach { taskRow(it) }
        }

        // Mail and manaba candidates: never counted as today's work until the user adds them.
        if (merged.openReview.isNotEmpty()) {
            Text(
                text = "メール・課題から検出（要確認 ${merged.openReview.size}件）",
                style = MaterialTheme.typography.labelMedium,
                color = muted,
                modifier = Modifier.padding(top = spacing.lg, bottom = 2.dp).testTag("today_hub_review_heading"),
            )
            val visibleReview = if (showAllReview) merged.openReview else merged.openReview.take(5)
            visibleReview.forEach { candidate ->
                TodayHubReviewRow(
                    task = candidate,
                    pending = todayPlan.pending[candidate.id],
                    failure = todayPlan.failures[candidate.id],
                    canAdd = candidate.canAdd(now),
                    onOpen = { sourceTarget = candidate.sourceTarget() },
                    onAdd = { write(candidate, TodayChange.Interest(true)) },
                    onDismiss = { write(candidate, TodayChange.Interest(false)) },
                    onRetry = { todayPlan.failures[candidate.id]?.let { write(candidate, it.change) } },
                )
            }
            val restReview = merged.openReview.size - 5
            if (restReview > 0) {
                HomeFoldRow(
                    label = if (showAllReview) "候補を折りたたむ" else "残り${restReview}件の候補を表示",
                    expanded = showAllReview,
                    onToggle = { showAllReview = !showAllReview },
                )
            }
        }

        confirmation?.let { done ->
            Spacer(Modifier.height(spacing.xs))
            val undoTarget = done.undo?.let { livePlan?.taskById(done.taskId) }
            InlineNotice(
                text = done.message,
                actionLabel = if (undoTarget != null) "元に戻す" else "閉じる",
                onAction = {
                    val change = done.undo
                    if (undoTarget != null && change != null) {
                        write(undoTarget, change)
                    } else {
                        confirmation = null
                    }
                },
                modifier = Modifier.testTag("today_hub_confirmation"),
            )
        }

        if (merged.done.isNotEmpty()) {
            HomeFoldRow(
                label = "完了済み（${merged.done.size}件）",
                expanded = showDone,
                onToggle = { showDone = !showDone },
                modifier = Modifier.padding(top = spacing.xs).testTag("today_hub_done_toggle"),
            )
            if (showDone) merged.done.forEach { taskRow(it) }
        }

        // Only what is not shown above: excluded and closed items, plus sources that need attention.
        val coverage = todayPlan.plan?.coverage.orEmpty().filter { it.state !in setOf("updated", "checked") }
        val detailsCount = excluded.size + closedReview.size
        if (detailsCount > 0 || coverage.isNotEmpty()) {
            HomeFoldRow(
                label = if (detailsCount > 0) "詳細・対象外（${detailsCount}件）" else "詳細・確認状況",
                expanded = showDetails,
                onToggle = { showDetails = !showDetails },
                modifier = Modifier.testTag("today_hub_ai_toggle"),
            )
            if (showDetails) {
                coverage.forEach { item ->
                    CompactListRow(
                        trailing =
                            if (item.id == "manaba" && item.state in setOf("auth_required", "setup_required")) {
                                {
                                    TextButton(
                                        onClick = {
                                            NavigationController.navigateTo(ManabaLoginKey(todayPlan.settings?.manaba_url))
                                        },
                                    ) { Text("ログイン") }
                                }
                            } else {
                                null
                            },
                    ) {
                        Text(item.label, style = MaterialTheme.typography.bodyMedium)
                        Text(todayCoverageLabel(item.state), style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
                (closedReview + excluded).forEach { task ->
                    val isExcluded = task in excluded
                    TodayHubReviewRow(
                        task = task,
                        pending = todayPlan.pending[task.id],
                        failure = todayPlan.failures[task.id],
                        canAdd = isExcluded && task.canAdd(now),
                        addLabel = "戻す",
                        showDismiss = !isExcluded,
                        onOpen = { sourceTarget = task.sourceTarget() },
                        onAdd = { write(task, TodayChange.Interest(true)) },
                        onDismiss = { write(task, TodayChange.Interest(false)) },
                        onRetry = { todayPlan.failures[task.id]?.let { write(task, it.change) } },
                    )
                }
            }
        }
    }

    if (showQuickAdd) {
        QuickTodoSheet(
            today = today,
            saving = hubSource.saving,
            onCreate = hubSource::addTodo,
            onDismiss = { showQuickAdd = false },
        )
    }
    sourceTarget?.let { target ->
        TodaySourceDetailSheet(
            target = target,
            todayPlan = todayPlan,
            now = now,
            onAfterMutation = onTodayPlanMutated,
            onDismiss = { sourceTarget = null },
        )
    }
}

private fun hubPendingText(change: TodayChange): String =
    when (change) {
        is TodayChange.Done -> "保存中…"
        TodayChange.Interest(true) -> "追加しています…"
        else -> "対象外にしています…"
    }

/**
 * Text opens the reader; 追加 and 除外 are separate 48dp targets outside that click area, so a
 * tap on a button is never taken by the row (the 2026-11-28 「除外ボタンは死んでいる」 report).
 */
@Composable
private fun TodayHubReviewRow(
    task: TodayTask,
    pending: TodayChange?,
    failure: TodayRowFailure?,
    canAdd: Boolean,
    onOpen: () -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    addLabel: String = "追加",
    showDismiss: Boolean = true,
) {
    val title = remember(task) { todayTaskDisplayTitle(task) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val idle = pending == null
    val metaParts =
        buildList {
            add(if (task.source == "manaba") "manaba" else "メール")
            formatHubDeadlineJa(task.deadline)?.let(::add)
            todayReviewLabel(task.reviewReason()).takeIf { it.isNotBlank() && it != "要確認" }?.let(::add)
            pending?.let { add(hubPendingText(it)) }
        }.joinToString(" · ")
    HubActionRow(
        onOpen = onOpen,
        openLabel = "内容を見る",
        failure = failure,
        onRetry = onRetry,
        retryEnabled = idle,
        trailing = {
            if (canAdd) {
                TextButton(
                    onClick = onAdd,
                    enabled = idle,
                    modifier = Modifier.testTag("today_hub_review_add_${task.id}"),
                ) { Text(addLabel) }
            }
            if (showDismiss) {
                TextButton(
                    onClick = onDismiss,
                    enabled = idle,
                    modifier = Modifier.testTag("today_hub_review_dismiss_${task.id}"),
                ) { Text("除外") }
            }
        },
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (idle) MaterialTheme.colorScheme.onSurface else muted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(text = metaParts, style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

/**
 * A flat row whose click area is only the text column, with trailing actions and the row's own
 * failure line. Shared by Today candidates and tasks so both report writes the same way.
 */
@Composable
private fun HubActionRow(
    onOpen: (() -> Unit)?,
    openLabel: String,
    failure: TodayRowFailure?,
    onRetry: (() -> Unit)?,
    retryEnabled: Boolean,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            leading?.invoke(this)
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .then(if (onOpen != null) Modifier.clickable(onClickLabel = openLabel, onClick = onOpen) else Modifier)
                        .padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                content = content,
            )
            trailing()
        }
        failure?.let {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = LocalHermesStatusColors.current.error,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    it.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalHermesStatusColors.current.error,
                    modifier = Modifier.weight(1f),
                )
                if (!it.unavailable && onRetry != null) {
                    TextButton(onClick = onRetry, enabled = retryEnabled) { Text("再試行") }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun formatCheckedAtJa(
    raw: String?,
    today: LocalDate,
): String? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val zdt =
        runCatching { OffsetDateTime.parse(clean).atZoneSameInstant(CALENDAR_ZONE) }.getOrNull()
            ?: return null
    val timePart = zdt.format(HUB_CLOCK_FMT)
    return when (zdt.toLocalDate()) {
        today -> timePart
        today.minusDays(1) -> "昨日 $timePart"
        else -> "${zdt.monthValue}/${zdt.dayOfMonth} $timePart"
    }
}

@Composable
private fun TodayHubTaskRow(
    task: TodayHubTask,
    busy: Boolean,
    pendingText: String?,
    failure: TodayRowFailure?,
    onToggleDone: () -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onOpen: (() -> Unit)?,
) {
    val statusColors = LocalHermesStatusColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val metaParts =
        buildList {
            if (task.sourceLabel.isNotBlank()) add(task.sourceLabel)
            if (!task.companyName.isNullOrBlank()) add(task.companyName)
            formatHubDeadlineJa(task.deadline)?.let(::add)
            if (task.priority == 1 && !task.done && !task.overdue) add("重要")
            pendingText?.let(::add)
        }.joinToString(" · ")

    HubActionRow(
        onOpen = onOpen,
        openLabel = if (task.source in TODAY_HOME_SOURCES) "内容を見る" else "開く",
        failure = failure,
        onRetry = onRetry,
        retryEnabled = !busy,
        leading = {
            if (task.canToggleDone) {
                Checkbox(
                    checked = task.done,
                    onCheckedChange = { onToggleDone() },
                    enabled = !busy,
                    modifier =
                        Modifier.semantics {
                            contentDescription = (if (task.done) "未完了に戻す：" else "完了にする：") + task.title
                        },
                )
            } else {
                Icon(
                    imageVector =
                        when {
                            task.done -> Icons.Outlined.TaskAlt
                            task.overdue -> Icons.Outlined.Flag
                            else -> Icons.Outlined.Schedule
                        },
                    contentDescription = null,
                    modifier = Modifier.padding(horizontal = 14.dp).size(20.dp),
                    tint =
                        when {
                            task.overdue -> statusColors.error
                            task.priority == 1 -> MaterialTheme.colorScheme.primary
                            else -> muted
                        },
                )
            }
        },
        trailing = {
            if (onDelete != null) {
                IconButton(onClick = onDelete, enabled = !busy) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = "削除：${task.title}",
                        modifier = Modifier.size(20.dp),
                        tint = muted,
                    )
                }
            } else if (onDismiss != null) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.testTag("today_hub_task_dismiss_${task.rawId}"),
                ) { Text("対象外") }
            }
        },
    ) {
        Text(
            text = task.title,
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (task.done) TextDecoration.LineThrough else TextDecoration.None,
            color = if (task.done) muted else MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts,
                style = MaterialTheme.typography.bodySmall,
                color = if (task.overdue && !task.done) statusColors.error else muted,
            )
        }
        task.note?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatHubDeadlineJa(raw: String?): String? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val datePart = clean.take(10)
    val parsed = runCatching { LocalDate.parse(datePart) }.getOrNull() ?: return clean
    val today = currentJstDate()
    val dayStr =
        when (parsed) {
            today -> "今日"
            today.plusDays(1) -> "明日"
            today.minusDays(1) -> "昨日"
            else -> "${parsed.monthValue}/${parsed.dayOfMonth}"
        }
    val timePart =
        if (clean.length >= 16 && (clean[10] == 'T' || clean[10] == ' ')) {
            clean.substring(11, 16).takeIf { it != "23:59" && it != "00:00" }
        } else {
            null
        }
    return if (timePart != null) "$dayStr $timePart" else dayStr
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun QuickTodoSheet(
    today: LocalDate,
    saving: Boolean,
    onCreate: suspend (TodoCreateRequest) -> Result<ManualTodo>,
    onDismiss: () -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var dueDate by rememberSaveable { mutableStateOf<String?>(today.toString()) }
    var priority by rememberSaveable { mutableIntStateOf(2) }
    var addToCalendar by rememberSaveable { mutableStateOf(true) }
    var note by rememberSaveable { mutableStateOf("") }
    var showDatePicker by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }

    val coroutine = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val spacing = LocalSpacing.current

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = sheetState,
        // One inset owner: the column below pads for the navigation bar and IME exactly once.
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        modifier = Modifier.testTag("quick_todo_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = spacing.lg)
                    .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            Text(text = "やることを追加", style = MaterialTheme.typography.titleLarge)

            HermesTextField(
                value = title,
                onValueChange = {
                    title = it
                    submitError = null
                },
                label = { Text("やること") },
                placeholder = { Text("例: 課題レポートを提出する") },
                singleLine = true,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().testTag("quick_todo_title"),
            )

            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(
                    text = "期限",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    val todayStr = today.toString()
                    val tomorrowStr = today.plusDays(1).toString()
                    FilterChip(
                        selected = dueDate == todayStr,
                        onClick = { dueDate = todayStr },
                        label = { Text("今日") },
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = dueDate == tomorrowStr,
                        onClick = { dueDate = tomorrowStr },
                        label = { Text("明日") },
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = dueDate == null,
                        onClick = {
                            dueDate = null
                            addToCalendar = false
                        },
                        label = { Text("期限なし") },
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = dueDate != null && dueDate != todayStr && dueDate != tomorrowStr,
                        onClick = { showDatePicker = true },
                        label = {
                            val customLabel =
                                dueDate?.takeIf { it != todayStr && it != tomorrowStr }
                                    ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                                    ?.let { "${it.monthValue}/${it.dayOfMonth}" }
                                    ?: "日付指定"
                            Text(customLabel)
                        },
                        enabled = !saving,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(
                    text = "優先度",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    FilterChip(
                        selected = priority == 1,
                        onClick = { priority = 1 },
                        label = { Text("高（重要）") },
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = priority == 2,
                        onClick = { priority = 2 },
                        label = { Text("通常") },
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = priority == 3,
                        onClick = { priority = 3 },
                        label = { Text("低") },
                        enabled = !saving,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = addToCalendar && dueDate != null,
                    onCheckedChange = { addToCalendar = it },
                    enabled = !saving && dueDate != null,
                    modifier = Modifier.testTag("quick_todo_add_to_calendar"),
                )
                Text(
                    text = "カレンダーにも締切として入れる",
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        if (dueDate != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }

            HermesTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("メモ（任意）") },
                singleLine = false,
                maxLines = 2,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )

            submitError?.let { InlineNotice(text = it, tone = NoticeTone.Error) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
            ) {
                TextButton(onClick = onDismiss, enabled = !saving) { Text("キャンセル") }
                Button(
                    onClick = {
                        val clean = title.trim()
                        if (clean.isEmpty()) {
                            submitError = "やることを入力してください"
                            return@Button
                        }
                        coroutine.launch {
                            submitError = null
                            onCreate(
                                TodoCreateRequest(
                                    title = clean,
                                    dueDate = dueDate,
                                    priority = priority,
                                    note = note.trim(),
                                    addToCalendar = addToCalendar && dueDate != null,
                                ),
                            ).fold(
                                onSuccess = {
                                    sheetState.hide()
                                    if (!sheetState.isVisible) onDismiss()
                                },
                                onFailure = { err -> submitError = calendarErrorMessage(err) },
                            )
                        }
                    },
                    enabled = !saving && title.isNotBlank(),
                    modifier = Modifier.testTag("quick_todo_save"),
                ) {
                    Text(if (saving) "追加中…" else "追加")
                }
            }
        }
    }

    if (showDatePicker) {
        val initialMillis =
            dueDate?.let { runCatching { LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull() }
        val state = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { millis ->
                            val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            dueDate = picked.toString()
                            addToCalendar = true
                        }
                        showDatePicker = false
                    },
                ) { Text("決定") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("キャンセル") }
            },
        ) {
            DatePicker(state = state)
        }
    }
}
