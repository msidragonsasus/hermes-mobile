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
import com.m57.hermescontrol.home.HomeTimelineItem
import com.m57.hermescontrol.home.HomeTimelineRow
import com.m57.hermescontrol.home.TodayChange
import com.m57.hermescontrol.home.TodayPlanState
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
import java.time.ZoneOffset

@Composable
internal fun TodayHubHomeBlock(
    hubSource: TodayHubSource,
    todayPlan: TodayPlanState,
    calendarMonth: CalendarMonthResponse?,
    calendarFailure: HomeFailure?,
    calendarVisible: Boolean,
    now: Instant,
    routineTimeline: List<HomeTimelineItem>,
    onOpenCalendar: () -> Unit,
    onOpenPayroll: () -> Unit,
    todayPlanFallback: @Composable () -> Unit,
) {
    val hub = hubSource.hub
    val spacing = LocalSpacing.current
    val coroutine = rememberCoroutineScope()
    val today = remember(now) { now.atZone(CALENDAR_ZONE).toLocalDate() }
    var showQuickAdd by remember { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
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

    val schedule = hubSource.mergedSchedule
    val monthSummary = calendarMonth?.summary
    val nextEntry = remember(calendarMonth, today) { nextUpcomingEntry(calendarMonth?.entries.orEmpty(), today) }

    Column(modifier = Modifier.fillMaxWidth().testTag("today_hub_root")) {
        // 1. Unified "今日の予定" (Hermes shifts/events/deadlines + Google + device + Career interviews + Hermes routines)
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
            if (schedule.isNotEmpty() || routineTimeline.isNotEmpty()) {
                schedule.forEach { entry ->
                    CalendarEntryRow(
                        entry = entry,
                        date = today,
                        onClick = onOpenCalendar,
                    )
                }
                routineTimeline.forEach { routine ->
                    HomeTimelineRow(routine, now)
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

                    "today_home" -> {
                        val target = todayPlan.plan?.tasks?.firstOrNull { it.id == task.rawId }
                        if (target != null) {
                            todayPlan.write(target, TodayChange.Done(done))
                            hubSource.load(true)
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

        if (hub.overdue.isNotEmpty()) {
            val statusColors = LocalHermesStatusColors.current
            Text(
                text = "期限超過（${hub.overdue.size}件）",
                style = MaterialTheme.typography.labelLarge,
                color = statusColors.error,
                modifier = Modifier.padding(top = spacing.xs, bottom = 2.dp),
            )
            hub.overdue.forEach { task ->
                TodayHubTaskRow(
                    task = task,
                    busy = hubSource.saving,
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

        if (hub.tasks.isEmpty() && hub.overdue.isEmpty()) {
            Text(
                text =
                    if (hub.done.isNotEmpty()) {
                        "今日のタスクはすべて完了しています"
                    } else {
                        "今日やることはまだありません。「追加」からすぐ登録できます。"
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacing.sm),
            )
        } else {
            hub.tasks.forEach { task ->
                TodayHubTaskRow(
                    task = task,
                    busy = hubSource.saving,
                    onToggleDone = { toggleTask(task, !task.done) },
                    onDelete = if (task.canDelete) ({ deleteTask(task) }) else null,
                    onOpenCalendar = onOpenCalendar,
                )
            }
        }

        if (hub.done.isNotEmpty()) {
            Spacer(Modifier.height(spacing.xs))
            HomeFoldRow(
                label = "完了済み（${hub.done.size}件）",
                expanded = showDone,
                onToggle = { showDone = !showDone },
                modifier = Modifier.testTag("today_hub_done_toggle"),
            )
            if (showDone) {
                hub.done.forEach { task ->
                    TodayHubTaskRow(
                        task = task,
                        busy = hubSource.saving,
                        onToggleDone = { toggleTask(task, false) },
                        onDelete = if (task.canDelete) ({ deleteTask(task) }) else null,
                        onOpenCalendar = onOpenCalendar,
                    )
                }
            }
        }

        // 3. Quiet collapsible AI crawl & candidate review (preserves all today_home capabilities)
        val running = todayPlan.plan?.state == "running"
        val aiLabel =
            buildString {
                append("メール・課題の自動確認")
                if (running) {
                    append("（確認中…）")
                } else if (hub.reviewCount > 0) {
                    append("（要確認 ${hub.reviewCount}件）")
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
