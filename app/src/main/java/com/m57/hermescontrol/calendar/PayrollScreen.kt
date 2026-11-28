package com.m57.hermescontrol.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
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
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.CompactListRow
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.HermesSecondaryIndicator
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SectionHeader
import com.m57.hermescontrol.ui.common.StatusBadge
import com.m57.hermescontrol.ui.common.StatusBadgeType
import kotlinx.coroutines.launch
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt

private val ANNUAL_CAPS = listOf(1_030_000, 1_060_000, 1_230_000, 1_300_000, 1_500_000)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PayrollScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as HermesControlApp
    val auth by AuthManager.contextFlow.collectAsState()
    val epoch by AuthManager.connectionEpoch.collectAsStateWithLifecycle()
    val scope = remember(auth, epoch) { AppScope.connectionKey() }
    val controller = remember(scope, app) { PayrollController(scope, app.homeRepository) }
    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current

    var selectedTab by rememberSaveable(scope) { mutableIntStateOf(0) }
    var editingWorkplace by remember { mutableStateOf<Workplace?>(null) }
    var showCreateWorkplace by remember { mutableStateOf(false) }
    var shiftEditorTarget by remember { mutableStateOf<CalendarEditorTarget?>(null) }
    var showMonthlyTrend by rememberSaveable(scope) { mutableStateOf(false) }

    LaunchedEffect(controller, controller.activeMonth, controller.mode, epoch) {
        controller.load()
    }

    val payroll = controller.payroll
    val today = currentJstDate()
    val currentMonth = YearMonth.from(today)

    HermesScaffold(
        title = { Text("シフト・給与") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = controller.refreshing,
        onRefresh = { coroutine.launch { controller.load(userInitiated = true) } },
        showRefreshAction = false,
        actions = {
            IconButton(
                onClick = { NavigationController.navigateTo(CalendarScreenKey(controller.selectedDate.toString())) },
                modifier = Modifier.testTag("payroll_open_calendar"),
            ) {
                Icon(Icons.Outlined.CalendarMonth, contentDescription = "全体のカレンダーを開く")
            }
            IconButton(
                onClick = {
                    if (selectedTab == 0) {
                        shiftEditorTarget = CalendarEditorTarget.Create(controller.selectedDate, "shift")
                    } else {
                        showCreateWorkplace = true
                    }
                },
                modifier = Modifier.testTag(if (selectedTab == 0) "payroll_add_shift_icon" else "payroll_add_workplace_icon"),
            ) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = if (selectedTab == 0) "シフトを追加" else "勤務先を追加",
                )
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            SecondaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.background,
                indicator = { HermesSecondaryIndicator(selectedTab) },
                modifier = Modifier.fillMaxWidth().testTag("payroll_tabs"),
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("シフト") },
                    modifier = Modifier.testTag("payroll_tab_shifts"),
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("給料・勤務先") },
                    modifier = Modifier.testTag("payroll_tab_payroll"),
                )
            }

            if (controller.loading && payroll == null) {
                LoadingState()
                return@Column
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("payroll_list"),
                contentPadding = PaddingValues(horizontal = spacing.md, vertical = spacing.sm),
            ) {
                controller.failure?.let { failure ->
                    item(key = "payroll_failure") {
                        InlineNotice(
                            text =
                                when (failure) {
                                    HomeFailure.AuthRequired -> "ログインが必要です。"
                                    HomeFailure.NotGated -> "この接続方式では給与データを読み込めません。"
                                    HomeFailure.Offline -> "オフラインのため給与データを取得できませんでした。"
                                    is HomeFailure.ServerOutdated -> "サーバーの hermes_calendar プラグインを更新してください。"
                                    else -> "給与データを読み込めませんでした。"
                                },
                            tone = NoticeTone.Warning,
                            actionLabel = if (failure == HomeFailure.AuthRequired || failure == HomeFailure.NotGated) "接続設定" else "再試行",
                            onAction = {
                                if (failure == HomeFailure.AuthRequired || failure == HomeFailure.NotGated) {
                                    NavigationController.navigateTo(SettingsConnection)
                                } else {
                                    coroutine.launch { controller.load(userInitiated = true) }
                                }
                            },
                        )
                        Spacer(Modifier.height(spacing.sm))
                    }
                }

                // Shared Month Switcher across both tabs
                item(key = "payroll_month_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        IconButton(onClick = { controller.shiftMonth(-1) }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "前の月")
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        ) {
                            Text(
                                text = formatMonthTitleJa(controller.activeMonth),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            if (controller.activeMonth != currentMonth) {
                                TextButton(onClick = { controller.jumpToToday() }) {
                                    Text("今月")
                                }
                            }
                        }
                        IconButton(onClick = { controller.shiftMonth(1) }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "次の月")
                        }
                    }
                }

                if (selectedTab == 0) {
                    // --- TAB 1: シフト（シフト専用カレンダー＋日別入力） ---
                    val calendarShifts = controller.calendarShifts
                    val monthShiftSummary = summarizeEntriesForMonth(controller.activeMonth, calendarShifts)
                    val dayShifts = entriesForDate(calendarShifts, controller.selectedDate)

                    item(key = "shifts_month_summary") {
                        val summaryLine =
                            if (monthShiftSummary.shiftCount == 0 && monthShiftSummary.carryInShiftCount == 0) {
                                "この月のシフトはまだありません"
                            } else {
                                buildList {
                                    add("勤務 ${monthShiftSummary.shiftCount}回")
                                    add("実働 ${formatDurationJa(monthShiftSummary.paidMinutes)}")
                                    if (monthShiftSummary.estimatedYen > 0 || monthShiftSummary.unpricedShiftCount < monthShiftSummary.shiftCount) {
                                        add("概算 ${formatYenJa(monthShiftSummary.estimatedYen)}")
                                    }
                                }.joinToString(" · ")
                            }
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = spacing.xs).testTag("payroll_shifts_summary"),
                        )
                    }

                    item(key = "shifts_calendar_grid") {
                        MonthlyCalendarGrid(
                            month = controller.activeMonth,
                            selectedDate = controller.selectedDate,
                            today = today,
                            entries = calendarShifts,
                            onSelectDate = controller::selectDate,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(top = spacing.sm),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }

                    item(key = "shifts_selected_day_header") {
                        SectionHeader(
                            title = formatDateHeaderJa(controller.selectedDate),
                            contentPadding = PaddingValues(top = spacing.md, bottom = spacing.xs),
                            trailing = {
                                TextButton(
                                    onClick = {
                                        shiftEditorTarget = CalendarEditorTarget.Create(controller.selectedDate, "shift")
                                    },
                                    modifier = Modifier.testTag("payroll_add_shift_selected_day"),
                                ) {
                                    Text("シフトを追加")
                                }
                            },
                        )
                    }

                    if (dayShifts.isEmpty()) {
                        item(key = "shifts_selected_day_empty") {
                            Text(
                                text = "この日のシフトはありません",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = spacing.md),
                            )
                        }
                    } else {
                        items(dayShifts, key = { "pday:${it.id}" }) { entry ->
                            CalendarEntryRow(
                                entry = entry,
                                date = controller.selectedDate,
                                onClick = { shiftEditorTarget = CalendarEditorTarget.Edit(entry) },
                            )
                        }
                    }
                } else {
                    // --- TAB 2: 給料・勤務先 ---
                    item(key = "payroll_mode_chips") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = spacing.sm),
                            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilterChip(
                                selected = controller.mode == "calendar",
                                onClick = { controller.selectMode("calendar") },
                                label = { Text("暦月（1日〜末日）") },
                                border = null,
                                modifier = Modifier.testTag("payroll_mode_calendar"),
                            )
                            FilterChip(
                                selected = controller.mode == "cutoff",
                                onClick = { controller.selectMode("cutoff") },
                                label = { Text("締め日基準") },
                                border = null,
                                modifier = Modifier.testTag("payroll_mode_cutoff"),
                            )
                        }
                    }

                    if (payroll != null) {
                        val totals = payroll.monthTotals
                        item(key = "payroll_hero") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "見込み支給額",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = formatYenJa(totals.totalYen),
                                    style = MaterialTheme.typography.displaySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.testTag("payroll_total_yen"),
                                )
                                val primaryMeta =
                                    buildList {
                                        add("給与 ${formatYenJa(totals.wageYen)}")
                                        if (totals.adjustmentsYen != 0) {
                                            val s = if (totals.adjustmentsYen > 0) "+" else "-"
                                            add("手当/天引 $s${formatYenJa(abs(totals.adjustmentsYen))}")
                                        }
                                        if (totals.transportYen > 0) add("交通費 ${formatYenJa(totals.transportYen)}")
                                        add("勤務 ${totals.shiftCount}回")
                                        add("実働 ${formatDurationJa(totals.paidMinutes)}")
                                    }.joinToString(" · ")
                                Text(
                                    text = primaryMeta,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (totals.nightMinutes > 0 || totals.overtimeMinutes > 0) {
                                    val extraMeta =
                                        buildList {
                                            if (totals.nightMinutes > 0) add("うち深夜 ${formatDurationJa(totals.nightMinutes)}")
                                            if (totals.overtimeMinutes > 0) add("残業 ${formatDurationJa(totals.overtimeMinutes)}")
                                        }.joinToString(" · ")
                                    Text(
                                        text = extraMeta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }

                        if (payroll.workplaceBreakdown.isNotEmpty()) {
                            item(key = "payroll_breakdown_header") {
                                SectionHeader(
                                    title = "勤務先別の内訳",
                                    contentPadding = PaddingValues(top = spacing.md, bottom = spacing.xs),
                                )
                            }
                            items(payroll.workplaceBreakdown, key = { "wp_bd:${it.workplaceId ?: it.workplaceName}" }) { bd ->
                                WorkplaceBreakdownRow(bd)
                            }
                        }

                        val annual = payroll.annual
                        item(key = "payroll_annual") {
                            val ratio =
                                if (annual.capYen > 0) {
                                    (annual.ytdWageYen.toFloat() / annual.capYen.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            val barColor =
                                when {
                                    annual.ytdWageYen >= annual.capYen -> statusColors.error
                                    ratio >= 0.85f -> statusColors.warning
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            SectionHeader(
                                title = "${annual.year}年 年収の壁トラッカー",
                                contentPadding = PaddingValues(top = spacing.lg, bottom = spacing.xs),
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(bottom = spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(spacing.xs),
                            ) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                                    ANNUAL_CAPS.forEach { cap ->
                                        FilterChip(
                                            selected = annual.capYen == cap,
                                            onClick = { coroutine.launch { controller.updateAnnualCap(cap) } },
                                            label = { Text("${cap / 10_000}万") },
                                            border = null,
                                            enabled = !controller.saving,
                                        )
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    color = barColor,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "累計給与 ${formatYenJa(annual.ytdWageYen)}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text =
                                            if (annual.remainingYtdYen >= 0) {
                                                "残り ${formatYenJa(annual.remainingYtdYen)}"
                                            } else {
                                                "超過 ${formatYenJa(-annual.remainingYtdYen)}"
                                            },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (annual.remainingYtdYen < 0) statusColors.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "予定込み見込み ${formatYenJa(annual.plannedWageYen)}（交通費込み ${formatYenJa(annual.plannedTotalYen)}）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "※ 扶養・壁判定は非課税の交通費を除いた給与額ベースで算出しています。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            if (annual.months.any { it.shiftCount > 0 }) {
                                HomeFoldRow(
                                    label = "${annual.year}年の月別推移",
                                    expanded = showMonthlyTrend,
                                    onToggle = { showMonthlyTrend = !showMonthlyTrend },
                                )
                                if (showMonthlyTrend) {
                                    annual.months.filter { it.shiftCount > 0 }.forEach { pt ->
                                        CompactListRow(
                                            trailing = {
                                                Text(
                                                    text = formatYenJa(pt.totalYen),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            },
                                        ) {
                                            Text(
                                                text = "${pt.month.takeLast(2).toIntOrNull() ?: pt.month}月",
                                                style = MaterialTheme.typography.bodyLarge,
                                            )
                                            Text(
                                                text =
                                                    buildList {
                                                        add("勤務 ${pt.shiftCount}回")
                                                        add(formatDurationJa(pt.paidMinutes))
                                                        if (pt.transportYen > 0) add("交通費 ${formatYenJa(pt.transportYen)}")
                                                    }.joinToString(" · "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(top = spacing.sm),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }

                        item(key = "payroll_workplaces_header") {
                            SectionHeader(
                                title = "勤務先プリセット",
                                contentPadding = PaddingValues(top = spacing.md, bottom = spacing.xs),
                                trailing = {
                                    TextButton(
                                        onClick = { showCreateWorkplace = true },
                                        modifier = Modifier.testTag("payroll_add_workplace_button"),
                                    ) {
                                        Text("勤務先を追加")
                                    }
                                },
                            )
                        }
                        if (payroll.workplaces.isEmpty()) {
                            item(key = "payroll_workplaces_empty") {
                                Text(
                                    text = "勤務先を登録すると、シフト追加時に時給・日給・深夜割増・交通費・給料日が自動で計算されます。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = spacing.sm),
                                )
                            }
                        } else {
                            items(payroll.workplaces, key = { "wp:${it.id}" }) { wp ->
                                WorkplacePresetRow(
                                    workplace = wp,
                                    onClick = { editingWorkplace = wp },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    shiftEditorTarget?.let { target ->
        CalendarEditorSheet(
            target = target,
            saving = controller.saving,
            workplaces = payroll?.workplaces.orEmpty(),
            shiftOnly = true,
            onSave = controller::saveEntry,
            onDelete = controller::deleteEntry,
            onDismiss = { shiftEditorTarget = null },
        )
    }

    if (showCreateWorkplace) {
        WorkplaceEditorSheet(
            existing = null,
            saving = controller.saving,
            onSave = controller::saveWorkplace,
            onDelete = controller::deleteWorkplace,
            onDismiss = { showCreateWorkplace = false },
        )
    }
    editingWorkplace?.let { wp ->
        WorkplaceEditorSheet(
            existing = wp,
            saving = controller.saving,
            onSave = controller::saveWorkplace,
            onDelete = controller::deleteWorkplace,
            onDismiss = { editingWorkplace = null },
        )
    }
}

private fun formatShortPaydayJa(paydayDate: String?): String? {
    if (paydayDate.isNullOrBlank() || paydayDate.length < 10) return null
    val m = paydayDate.substring(5, 7).toIntOrNull() ?: return null
    val d = paydayDate.substring(8, 10).toIntOrNull() ?: return null
    return "給料日 $m/$d"
}

@Composable
private fun WorkplaceBreakdownRow(bd: WorkplacePayrollBreakdown) {
    val (_, _, accent) = workplaceColorTokens(bd.colorKey)
    val bonuses =
        buildList {
            if (bd.nightBonusYen > 0) add("深夜+${formatYenJa(bd.nightBonusYen)}")
            if (bd.overtimeBonusYen > 0) add("残業+${formatYenJa(bd.overtimeBonusYen)}")
            if (bd.weekendBonusYen > 0) add("休日+${formatYenJa(bd.weekendBonusYen)}")
            if (bd.adjustmentsYen != 0) {
                val s = if (bd.adjustmentsYen > 0) "+" else "-"
                add("手当/天引 $s${formatYenJa(abs(bd.adjustmentsYen))}")
            }
            if (bd.transportYen > 0) {
                val suffix = when {
                    bd.transportMode == "monthly" -> "（月額）"
                    bd.transportCapped -> "（上限）"
                    else -> ""
                }
                add("交通費${formatYenJa(bd.transportYen)}$suffix")
            }
            formatShortPaydayJa(bd.paydayDate)?.let { add(it) }
        }
    CompactListRow(
        leading = {
            Box(
                modifier =
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accent),
            )
        },
        trailing = {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatYenJa(bd.totalYen),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                StatusBadge(
                    text = if (bd.isOneOff) "単発" else formatCutoffDayJa(bd.cutoffDay),
                    status = if (bd.isOneOff) StatusBadgeType.INFO else StatusBadgeType.NEUTRAL,
                )
            }
        },
    ) {
        Text(
            text = bd.workplaceName,
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = "${bd.shiftCount}回 · ${formatDurationJa(bd.paidMinutes)}（${bd.periodStart.takeLast(5)}〜${bd.periodEnd.takeLast(5)}）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (bonuses.isNotEmpty()) {
            Text(
                text = bonuses.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WorkplacePresetRow(
    workplace: Workplace,
    onClick: () -> Unit,
) {
    val (_, _, accent) = workplaceColorTokens(workplace.colorKey)
    val rate = workplace.effectiveRateForDate(currentJstDate().toString())
    val meta =
        buildList {
            if (rate.payType == "daily" && rate.dailyYen != null) {
                add("日給 ${formatYenJa(rate.dailyYen)}")
            } else {
                add("時給 ${formatYenJa(rate.hourlyYen)}")
            }
            if (workplace.wageRates.isNotEmpty()) add("改定${workplace.wageRates.size}件")
            if (workplace.breakRules.isNotEmpty()) add("休憩ルール${workplace.breakRules.size}段階")
            if (rate.payType != "daily" && rate.nightMultiplier > 1.0 && rate.nightBonusMode == "percent") {
                add("深夜+${((rate.nightMultiplier - 1.0) * 100.0).roundToInt()}%")
            } else if (rate.payType != "daily" && rate.nightBonusMode == "yen" && rate.nightBonusYen > 0) {
                add("深夜+${rate.nightBonusYen}円")
            }
            if (rate.weekendBonusYen > 0) add("休日+${rate.weekendBonusYen}円")
            if (rate.transportYen > 0) {
                add("交通費 ${if (rate.transportMode == "monthly") "月額" else ""}${formatYenJa(rate.transportYen)}")
            }
            add(formatCutoffDayJa(workplace.cutoffDay))
            add(formatPaydayRuleJa(workplace.paydayMonthOffset, workplace.paydayDay, workplace.paydayHolidayShift))
        }.joinToString(" · ")
    CompactListRow(
        onClick = onClick,
        leading = {
            Box(
                modifier =
                    Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(accent),
            )
        },
        trailing = { HomeChevron() },
    ) {
        Text(text = workplace.name, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
