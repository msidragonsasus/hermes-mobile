package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.OpenInNew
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.career.CareerScreenKey
import com.m57.hermescontrol.home.HomeChevron
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.HomeFoldRow
import com.m57.hermescontrol.home.TodayChange
import com.m57.hermescontrol.home.TodayDeadline
import com.m57.hermescontrol.home.TodayPlan
import com.m57.hermescontrol.home.TodayPlanState
import com.m57.hermescontrol.home.TodayTask
import com.m57.hermescontrol.home.canAdd
import com.m57.hermescontrol.home.groups
import com.m57.hermescontrol.home.mailCopy
import com.m57.hermescontrol.home.reviewReason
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
import com.m57.hermescontrol.ui.common.StatusBadge
import com.m57.hermescontrol.ui.common.StatusBadgeType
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

@Composable
internal fun TodayHubHomeBlock(
    hubSource: TodayHubSource,
    todayPlan: TodayPlanState,
    calendarMonth: CalendarMonthResponse?,
    calendarFailure: HomeFailure?,
    calendarVisible: Boolean,
    now: Instant,
    blockedByAuth: Boolean = false,
    offline: Boolean = false,
    onOpenCalendar: () -> Unit,
    onOpenPayroll: () -> Unit,
    onConfigureToday: () -> Unit = {},
    onTodayPlanMutated: () -> Unit = {},
    todayPlanFallback: @Composable () -> Unit,
) {
    val hub = hubSource.hub
    val spacing = LocalSpacing.current
    val coroutine = rememberCoroutineScope()
    val today = remember(now) { now.atZone(CALENDAR_ZONE).toLocalDate() }
    var showQuickAdd by remember { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    var showAllReview by rememberSaveable { mutableStateOf(false) }
    var showAiPanel by rememberSaveable { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    // Graceful fallback when connecting to an older server without /today-hub
    if (hub == null) {
        todayPlanFallback()
        if (calendarVisible) {
            HomeCalendarSection(
                month = calendarMonth,
                failure = calendarFailure,
                today = today,
                first = false,
                onOpenCalendar = onOpenCalendar,
            )
        }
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
    val schedule = merged.schedule
    val monthSummary = calendarMonth?.summary
    val nextEntry = remember(calendarMonth, today) { nextUpcomingEntry(calendarMonth?.entries.orEmpty(), today) }

    Column(modifier = Modifier.fillMaxWidth().testTag("today_hub_root")) {
        // 1. Unified "今日の予定" (Human schedule only: shifts, events, deadlines, Google & device calendars, Career interviews)
        if (calendarVisible) {
            SectionHeader(
                title = "今日の予定",
                contentPadding = PaddingValues(top = spacing.sm, bottom = spacing.xs),
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (monthSummary != null && monthSummary.shiftCount > 0) {
                            TextButton(
                                onClick = onOpenPayroll,
                                modifier = Modifier.testTag("home_open_payroll_button"),
                            ) {
                                Text("給与")
                            }
                        }
                        TextButton(
                            onClick = onOpenCalendar,
                            modifier = Modifier.testTag("home_calendar_open_button"),
                        ) {
                            Text("カレンダー")
                        }
                    }
                },
            )
            if (schedule.isNotEmpty()) {
                schedule.forEach { entry ->
                    CalendarEntryRow(
                        entry = entry,
                        date = today,
                        onClick = onOpenCalendar,
                    )
                }
                if (monthSummary != null && monthSummary.shiftCount > 0) {
                    val summaryLine =
                        buildList {
                            add("今月の勤務 ${monthSummary.shiftCount}件")
                            add(formatDurationJa(monthSummary.paidMinutes))
                            if (monthSummary.estimatedYen > 0) add("概算 ${formatYenJa(monthSummary.estimatedYen)}")
                        }.joinToString(" · ")
                    Text(
                        text = summaryLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                val primaryText =
                    if (nextEntry != null) {
                        val nextDate = runCatching { LocalDate.parse(nextEntry.start.take(10)) }.getOrNull()
                        val datePart = nextDate?.let { "${it.monthValue}月${it.dayOfMonth}日" }.orEmpty()
                        val timePart = if (nextEntry.allDay) "終日" else nextEntry.start.substring(11, 16)
                        "次：${nextEntry.title}（$datePart $timePart）"
                    } else {
                        "今日の予定・シフトはありません"
                    }
                val secondaryText =
                    if (monthSummary != null && monthSummary.shiftCount > 0) {
                        buildList {
                            add("今月の勤務 ${monthSummary.shiftCount}件")
                            add(formatDurationJa(monthSummary.paidMinutes))
                            if (monthSummary.estimatedYen > 0) add("概算 ${formatYenJa(monthSummary.estimatedYen)}")
                        }.joinToString(" · ")
                    } else if (hub.googleStatus.connected) {
                        "Googleカレンダー連携中 · タップで月間表示"
                    } else {
                        "カレンダー・シフト・同期設定を開く"
                    }
                CompactListRow(
                    onClick = onOpenCalendar,
                    leading = {
                        Icon(
                            imageVector = Icons.Outlined.CalendarMonth,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailing = { HomeChevron() },
                ) {
                    Text(
                        text = primaryText,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = secondaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 2. Refreshed "今日やること"
        SectionHeader(
            title = "今日やること",
            contentPadding = PaddingValues(top = spacing.lg, bottom = spacing.xs),
            trailing = {
                TextButton(
                    onClick = { showQuickAdd = true },
                    modifier = Modifier.testTag("today_hub_add_todo"),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("追加")
                }
            },
        )

        val running = todayPlan.plan?.state == "running"
        val autoCheckEnabled = todayPlan.settings?.enabled != false
        val checkedAtRaw = todayPlan.plan?.checked_at?.takeIf { it.isNotBlank() } ?: hub.todayPlanMeta.checkedAt
        val coverageProblems =
            todayPlan.plan?.coverage.orEmpty().filter { it.state !in setOf("updated", "checked", "not_configured") }
        if (running) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = spacing.xs))
            Text(
                text = "メール・課題を確認しています…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = spacing.xs),
            )
        } else if (autoCheckEnabled) {
            val statusText =
                formatCheckedAtJa(checkedAtRaw, today)?.let { "メール・課題 最終確認 $it" }
                    ?: "メール・課題 まだ確認していません"
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        coroutine.launch {
                            todayPlan.refresh()
                            onTodayPlanMutated()
                        }
                    },
                    enabled = todayPlan.settings?.enabled == true && !todayPlan.busy && !blockedByAuth && !offline,
                    modifier = Modifier.testTag("today_hub_refresh_mail"),
                ) {
                    Text("今すぐ確認")
                }
            }
            if (coverageProblems.isNotEmpty()) {
                val summary =
                    coverageProblems.joinToString(" · ") { item ->
                        val label = if (item.state == "partial") "一部未確認" else todayCoverageLabel(item.state)
                        "${item.label}：$label"
                    }
                val hasAuthIssue = coverageProblems.any { it.state in setOf("auth_required", "setup_required", "failed") }
                InlineNotice(
                    text = summary,
                    tone = if (hasAuthIssue) NoticeTone.Warning else NoticeTone.Info,
                    actionLabel = "詳細",
                    onAction = { showAiPanel = true },
                )
                Spacer(Modifier.height(spacing.xs))
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "メール・manaba の自動確認は未設定です",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onConfigureToday) {
                    Text("設定")
                }
            }
        }

        actionError?.let { msg ->
            InlineNotice(
                text = msg,
                tone = NoticeTone.Warning,
                actionLabel = "閉じる",
                onAction = { actionError = null },
            )
            Spacer(Modifier.height(spacing.xs))
        }

        val toggleTask: (TodayHubTask, Boolean) -> Unit = { task, done ->
            coroutine.launch {
                actionError = null
                when (task.source) {
                    "manual" -> {
                        hubSource.toggleTodoDone(task.rawId, done).onFailure {
                            actionError = calendarErrorMessage(it)
                        }
                    }

                    in TODAY_HOME_SOURCES -> {
                        val allPlanTasks =
                            todayPlan.plan?.let { it.tasks + it.review_tasks + it.dismissed_tasks }.orEmpty()
                        val target = allPlanTasks.firstOrNull { it.id == task.rawId }
                        if (target != null) {
                            todayPlan.write(target, TodayChange.Done(done))
                            onTodayPlanMutated()
                        }
                    }
                }
            }
        }

        val deleteTask: (TodayHubTask) -> Unit = { task ->
            coroutine.launch {
                actionError = null
                if (task.source == "manual") {
                    hubSource.deleteTodo(task.rawId).onFailure {
                        actionError = calendarErrorMessage(it)
                    }
                }
            }
        }

        if (merged.overdue.isNotEmpty()) {
            val statusColors = LocalHermesStatusColors.current
            Text(
                text = "期限超過（${merged.overdue.size}件）",
                style = MaterialTheme.typography.labelLarge,
                color = statusColors.error,
                modifier = Modifier.padding(top = spacing.xs, bottom = 2.dp),
            )
            merged.overdue.forEach { task ->
                TodayHubTaskRow(
                    task = task,
                    busy = hubSource.saving || task.rawId in todayPlan.pending,
                    onToggleDone = { toggleTask(task, !task.done) },
                    onDelete = if (task.canDelete) ({ deleteTask(task) }) else null,
                    onOpenCalendar = onOpenCalendar,
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = spacing.xs),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }

        if (merged.tasks.isEmpty() && merged.overdue.isEmpty()) {
            val emptyCopy =
                when {
                    merged.openReview.isNotEmpty() ->
                        "確定したタスクはありません。下のメール・課題候補から必要なものを追加できます。"
                    merged.done.isNotEmpty() ->
                        "今日のタスクはすべて完了しています"
                    else ->
                        "今日やることはまだありません。「追加」からすぐ登録できます。"
                }
            Text(
                text = emptyCopy,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacing.sm),
            )
        } else {
            merged.tasks.forEach { task ->
                TodayHubTaskRow(
                    task = task,
                    busy = hubSource.saving || task.rawId in todayPlan.pending,
                    onToggleDone = { toggleTask(task, !task.done) },
                    onDelete = if (task.canDelete) ({ deleteTask(task) }) else null,
                    onOpenCalendar = onOpenCalendar,
                )
            }
        }

        // 2b. Directly surface open mail & manaba review candidates so auto-check results are immediately visible
        if (merged.openReview.isNotEmpty()) {
            Spacer(Modifier.height(spacing.sm))
            Text(
                text = "メール・課題から検出（要確認 ${merged.openReview.size}件）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = spacing.xs, bottom = 2.dp).testTag("today_hub_review_heading"),
            )
            val visibleReview = if (showAllReview) merged.openReview else merged.openReview.take(5)
            visibleReview.forEach { candidate ->
                TodayHubReviewRow(
                    task = candidate,
                    busy = candidate.id in todayPlan.pending,
                    onAdd = {
                        coroutine.launch {
                            todayPlan.write(candidate, TodayChange.Interest(true))
                            onTodayPlanMutated()
                        }
                    },
                    onDismiss = {
                        coroutine.launch {
                            todayPlan.write(candidate, TodayChange.Interest(false))
                            onTodayPlanMutated()
                        }
                    },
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

        if (merged.done.isNotEmpty()) {
            Spacer(Modifier.height(spacing.xs))
            HomeFoldRow(
                label = "完了済み（${merged.done.size}件）",
                expanded = showDone,
                onToggle = { showDone = !showDone },
                modifier = Modifier.testTag("today_hub_done_toggle"),
            )
            if (showDone) {
                merged.done.forEach { task ->
                    TodayHubTaskRow(
                        task = task,
                        busy = hubSource.saving || task.rawId in todayPlan.pending,
                        onToggleDone = { toggleTask(task, false) },
                        onDelete = if (task.canDelete) ({ deleteTask(task) }) else null,
                        onOpenCalendar = onOpenCalendar,
                    )
                }
            }
        }

        // 3. Detailed mail/manaba crawl diagnostics, expired candidates & dismissed list
        val aiLabel =
            buildString {
                append("メール・課題の詳細・対象外")
                val hiddenCount = (merged.totalReviewCount - merged.openReview.size).coerceAtLeast(0)
                if (running) {
                    append("（確認中…）")
                } else if (hiddenCount > 0) {
                    append("（期限切れ等 ${hiddenCount}件）")
                }
            }
        Spacer(Modifier.height(spacing.xs))
        HomeFoldRow(
            label = aiLabel,
            expanded = showAiPanel || running,
            onToggle = { showAiPanel = !showAiPanel },
            modifier = Modifier.testTag("today_hub_ai_toggle"),
        )
        if (showAiPanel || running) {
            todayPlanFallback()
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
}

@Composable
private fun TodayHubReviewRow(
    task: TodayTask,
    busy: Boolean,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val title = remember(task) { todayTaskDisplayTitle(task) }
    val sourceLabel = if (task.source == "manaba") "manaba" else "メール"
    val deadlineLabel = formatHubDeadlineJa(task.deadline)
    val reasonLabel = todayReviewLabel(task.reviewReason()).takeIf { it.isNotBlank() && it != "要確認" }
    val metaParts =
        buildList {
            add(sourceLabel)
            if (deadlineLabel != null) add(deadlineLabel)
            if (reasonLabel != null) add(reasonLabel)
        }.joinToString(" · ")
    val openUrl: (() -> Unit)? =
        task.url.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") }?.let { safe ->
            { runCatching { uriHandler.openUri(safe) } }
        }

    CompactListRow(
        onClick = openUrl,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onAdd,
                    enabled = !busy,
                    modifier = Modifier.testTag("today_hub_review_add_${task.id}"),
                ) {
                    Text("追加")
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.testTag("today_hub_review_dismiss_${task.id}"),
                ) {
                    Text("除外")
                }
            }
        },
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
    onToggleDone: () -> Unit,
    onDelete: (() -> Unit)?,
    onOpenCalendar: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val statusColors = LocalHermesStatusColors.current

    val onClick: (() -> Unit)? =
        when {
            !task.url.isNullOrBlank() && (task.url.startsWith("http://") || task.url.startsWith("https://")) -> {
                { runCatching { uriHandler.openUri(task.url) } }
            }
            task.source == "career" -> {
                { NavigationController.navigateTo(CareerScreenKey) }
            }
            task.inCalendar -> onOpenCalendar
            else -> null
        }

    val deadlineLabel = formatHubDeadlineJa(task.deadline)
    val metaParts =
        buildList {
            if (task.sourceLabel.isNotBlank()) add(task.sourceLabel)
            if (!task.companyName.isNullOrBlank()) add(task.companyName)
            if (deadlineLabel != null) add(deadlineLabel)
            if (task.inCalendar) add("カレンダー済")
        }.joinToString(" · ")

    CompactListRow(
        onClick = onClick,
        leading = {
            if (task.canToggleDone) {
                Checkbox(
                    checked = task.done,
                    onCheckedChange = { onToggleDone() },
                    enabled = !busy,
                    modifier = Modifier.size(24.dp),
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
                    modifier = Modifier.size(20.dp),
                    tint =
                        when {
                            task.overdue -> statusColors.error
                            task.priority == 1 -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (task.priority == 1 && !task.done && !task.overdue) {
                    StatusBadge(text = "重要", status = StatusBadgeType.WARNING)
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete, enabled = !busy, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "削除",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (!task.url.isNullOrBlank()) {
                    Icon(
                        Icons.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) {
        Text(
            text = task.title,
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (task.done) TextDecoration.LineThrough else TextDecoration.None,
            color =
                if (task.done) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts,
                style = MaterialTheme.typography.bodySmall,
                color = if (task.overdue && !task.done) statusColors.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        task.note?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        modifier = Modifier.testTag("quick_todo_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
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
