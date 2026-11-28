package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SectionHeader
import com.m57.hermescontrol.ui.common.StatusBadge
import com.m57.hermescontrol.ui.common.StatusBadgeType
import kotlinx.coroutines.launch

private val ANNUAL_CAPS = listOf(1_030_000, 1_060_000, 1_230_000, 1_300_000, 1_500_000)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PayrollScreen() {
    val auth by AuthManager.contextFlow.collectAsState()
    val epoch by AuthManager.connectionEpoch.collectAsStateWithLifecycle()
    val scope = remember(auth, epoch) { AppScope.connectionKey() }
    val controller = remember(scope) { PayrollController(scope) }
    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current

    var editingWorkplace by remember { mutableStateOf<Workplace?>(null) }
    var showCreateWorkplace by remember { mutableStateOf(false) }
    var showMonthlyTrend by rememberSaveable(scope) { mutableStateOf(false) }

    LaunchedEffect(controller, controller.activeMonth, controller.mode, epoch) {
        controller.load()
    }

    val payroll = controller.payroll

    HermesScaffold(
        title = { Text("シフト・給与") },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        isRefreshing = controller.refreshing,
        onRefresh = { coroutine.launch { controller.load(userInitiated = true) } },
        showRefreshAction = false,
        actions = {
            IconButton(
                onClick = { NavigationController.navigateTo(CalendarScreenKey()) },
                modifier = Modifier.testTag("payroll_open_calendar"),
            ) {
                Icon(Icons.Outlined.CalendarMonth, contentDescription = "カレンダーを開く")
            }
            IconButton(
                onClick = { showCreateWorkplace = true },
                modifier = Modifier.testTag("payroll_add_workplace_icon"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "勤務先を追加")
            }
        },
    ) {
        if (controller.loading && payroll == null) {
            LoadingState()
            return@HermesScaffold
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

            // Month switcher & aggregation mode
            item(key = "payroll_month_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = { controller.shiftMonth(-1) }) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "前の月")
                    }
                    Text(
                        text = formatMonthTitleJa(controller.activeMonth),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    IconButton(onClick = { controller.shiftMonth(1) }) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "次の月")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = controller.mode == "calendar",
                        onClick = { controller.selectMode("calendar") },
                        label = { Text("暦月（1日〜末日）") },
                        modifier = Modifier.testTag("payroll_mode_calendar"),
                    )
                    FilterChip(
                        selected = controller.mode == "cutoff",
                        onClick = { controller.selectMode("cutoff") },
                        label = { Text("締め日基準") },
                        modifier = Modifier.testTag("payroll_mode_cutoff"),
                    )
                }
            }

            // Hero Monthly Summary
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

                // Breakdown by workplace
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

                // Annual income wall tracker
                val annual = payroll.annual
                item(key = "payroll_annual") {
                    val ratio = if (annual.capYen > 0) (annual.ytdWageYen.toFloat() / annual.capYen.toFloat()).coerceIn(0f, 1f) else 0f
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
                                val label = "${cap / 10_000}万"
                                FilterChip(
                                    selected = annual.capYen == cap,
                                    onClick = { coroutine.launch { controller.updateAnnualCap(cap) } },
                                    label = { Text(label) },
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

                // Workplace Presets CRUD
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
                            text = "勤務先を登録すると、カレンダーでシフト追加時に時給・深夜割増・交通費が自動で入力されます。",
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

@Composable
private fun WorkplaceBreakdownRow(bd: WorkplacePayrollBreakdown) {
    val bonuses =
        buildList {
            if (bd.nightBonusYen > 0) add("深夜+${formatYenJa(bd.nightBonusYen)}")
            if (bd.overtimeBonusYen > 0) add("残業+${formatYenJa(bd.overtimeBonusYen)}")
            if (bd.weekendBonusYen > 0) add("土日+${formatYenJa(bd.weekendBonusYen)}")
            if (bd.transportYen > 0) add("交通費${formatYenJa(bd.transportYen)}")
        }
    CompactListRow(
        trailing = {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatYenJa(bd.totalYen),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                StatusBadge(
                    text = formatCutoffDayJa(bd.cutoffDay),
                    status = StatusBadgeType.NEUTRAL,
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
    val meta =
        buildList {
            add("時給 ${formatYenJa(workplace.currentEffectiveHourlyYen())}")
            if (workplace.wageRates.isNotEmpty()) add("改定${workplace.wageRates.size}件")
            if (workplace.breakRules.isNotEmpty()) add("休憩ルール${workplace.breakRules.size}段階")
            if (workplace.overtimeThresholdMinutes != 480) {
                add("残業基準 ${formatDurationJa(workplace.overtimeThresholdMinutes)}")
            }
            if (workplace.nightMultiplier > 1.0) add("深夜 ×${workplace.nightMultiplier}")
            if (workplace.weekendBonusYen > 0) add("土日 +${workplace.weekendBonusYen}円")
            if (workplace.transportYen > 0) add("交通費 ${formatYenJa(workplace.transportYen)}")
            add(formatCutoffDayJa(workplace.cutoffDay))
        }.joinToString(" · ")
    CompactListRow(
        onClick = onClick,
        leading = {
            Icon(
                imageVector = Icons.Outlined.WorkOutline,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary,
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
