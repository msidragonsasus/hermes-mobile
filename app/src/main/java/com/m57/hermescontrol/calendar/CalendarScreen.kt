package com.m57.hermescontrol.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.m57.hermescontrol.HermesControlApp
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.SettingsConnection
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.HomeFoldRow
import com.m57.hermescontrol.home.TodaySourceDetailSheet
import com.m57.hermescontrol.home.TodaySourceTarget
import com.m57.hermescontrol.home.rememberTodayPlanState
import com.m57.hermescontrol.theme.LocalHermesStatusColors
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

@Composable
fun CalendarScreen(initialDate: String? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as HermesControlApp
    val auth by AuthManager.contextFlow.collectAsState()
    val epoch by AuthManager.connectionEpoch.collectAsStateWithLifecycle()
    val scope = remember(auth, epoch) { AppScope.connectionKey() }
    val controller = remember(scope) { CalendarController(scope, app.homeRepository, context.applicationContext) }
    val coroutine = rememberCoroutineScope()
    var editorTarget by remember { mutableStateOf<CalendarEditorTarget?>(null) }
    var inspectEntry by remember { mutableStateOf<CalendarEntry?>(null) }
    var showSyncSheet by remember { mutableStateOf(false) }
    var expandMonthList by rememberSaveable(scope) { mutableStateOf(false) }
    var sourceTarget by remember { mutableStateOf<TodaySourceTarget?>(null) }
    val todayPlan = rememberTodayPlanState(scope, app.homeRepository)
    // Home opens a tapped day here; select it once per key so later month changes stick.
    var appliedInitialDate by rememberSaveable(scope) { mutableStateOf<String?>(null) }
    LaunchedEffect(controller, initialDate) {
        val date = initialDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (date != null && appliedInitialDate != initialDate) {
            appliedInitialDate = initialDate
            controller.selectDate(date)
        }
    }

    LaunchedEffect(controller) {
        controller.restoreCachedCurrentMonth()
        controller.loadWorkplaces()
        controller.loadSyncConfig()
    }
    LaunchedEffect(controller, controller.activeMonth, epoch) {
        controller.loadMonth(controller.activeMonth)
    }

    val today = currentJstDate()
    val spacing = LocalSpacing.current
    val entries = controller.activeEntries
    val summary = controller.activeSummary
    val dayEntries = remember(entries, controller.selectedDate) { entriesForDate(entries, controller.selectedDate) }

    fun handleEntryClick(entry: CalendarEntry) {
        val taskId = entry.sourceRef?.takeIf { entry.source == "today_home" }?.removePrefix("today_home:")
        if (!taskId.isNullOrBlank()) {
            // Mail and manaba deadlines open their content in the app, not a browser.
            sourceTarget =
                TodaySourceTarget(
                    taskId = taskId,
                    title = entry.title,
                    source = "today_home",
                    deadline = entry.start,
                    reason = entry.note,
                    url = entry.url,
                )
        } else if (entry.isExternal || entry.source in setOf("career", "today_home")) {
            inspectEntry = entry
        } else {
            editorTarget = CalendarEditorTarget.Edit(entry)
        }
    }

    HermesScaffold(
        title = { Text("カレンダー") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = controller.refreshing || controller.syncing,
        onRefresh = { coroutine.launch { controller.loadMonth(controller.activeMonth, userInitiated = true) } },
        showRefreshAction = false,
        actions = {
            IconButton(
                onClick = { NavigationController.navigateTo(PayrollScreenKey) },
                modifier = Modifier.testTag("calendar_open_payroll"),
            ) {
                Icon(Icons.Outlined.Payments, contentDescription = "シフト・給与計算")
            }
            IconButton(
                onClick = {
                    coroutine.launch { controller.loadSyncConfig() }
                    showSyncSheet = true
                },
                modifier = Modifier.testTag("calendar_open_sync"),
            ) {
                Icon(Icons.Outlined.Sync, contentDescription = "Google・端末カレンダー同期設定")
            }
            IconButton(
                onClick = { editorTarget = CalendarEditorTarget.Create(controller.selectedDate) },
                modifier = Modifier.testTag("calendar_add_button"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "予定・シフトを追加")
            }
            TextButton(
                onClick = { controller.jumpToToday() },
                modifier = Modifier.testTag("calendar_jump_today"),
            ) {
                Text("今日")
            }
        },
    ) {
        if (controller.loading && controller.activeResponse == null && entries.isEmpty()) {
            LoadingState()
            return@HermesScaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("calendar_list"),
            contentPadding = PaddingValues(start = spacing.md, end = spacing.md, top = spacing.xs, bottom = spacing.xl),
        ) {
            controller.statusNotice?.let { noticeText ->
                item(key = "calendar_status_notice") {
                    InlineNotice(
                        text = noticeText,
                        tone = NoticeTone.Info,
                        actionLabel = "閉じる",
                        onAction = { controller.clearStatusNotice() },
                    )
                    Spacer(Modifier.height(spacing.xs))
                }
            }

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
                MonthSummaryStrip(
                    summary = summary,
                    googleStatus = controller.googleStatus,
                    onOpenPayroll = { NavigationController.navigateTo(PayrollScreenKey) },
                )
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
                        onClick = { handleEntryClick(entry) },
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
                            onClick = { handleEntryClick(entry) },
                        )
                    }
                }
            }
        }
    }

    editorTarget?.let { target ->
        CalendarEditorSheet(
            target = target,
            saving = controller.saving,
            workplaces = controller.workplaces,
            googleConnected = controller.googleStatus.connected,
            settings = controller.settings,
            onSave = controller::saveEntry,
            onDelete = controller::deleteEntry,
            onPushGoogle = { id -> controller.pushEntryToGoogle(id) },
            onDismiss = { editorTarget = null },
        )
    }

    inspectEntry?.let { entry ->
        ExternalEntryDetailSheet(
            entry = entry,
            googleConnected = controller.googleStatus.connected,
            saving = controller.saving,
            onPushGoogle = { id -> controller.pushEntryToGoogle(id) },
            onDismiss = { inspectEntry = null },
        )
    }

    sourceTarget?.let { target ->
        TodaySourceDetailSheet(
            target = target,
            todayPlan = todayPlan,
            now = java.time.Instant.now(),
            onAfterMutation = { coroutine.launch { controller.loadMonth(controller.activeMonth) } },
            onDismiss = { sourceTarget = null },
        )
    }

    if (showSyncSheet) {
        CalendarSyncSheet(
            settings = controller.settings,
            googleStatus = controller.googleStatus,
            googleCalendars = controller.googleCalendars,
            saving = controller.saving,
            syncing = controller.syncing,
            onUpdateSettings = controller::updateSettings,
            onTriggerSync = controller::triggerSync,
            onDevicePrefsChanged = { controller.reloadDeviceCalendar(controller.activeMonth) },
            onDismiss = { showSyncSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ExternalEntryDetailSheet(
    entry: CalendarEntry,
    googleConnected: Boolean,
    saving: Boolean,
    onPushGoogle: suspend (String) -> Result<CalendarEntry>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var notice by remember(entry.id) { mutableStateOf<Pair<NoticeTone, String>?>(null) }

    val startDate = runCatching { LocalDate.parse(entry.start.take(10)) }.getOrDefault(currentJstDate())

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("calendar_external_detail_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = spacing.lg)
                    .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                StatusBadge(
                    text = entry.sourceLabelJa(),
                    status =
                        when {
                            entry.isDeadline -> StatusBadgeType.ERROR
                            entry.isShift -> StatusBadgeType.INFO
                            else -> StatusBadgeType.NEUTRAL
                        },
                )
                if (entry.googleEventId != null && entry.source != "google") {
                    StatusBadge(text = "Google同期済", status = StatusBadgeType.SUCCESS)
                }
            }
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "${formatDateHeaderJa(startDate)} ${formatTimeRangeForDate(entry, startDate)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            entry.note?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            notice?.let { (tone, msg) ->
                InlineNotice(text = msg, tone = tone)
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                entry.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { link ->
                    TextButton(onClick = { runCatching { uriHandler.openUri(link) } }) {
                        Text("リンクを開く")
                    }
                }
                if (googleConnected && entry.source in setOf("career", "today_home")) {
                    TextButton(
                        onClick = {
                            coroutine.launch {
                                onPushGoogle(entry.id).fold(
                                    onSuccess = { notice = NoticeTone.Info to "Googleカレンダーに反映しました" },
                                    onFailure = { err -> notice = NoticeTone.Error to calendarErrorMessage(err) },
                                )
                            }
                        },
                        enabled = !saving,
                    ) {
                        Text(if (entry.googleEventId != null) "Googleを再同期" else "Googleへ反映")
                    }
                }
                if (entry.source != "device") {
                    TextButton(
                        onClick = {
                            coroutine.launch {
                                val res =
                                    withContext(Dispatchers.IO) {
                                        DeviceCalendarBridge.exportEntryToDeviceCalendar(context, entry)
                                    }
                                res.fold(
                                    onSuccess = { notice = NoticeTone.Info to "端末カレンダーに登録しました" },
                                    onFailure = { err ->
                                        notice = NoticeTone.Warning to (err.message ?: "端末カレンダー登録に失敗しました")
                                    },
                                )
                            }
                        },
                    ) {
                        Text("端末カレンダーに登録")
                    }
                }
                TextButton(onClick = { DeviceCalendarBridge.openInDeviceCalendarApp(context, entry) }) {
                    Text("カレンダーアプリで開く")
                }
            }
        }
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
private fun MonthSummaryStrip(
    summary: CalendarSummary,
    googleStatus: GoogleCalendarStatus,
    onOpenPayroll: () -> Unit,
) {
    val spacing = LocalSpacing.current
    val primaryLine =
        if (summary.shiftCount == 0 && summary.eventCount == 0 && summary.deadlineCount == 0 && summary.carryInShiftCount == 0) {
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
                if (summary.deadlineCount > 0) add("締切 ${summary.deadlineCount}件")
                if (summary.eventCount > 0) add("予定 ${summary.eventCount}件")
            }.joinToString(" · ").ifEmpty { "前月開始の継続シフト ${summary.carryInShiftCount}件" }
        }

    val notes =
        buildList {
            if (summary.unpricedShiftCount > 0) add("時給未設定 ${summary.unpricedShiftCount}件")
            if (summary.carryInShiftCount > 0) add("前月開始の夜勤は前月に計上")
            if (googleStatus.connected) add("Google連携中")
        }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f),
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
        if (summary.shiftCount > 0) {
            TextButton(onClick = onOpenPayroll) {
                Text("給与詳細")
            }
        }
    }
}

/** Entries the agent or the user put in Hermes come first; synced Google/device events follow. */
internal fun calendarCellOrder(entries: List<CalendarEntry>): List<CalendarEntry> =
    entries.sortedWith(
        compareBy<CalendarEntry>(
            { if (it.isDeadline || it.isShift || it.source in CALENDAR_AGENT_SOURCES) 0 else 1 },
            { !it.allDay },
            { it.start },
            { it.id },
        ),
    )

private val CALENDAR_AGENT_SOURCES = setOf("hermes", "career", "today_home")
private val CELL_PREFIX = Regex("""^\s*[\[【](シフト|締切)[\]】]\s*""")

/** The short title written inside a day cell (`コンビニ`, `面接`), never a dot. */
internal fun calendarCellLabel(entry: CalendarEntry): String {
    val title = CELL_PREFIX.replace(entry.title, "").trim()
    return title.ifEmpty { entry.workplaceName?.trim().orEmpty() }.ifEmpty { entry.sourceLabelJa() }
}

private const val CELL_MAX_LABELS = 3

/**
 * The month grid shared by Home and the calendar screen (user decision 2026-11-28): each day
 * names its entries in up to three one-line tinted strips instead of colored dots.
 * [selectedDate] is null where a tap navigates instead of selecting (Home).
 */
@Composable
internal fun MonthlyCalendarGrid(
    month: YearMonth,
    selectedDate: LocalDate?,
    today: LocalDate,
    entries: List<CalendarEntry>,
    onSelectDate: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cells = remember(month) { monthGridDays(month) }
    val weeks = remember(cells) { cells.chunked(7) }
    val byDate =
        remember(entries, month) {
            cells.filterNotNull().associateWith { calendarCellOrder(entriesForDate(entries, it)) }
        }
    val dayHeaders = listOf("日", "月", "火", "水", "木", "金", "土")
    val colors = MaterialTheme.colorScheme
    val statusColors = LocalHermesStatusColors.current

    Column(modifier = modifier.fillMaxWidth().testTag("calendar_month_grid")) {
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            dayHeaders.forEachIndexed { index, label ->
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        when (index) {
                            0 -> statusColors.error
                            else -> colors.onSurfaceVariant
                        },
                )
            }
        }
        weeks.forEach { week ->
            HorizontalDivider(color = colors.outlineVariant)
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                week.forEach { date ->
                    if (date == null) {
                        Box(modifier = Modifier.weight(1f).heightIn(min = 74.dp))
                    } else {
                        CalendarDayCell(
                            date = date,
                            items = byDate[date].orEmpty(),
                            selected = date == selectedDate,
                            today = date == today,
                            onClick = { onSelectDate(date) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

/** Theme-token colors for workplace/shift tags (container, onContainer, accent). Zero hardcoded hexes. */
@Composable
internal fun workplaceColorTokens(colorKey: String?): Triple<Color, Color, Color> {
    val colors = MaterialTheme.colorScheme
    val statusColors = LocalHermesStatusColors.current
    return when (colorKey) {
        "info" -> Triple(statusColors.infoContainer, statusColors.info, statusColors.info)
        "success" -> Triple(statusColors.successContainer, statusColors.success, statusColors.success)
        "warning" -> Triple(statusColors.warningContainer, statusColors.warning, statusColors.warning)
        "error" -> Triple(statusColors.errorContainer, statusColors.error, statusColors.error)
        "tertiary" -> Triple(colors.tertiaryContainer, colors.onTertiaryContainer, colors.tertiary)
        "secondary" -> Triple(colors.secondaryContainer, colors.onSecondaryContainer, colors.secondary)
        "neutral" -> Triple(colors.surfaceContainerHigh, colors.onSurfaceVariant, statusColors.neutral)
        else -> Triple(colors.primaryContainer, colors.onPrimaryContainer, colors.primary)
    }
}

@Composable
private fun CalendarDayCell(
    date: LocalDate,
    items: List<CalendarEntry>,
    selected: Boolean,
    today: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val description =
        buildString {
            append("${date.monthValue}月${date.dayOfMonth}日")
            if (today) append("、今日")
            if (items.isEmpty()) append("、予定なし")
            items.forEach { append("、").append(calendarCellLabel(it)) }
        }
    Column(
        modifier =
            modifier
                .heightIn(min = 74.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = description
                }.padding(horizontal = 1.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val (numberBg, numberFg) =
            when {
                today -> colors.primary to colors.onPrimary
                selected -> colors.primaryContainer to colors.onPrimaryContainer
                else -> Color.Transparent to colors.onSurface
            }
        Box(
            modifier =
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(numberBg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = date.dayOfMonth.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (today || selected) FontWeight.SemiBold else FontWeight.Normal,
                color = numberFg,
                maxLines = 1,
            )
        }
        items.take(CELL_MAX_LABELS).forEach { entry ->
            val (bg, fg) =
                when {
                    entry.isDeadline -> colors.errorContainer to colors.onErrorContainer
                    entry.isShift -> {
                        val (cBg, cFg, _) = workplaceColorTokens(entry.colorKey)
                        cBg to cFg
                    }
                    else -> colors.secondaryContainer to colors.onSecondaryContainer
                }
            Text(
                text = calendarCellLabel(entry),
                fontSize = 10.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                color = fg,
                textDecoration = if (entry.completed) TextDecoration.LineThrough else null,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(bg)
                        .padding(horizontal = 3.dp),
            )
        }
        val rest = items.size - CELL_MAX_LABELS
        if (rest > 0) {
            Text(
                text = "+$rest",
                fontSize = 10.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.End,
            )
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
    val statusColors = LocalHermesStatusColors.current
    val timeText = formatTimeRangeForDate(entry, date)
    val prefix = if (showDatePrefix) "${date.monthValue}/${date.dayOfMonth} " else ""
    val shiftMeta = formatShiftMeta(entry)
    val syncedTag = if (entry.googleEventId != null && entry.source != "google") " · Google同期済" else ""
    val shiftTint = if (entry.isShift) workplaceColorTokens(entry.colorKey).third else MaterialTheme.colorScheme.primary
    CompactListRow(
        onClick = onClick,
        leading = {
            Icon(
                imageVector =
                    when {
                        entry.isShift -> Icons.Outlined.WorkOutline
                        entry.isDeadline -> Icons.Outlined.Flag
                        else -> Icons.Outlined.Event
                    },
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint =
                    when {
                        entry.isShift -> shiftTint
                        entry.isDeadline -> statusColors.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        },
        trailing = {
            StatusBadge(
                text = entry.sourceLabelJa(),
                status =
                    when {
                        entry.isDeadline -> StatusBadgeType.ERROR
                        entry.isShift -> StatusBadgeType.INFO
                        else -> StatusBadgeType.NEUTRAL
                    },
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
            text = "$prefix$timeText$syncedTag",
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

/**
 * Only the calendar body on Home (user decision 2026-11-28): a compact month header and the
 * shared grid. Tapping a day opens the calendar screen on that day; no day list on Home.
 */
@Composable
internal fun HomeMonthCalendar(
    source: HomeCalendarSource,
    visible: Boolean,
    onOpenDate: (LocalDate?) -> Unit,
    onOpenPayroll: () -> Unit,
    first: Boolean,
) {
    val coroutine = rememberCoroutineScope()
    val today = currentJstDate()
    val month = source.activeMonth
    val entries = source.entries

    fun show(target: YearMonth) {
        coroutine.launch { source.loadMonth(target, visible) }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(top = if (first) 0.dp else 8.dp).testTag("home_calendar_section")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { show(month.minusMonths(1)) }, modifier = Modifier.testTag("home_calendar_prev")) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "前の月")
            }
            Text(
                text = formatMonthTitleJa(month),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                modifier = Modifier.testTag("home_calendar_month"),
            )
            IconButton(onClick = { show(month.plusMonths(1)) }, modifier = Modifier.testTag("home_calendar_next")) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "次の月")
            }
            Spacer(Modifier.weight(1f))
            if (month != YearMonth.from(today)) {
                TextButton(onClick = { show(YearMonth.from(today)) }, modifier = Modifier.testTag("home_calendar_today")) {
                    Text("今日")
                }
            }
            TextButton(onClick = onOpenPayroll, modifier = Modifier.testTag("home_open_payroll_button")) {
                Text("給与")
            }
            TextButton(onClick = { onOpenDate(null) }, modifier = Modifier.testTag("home_calendar_open_button")) {
                Text("開く")
            }
        }
        MonthlyCalendarGrid(
            month = month,
            selectedDate = null,
            today = today,
            entries = entries,
            onSelectDate = { onOpenDate(it) },
        )
        val failure = source.failure
        if (failure != null && source.month == null) {
            InlineNotice(
                text =
                    if (failure is HomeFailure.ServerOutdated) {
                        "hermes_calendar プラグイン導入後に予定を表示できます。"
                    } else {
                        "予定を読み込めませんでした。端末の予定だけを表示しています。"
                    },
                actionLabel = "再試行",
                onAction = { show(month) },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
