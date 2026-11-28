package com.m57.hermescontrol.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.m57.hermescontrol.HermesControlApp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.SettingsConnection
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.home.HomeChevron
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.HomeFoldRow
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.CompactListRow
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SectionHeader
import com.m57.hermescontrol.ui.common.StatusBadge
import com.m57.hermescontrol.ui.common.StatusBadgeType
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

@Composable
fun CalendarScreen() {
    val app = LocalContext.current.applicationContext as HermesControlApp
    val auth by AuthManager.contextFlow.collectAsState()
    val epoch by AuthManager.connectionEpoch.collectAsStateWithLifecycle()
    val scope = remember(auth, epoch) { AppScope.connectionKey() }
    val controller = remember(scope) { CalendarController(scope, app.homeRepository) }
    val coroutine = rememberCoroutineScope()
    var editorTarget by remember { mutableStateOf<CalendarEditorTarget?>(null) }
    var expandMonthList by rememberSaveable(scope) { mutableStateOf(false) }

    LaunchedEffect(controller) {
        controller.restoreCachedCurrentMonth()
    }
    LaunchedEffect(controller, controller.activeMonth, epoch) {
        controller.loadMonth(controller.activeMonth)
    }

    val today = currentJstDate()
    val spacing = LocalSpacing.current
    val entries = controller.activeEntries
    val summary = controller.activeSummary
    val dayEntries = remember(entries, controller.selectedDate) { entriesForDate(entries, controller.selectedDate) }

    HermesScaffold(
        title = { Text("カレンダー") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = controller.refreshing,
        onRefresh = { coroutine.launch { controller.loadMonth(controller.activeMonth, userInitiated = true) } },
        showRefreshAction = false,
        actions = {
            TextButton(
                onClick = { controller.jumpToToday() },
                modifier = Modifier.testTag("calendar_jump_today"),
            ) {
                Text("今日")
            }
        },
    ) {
        if (controller.loading && controller.activeResponse == null) {
            LoadingState()
            return@HermesScaffold
        }

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("calendar_list"),
                contentPadding = PaddingValues(start = spacing.md, end = spacing.md, top = spacing.xs, bottom = 88.dp),
            ) {
                controller.failure?.let { failure ->
                    item(key = "calendar_notice") {
                        CalendarFailureNotice(
                            failure = failure,
                            onRetry = {
                                coroutine.launch { controller.loadMonth(controller.activeMonth, userInitiated = true) }
                            },
                            onConnectionSettings = { NavigationController.navigateTo(SettingsConnection) },
                        )
                        Spacer(Modifier.height(spacing.sm))
                    }
                }

                item(key = "month_header") {
                    MonthHeaderRow(
                        month = controller.activeMonth,
                        onPrevious = { controller.shiftMonth(-1) },
                        onNext = { controller.shiftMonth(1) },
                    )
                }

                item(key = "month_summary") {
                    MonthSummaryStrip(summary = summary)
                }

                item(key = "month_grid") {
                    MonthlyCalendarGrid(
                        month = controller.activeMonth,
                        selectedDate = controller.selectedDate,
                        today = today,
                        entries = entries,
                        onSelectDate = controller::selectDate,
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(top = spacing.sm),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }

                item(key = "selected_day_header") {
                    SectionHeader(
                        title = formatDateHeaderJa(controller.selectedDate),
                        contentPadding = PaddingValues(top = spacing.md, bottom = spacing.xs),
                        trailing = {
                            TextButton(
                                onClick = { editorTarget = CalendarEditorTarget.Create(controller.selectedDate) },
                                modifier = Modifier.testTag("calendar_add_selected_day"),
                            ) {
                                Text("この日に追加")
                            }
                        },
                    )
                }

                if (dayEntries.isEmpty()) {
                    item(key = "selected_day_empty") {
                        Text(
                            text = "この日の予定・シフトはありません",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = spacing.md),
                        )
                    }
                } else {
                    items(dayEntries, key = { "day:${it.id}" }) { entry ->
                        CalendarEntryRow(
                            entry = entry,
                            date = controller.selectedDate,
                            onClick = { editorTarget = CalendarEditorTarget.Edit(entry) },
                        )
                    }
                }

                if (entries.isNotEmpty()) {
                    item(key = "month_all_fold") {
                        Spacer(Modifier.height(spacing.md))
                        HomeFoldRow(
                            label = "${formatMonthTitleJa(controller.activeMonth)}の全一覧（${entries.size}件）",
                            expanded = expandMonthList,
                            onToggle = { expandMonthList = !expandMonthList },
                            modifier = Modifier.testTag("calendar_month_all_toggle"),
                        )
                    }
                    if (expandMonthList) {
                        items(entries, key = { "month:${it.id}" }) { entry ->
                            val startDate = runCatching { LocalDate.parse(entry.start.take(10)) }.getOrDefault(today)
                            CalendarEntryRow(
                                entry = entry,
                                date = startDate,
                                showDatePrefix = true,
                                onClick = { editorTarget = CalendarEditorTarget.Edit(entry) },
                            )
                        }
                    }
                }
            }
            FloatingActionButton(
                onClick = { editorTarget = CalendarEditorTarget.Create(controller.selectedDate) },
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(spacing.lg)
                        .testTag("calendar_fab_add"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "予定・シフトを追加")
            }
        }
    }

    editorTarget?.let { target ->
        CalendarEditorSheet(
            target = target,
            saving = controller.saving,
            onSave = controller::saveEntry,
            onDelete = controller::deleteEntry,
            onDismiss = { editorTarget = null },
        )
    }
}

@Composable
private fun CalendarFailureNotice(
    failure: HomeFailure,
    onRetry: () -> Unit,
    onConnectionSettings: () -> Unit,
) {
    when (failure) {
        HomeFailure.AuthRequired -> {
            InlineNotice(
                text = "ログインが必要です。保存済みの予定を表示しています。",
                tone = NoticeTone.Warning,
                actionLabel = "接続設定",
                onAction = onConnectionSettings,
            )
        }

        HomeFailure.NotGated -> {
            InlineNotice(
                text = "この接続方式ではカレンダーを同期できません。",
                tone = NoticeTone.Info,
                actionLabel = "接続設定",
                onAction = onConnectionSettings,
            )
        }

        HomeFailure.Offline -> {
            InlineNotice(
                text = "オフラインです。保存済みの予定を表示しています。",
                tone = NoticeTone.Info,
                actionLabel = "再試行",
                onAction = onRetry,
            )
        }

        is HomeFailure.ServerOutdated -> {
            InlineNotice(
                text = "サーバーに hermes_calendar プラグインが未導入です。導入後に同期されます。",
                tone = NoticeTone.Warning,
                actionLabel = "再試行",
                onAction = onRetry,
            )
        }

        else -> {
            InlineNotice(
                text = "カレンダーを読み込めませんでした。",
                tone = NoticeTone.Warning,
                actionLabel = "再試行",
                onAction = onRetry,
            )
        }
    }
}

@Composable
private fun MonthHeaderRow(
    month: YearMonth,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(onClick = onPrevious, modifier = Modifier.testTag("calendar_prev_month")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "前の月")
        }
        Text(
            text = formatMonthTitleJa(month),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag("calendar_month_title"),
        )
        IconButton(onClick = onNext, modifier = Modifier.testTag("calendar_next_month")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "次の月")
        }
    }
}

@Composable
private fun MonthSummaryStrip(summary: CalendarSummary) {
    val spacing = LocalSpacing.current
    val primaryLine =
        if (summary.shiftCount == 0 && summary.eventCount == 0 && summary.carryInShiftCount == 0) {
            "この月の予定・シフトはまだありません"
        } else {
            buildList {
                if (summary.shiftCount > 0) {
                    add("勤務 ${summary.shiftCount}件")
                    add("実働 ${formatDurationJa(summary.paidMinutes)}")
                    if (summary.estimatedYen > 0 || summary.unpricedShiftCount < summary.shiftCount) {
                        add("概算 ${formatYenJa(summary.estimatedYen)}")
                    }
                }
                if (summary.eventCount > 0) {
                    add("予定 ${summary.eventCount}件")
                }
            }.joinToString(" · ").ifEmpty { "前月開始の継続シフト ${summary.carryInShiftCount}件" }
        }

    val notes =
        buildList {
            if (summary.unpricedShiftCount > 0) add("時給未設定 ${summary.unpricedShiftCount}件")
            if (summary.carryInShiftCount > 0) add("前月開始の夜勤は前月に計上")
        }

    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = spacing.sm),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = primaryLine,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("calendar_month_summary"),
        )
        if (notes.isNotEmpty()) {
            Text(
                text = notes.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MonthlyCalendarGrid(
    month: YearMonth,
    selectedDate: LocalDate,
    today: LocalDate,
    entries: List<CalendarEntry>,
    onSelectDate: (LocalDate) -> Unit,
) {
    val cells = remember(month) { monthGridDays(month) }
    val weeks = remember(cells) { cells.chunked(7) }
    val dayHeaders = listOf("日", "月", "火", "水", "木", "金", "土")

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            dayHeaders.forEach { label ->
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        weeks.forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                week.forEach { date ->
                    if (date == null) {
                        Box(modifier = Modifier.weight(1f).height(50.dp))
                    } else {
                        val dayItems = entriesForDate(entries, date)
                        val shiftCount = dayItems.count { it.isShift }
                        val eventCount = dayItems.size - shiftCount
                        val isSelected = date == selectedDate
                        val isToday = date == today
                        val description =
                            buildString {
                                append("${date.monthValue}月${date.dayOfMonth}日")
                                if (shiftCount > 0) append("、勤務${shiftCount}件")
                                if (eventCount > 0) append("、予定${eventCount}件")
                            }
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp)
                                    .padding(2.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                    ).clickable(role = Role.Button) { onSelectDate(date) }
                                    .semantics {
                                        selected = isSelected
                                        contentDescription = description
                                    }.padding(vertical = 4.dp, horizontal = 2.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = date.dayOfMonth.toString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isToday || isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color =
                                        when {
                                            isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
                                            isToday -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurface
                                        },
                                )
                                if (shiftCount > 0 || eventCount > 0) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        repeat(shiftCount.coerceAtMost(2)) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.primary),
                                            )
                                        }
                                        repeat(eventCount.coerceAtMost(2)) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.tertiary),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CalendarEntryRow(
    entry: CalendarEntry,
    date: LocalDate,
    showDatePrefix: Boolean = false,
    onClick: () -> Unit,
) {
    val timeText = formatTimeRangeForDate(entry, date)
    val prefix = if (showDatePrefix) "${date.monthValue}/${date.dayOfMonth} " else ""
    val shiftMeta = formatShiftMeta(entry)
    CompactListRow(
        onClick = onClick,
        leading = {
            Icon(
                imageVector = if (entry.isShift) Icons.Outlined.WorkOutline else Icons.Outlined.Event,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint =
                    if (entry.isShift) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        },
        trailing = {
            StatusBadge(
                text = if (entry.isShift) "勤務" else "予定",
                status = if (entry.isShift) StatusBadgeType.INFO else StatusBadgeType.NEUTRAL,
            )
        },
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "$prefix$timeText",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shiftMeta != null) {
            Text(
                text = shiftMeta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun HomeCalendarSection(
    month: CalendarMonthResponse?,
    failure: HomeFailure?,
    today: LocalDate,
    first: Boolean,
    onOpenCalendar: () -> Unit,
) {
    val entries = month?.entries.orEmpty()
    val todayEntries = remember(entries, today) { entriesForDate(entries, today) }
    val nextEntry = remember(entries, today) { nextUpcomingEntry(entries, today) }
    val summary = month?.summary

    Column(modifier = Modifier.fillMaxWidth().testTag("home_calendar_section")) {
        SectionHeader(
            title = "予定・シフト",
            contentPadding = PaddingValues(top = if (first) 8.dp else 24.dp, bottom = 4.dp),
            trailing = {
                TextButton(
                    onClick = onOpenCalendar,
                    modifier = Modifier.testTag("home_calendar_open_button"),
                ) {
                    Text("カレンダー")
                }
            },
        )
        if (todayEntries.isNotEmpty()) {
            todayEntries.forEach { entry ->
                CalendarEntryRow(
                    entry = entry,
                    date = today,
                    onClick = onOpenCalendar,
                )
            }
            if (summary != null && summary.shiftCount > 0) {
                val summaryLine =
                    buildList {
                        add("今月の勤務 ${summary.shiftCount}件")
                        add(formatDurationJa(summary.paidMinutes))
                        if (summary.estimatedYen > 0) add("概算 ${formatYenJa(summary.estimatedYen)}")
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
                when {
                    nextEntry != null -> {
                        val nextDate = runCatching { LocalDate.parse(nextEntry.start.take(10)) }.getOrNull()
                        val datePart = nextDate?.let { "${it.monthValue}月${it.dayOfMonth}日" }.orEmpty()
                        val timePart = nextEntry.start.substring(11, 16)
                        "次：${nextEntry.title}（$datePart $timePart）"
                    }

                    failure is HomeFailure.ServerOutdated -> {
                        "カレンダーを開く"
                    }

                    else -> {
                        "今日の予定・シフトはありません"
                    }
                }
            val secondaryText =
                when {
                    failure is HomeFailure.ServerOutdated -> {
                        "hermes_calendar プラグイン導入後に同期できます"
                    }

                    summary != null && summary.shiftCount > 0 -> {
                        buildList {
                            add("今月の勤務 ${summary.shiftCount}件")
                            add(formatDurationJa(summary.paidMinutes))
                            if (summary.estimatedYen > 0) add("概算 ${formatYenJa(summary.estimatedYen)}")
                        }.joinToString(" · ")
                    }

                    else -> {
                        "月間カレンダー・シフト管理を開く"
                    }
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
}
