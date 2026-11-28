package com.m57.hermescontrol.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SectionHeader
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.YearMonth
import kotlin.math.roundToInt

/** One editable break rule; text so a half-typed number survives recomposition. */
@Serializable
internal data class BreakRuleDraft(
    val minShift: String = "",
    val breakMinutes: String = "",
)

private val editorJson = Json { ignoreUnknownKeys = true }

private val breakDraftSaver =
    Saver<List<BreakRuleDraft>, String>(
        save = { editorJson.encodeToString(it) },
        restore = { runCatching { editorJson.decodeFromString<List<BreakRuleDraft>>(it) }.getOrDefault(emptyList()) },
    )

private val wageRateSaver =
    Saver<List<WageRateEntry>, String>(
        save = { editorJson.encodeToString(it) },
        restore = { runCatching { editorJson.decodeFromString<List<WageRateEntry>>(it) }.getOrDefault(emptyList()) },
    )

private val intListSaver =
    Saver<List<Int>, String>(
        save = { editorJson.encodeToString(it) },
        restore = { runCatching { editorJson.decodeFromString<List<Int>>(it) }.getOrDefault(listOf(5, 6)) },
    )

private val MONTH_PATTERN = Regex("""^\d{4}-(0[1-9]|1[0-2])$""")
private val DATE_PATTERN = Regex("""^\d{4}-\d{2}-\d{2}$""")
private val WEEKDAY_SHORT_LABELS = listOf("月", "火", "水", "木", "金", "土", "日")

/** Labor-standards preset: over 6h → 45 minutes, over 8h → 60 minutes. */
internal val STATUTORY_BREAK_RULES = listOf(BreakRule(361, 45), BreakRule(481, 60))

/** Parsed, sorted rules, or an error message for the first invalid row. Blank rows are ignored. */
internal fun parseBreakRuleDrafts(drafts: List<BreakRuleDraft>): Result<List<BreakRule>> {
    val rules = mutableListOf<BreakRule>()
    drafts.forEachIndexed { index, draft ->
        if (draft.minShift.isBlank() && draft.breakMinutes.isBlank()) return@forEachIndexed
        val min = draft.minShift.trim().toIntOrNull()
        val brk = draft.breakMinutes.trim().toIntOrNull()
        if (min == null || brk == null || min !in 1..1440 || brk !in 0..min) {
            return Result.failure(IllegalArgumentException("休憩ルール${index + 1}行目の分数を確認してください"))
        }
        rules += BreakRule(min, brk)
    }
    if (rules.map { it.minShiftMinutes }.distinct().size != rules.size) {
        return Result.failure(IllegalArgumentException("休憩ルールに同じ勤務時間が重複しています"))
    }
    return Result.success(rules.sortedBy { it.minShiftMinutes })
}

private fun shiftThresholdLabel(minutes: Int): String =
    if (minutes % 60 == 1) "${formatDurationJa(minutes - 1)}超（${minutes}分〜）" else "${formatDurationJa(minutes)}以上"

internal fun multiplierToPercentText(multiplier: Double?): String {
    val pct = (((multiplier ?: 1.25) - 1.0) * 100.0).roundToInt().coerceAtLeast(0)
    return if (pct > 0) pct.toString() else "25"
}

internal fun percentTextToMultiplier(text: String, fallback: Double = 1.25): Result<Double> {
    val pct =
        text.trim().toDoubleOrNull()
            ?: return Result.failure(IllegalArgumentException("割増率（%）は数値で入力してください"))
    if (pct !in 0.0..500.0) {
        return Result.failure(IllegalArgumentException("割増率は0〜500%の範囲で入力してください"))
    }
    return Result.success(((1.0 + pct / 100.0) * 1000.0).roundToInt() / 1000.0)
}

@Composable
internal fun WorkplaceColorChip(
    option: WorkplaceColorOption,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val (_, _, accent) = workplaceColorTokens(option.key)
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        border = null,
        leadingIcon = {
            Box(
                modifier =
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accent),
            )
        },
        label = { Text(option.label) },
    )
}

@Composable
internal fun ProgressiveSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

private fun summarizeWageRateJa(
    rate: WageRateEntry,
    base: Workplace?,
): String {
    val payType = rate.payType ?: base?.payType ?: "hourly"
    val parts = mutableListOf<String>()
    if (payType == "daily") {
        val d = rate.dailyYen ?: base?.dailyYen
        parts.add(if (d != null) "日給 ${formatYenJa(d)}" else "日給")
    } else {
        parts.add("時給 ${formatYenJa(rate.hourlyYen)}")
    }
    rate.transportYen?.let { t ->
        val tm = rate.transportMode ?: base?.transportMode ?: "daily"
        parts.add("交通費 ${if (tm == "monthly") "月額" else "1日"}${formatYenJa(t)}")
    }
    if ((rate.weekendBonusYen ?: 0) > 0) parts.add("休日+${rate.weekendBonusYen}円")
    if (rate.overtimeThresholdMinutes != null) parts.add("残業 ${formatDurationJa(rate.overtimeThresholdMinutes)}〜")
    if (rate.note.isNotBlank()) parts.add(rate.note)
    return parts.joinToString(" · ")
}

private enum class NightWindowTarget { START, END }

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun WorkplaceEditorSheet(
    existing: Workplace?,
    saving: Boolean,
    onSave: suspend (existingId: String?, request: WorkplaceRequest) -> Result<Workplace>,
    onDelete: suspend (id: String) -> Result<Unit>,
    onDismiss: () -> Unit,
) {
    val sheetKey = existing?.id ?: "new_workplace"
    var name by rememberSaveable(sheetKey) { mutableStateOf(existing?.name.orEmpty()) }
    var colorKey by rememberSaveable(sheetKey) { mutableStateOf(existing?.colorKey ?: "primary") }
    var payType by rememberSaveable(sheetKey) { mutableStateOf(existing?.payType ?: "hourly") }
    var hourlyText by rememberSaveable(sheetKey) {
        mutableStateOf(
            if (existing == null) "1200" else if (existing.payType == "hourly") existing.hourlyYen.toString() else "1200",
        )
    }
    var dailyText by rememberSaveable(sheetKey) { mutableStateOf(existing?.dailyYen?.toString().orEmpty()) }

    var transportMode by rememberSaveable(sheetKey) { mutableStateOf(existing?.transportMode ?: "daily") }
    var transportText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.transportYen?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var transportCapEnabled by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.transportMonthlyCapYen != null)
    }
    var transportCapText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.transportMonthlyCapYen?.toString().orEmpty())
    }

    var cutoffDayText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.cutoffDay?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var paydayMonthOffset by rememberSaveable(sheetKey) { mutableStateOf(existing?.paydayMonthOffset ?: 1) }
    var paydayDayText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.paydayDay?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var paydayHolidayShift by rememberSaveable(sheetKey) { mutableStateOf(existing?.paydayHolidayShift ?: "none") }

    // Progressive ON/OFF allowance switches
    var holidayEnabled by rememberSaveable(sheetKey) {
        mutableStateOf((existing?.weekendBonusYen ?: 0) > 0)
    }
    var weekendBonusText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.weekendBonusYen?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var holidayDays by rememberSaveable(sheetKey, stateSaver = intListSaver) {
        mutableStateOf(existing?.holidayDays ?: listOf(5, 6))
    }
    var holidayIncludeJp by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.holidayIncludeJpHolidays ?: false)
    }

    var nightEnabled by rememberSaveable(sheetKey) {
        mutableStateOf(
            if (existing == null) {
                true
            } else if (existing.nightBonusMode == "yen") {
                existing.nightBonusYen > 0
            } else {
                existing.nightMultiplier > 1.0
            },
        )
    }
    var nightBonusMode by rememberSaveable(sheetKey) { mutableStateOf(existing?.nightBonusMode ?: "percent") }
    var nightPercentText by rememberSaveable(sheetKey) { mutableStateOf(multiplierToPercentText(existing?.nightMultiplier)) }
    var nightYenText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.nightBonusYen?.takeIf { it > 0 }?.toString() ?: "300")
    }
    var nightStartText by rememberSaveable(sheetKey) {
        mutableStateOf(formatMinuteOfDay(existing?.nightStartMinute ?: 1320))
    }
    var nightEndText by rememberSaveable(sheetKey) {
        mutableStateOf(formatMinuteOfDay(existing?.nightEndMinute ?: 300))
    }

    var holidayNightEnabled by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.holidayNightEnabled ?: false)
    }
    var hnBonusMode by rememberSaveable(sheetKey) { mutableStateOf(existing?.holidayNightBonusMode ?: "percent") }
    var hnPercentText by rememberSaveable(sheetKey) {
        mutableStateOf(multiplierToPercentText(existing?.holidayNightMultiplier ?: 1.35))
    }
    var hnYenText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.holidayNightBonusYen?.toString() ?: "400")
    }

    var overtimeEnabled by rememberSaveable(sheetKey) {
        mutableStateOf(
            if (existing == null) {
                true
            } else if (existing.overtimeBonusMode == "yen") {
                existing.overtimeBonusYen > 0
            } else {
                existing.overtimeMultiplier > 1.0
            },
        )
    }
    val initOtMin = existing?.overtimeThresholdMinutes ?: 480
    var otHoursText by rememberSaveable(sheetKey) { mutableStateOf((initOtMin / 60).toString()) }
    var otMinsText by rememberSaveable(sheetKey) { mutableStateOf((initOtMin % 60).toString()) }
    var otBonusMode by rememberSaveable(sheetKey) { mutableStateOf(existing?.overtimeBonusMode ?: "percent") }
    var otPercentText by rememberSaveable(sheetKey) { mutableStateOf(multiplierToPercentText(existing?.overtimeMultiplier)) }
    var otYenText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.overtimeBonusYen?.takeIf { it > 0 }?.toString() ?: "300")
    }

    var breakSectionEnabled by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing?.breakRules?.isNotEmpty() == true || (existing?.defaultBreakMinutes ?: 0) > 0,
        )
    }
    var breakText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.defaultBreakMinutes?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var breakDrafts by rememberSaveable(sheetKey, stateSaver = breakDraftSaver) {
        mutableStateOf(
            existing?.breakRules.orEmpty().map {
                BreakRuleDraft(it.minShiftMinutes.toString(), it.breakMinutes.toString())
            },
        )
    }

    var wageRates by rememberSaveable(sheetKey, stateSaver = wageRateSaver) {
        mutableStateOf(existing?.wageRates.orEmpty().sortedBy { it.effectiveFrom })
    }
    var editingRevision by remember { mutableStateOf<WageRateEntry?>(null) }
    var showCreateRevision by remember { mutableStateOf(false) }

    var activeNightPicker by remember { mutableStateOf<NightWindowTarget?>(null) }
    var submitError by remember(sheetKey) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember(sheetKey) { mutableStateOf(false) }

    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val focusManager = LocalFocusManager.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    fun currentOtThresholdMinutes(): Result<Int> {
        if (payType == "daily" || !overtimeEnabled) return Result.success(480)
        val h = otHoursText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("残業の適用時間（時）を入力してください"))
        val m = otMinsText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        if (m !in 0..59) return Result.failure(IllegalArgumentException("残業の適用時間（分）は0〜59で入力してください"))
        val total = h * 60 + m
        if (total !in 1..1440) return Result.failure(IllegalArgumentException("残業の適用時間は1分〜24時間の範囲で入力してください"))
        return Result.success(total)
    }

    fun validate(): Result<WorkplaceRequest> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("勤務先名を入力してください"))

        val hourly =
            if (payType == "daily") {
                hourlyText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
            } else {
                val parsed =
                    hourlyText.trim().toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("時給は整数で入力してください"))
                if (parsed < 0) return Result.failure(IllegalArgumentException("時給は0円以上で入力してください"))
                parsed
            }
        val daily =
            if (payType == "daily") {
                val parsed =
                    dailyText.trim().toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("日給は整数で入力してください"))
                if (parsed < 0) return Result.failure(IllegalArgumentException("日給は0円以上で入力してください"))
                parsed
            } else {
                null
            }

        val transport =
            transportText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
                ?: if (transportText.isBlank()) 0 else return Result.failure(IllegalArgumentException("交通費は整数で入力してください"))
        if (transport < 0) return Result.failure(IllegalArgumentException("交通費は0円以上で入力してください"))

        val transportCap =
            if (transportMode == "daily" && transportCapEnabled && transportCapText.isNotBlank()) {
                val parsed =
                    transportCapText.trim().toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("交通費の月額上限は整数で入力してください"))
                if (parsed < 0) return Result.failure(IllegalArgumentException("交通費の月額上限は0円以上で入力してください"))
                parsed
            } else {
                null
            }

        val cutoffDay =
            if (cutoffDayText.isBlank()) {
                0
            } else {
                cutoffDayText.trim().toIntOrNull()?.takeIf { it in 1..28 }
                    ?: return Result.failure(IllegalArgumentException("締め日は空欄（末日）または1〜28日で入力してください"))
            }

        val paydayDay =
            if (paydayDayText.isBlank()) {
                0
            } else {
                paydayDayText.trim().toIntOrNull()?.takeIf { it in 1..31 }
                    ?: return Result.failure(IllegalArgumentException("給料日は空欄（末日）または1〜31日で入力してください"))
            }

        val weekendBonus =
            if (!holidayEnabled) {
                0
            } else if (weekendBonusText.isBlank()) {
                0
            } else {
                weekendBonusText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("休日加算額は0以上の整数で入力してください"))
            }

        val effNightStart =
            if (payType == "daily" || !nightEnabled) {
                1320
            } else {
                parseMinuteOfDay(nightStartText)
                    ?: return Result.failure(IllegalArgumentException("深夜開始時刻は HH:MM 形式で入力してください"))
            }
        val effNightEnd =
            if (payType == "daily" || !nightEnabled) {
                300
            } else {
                parseMinuteOfDay(nightEndText)
                    ?: return Result.failure(IllegalArgumentException("深夜終了時刻は HH:MM 形式で入力してください"))
            }

        val effNightMult: Double
        val effNightYen: Int
        if (payType == "daily" || !nightEnabled) {
            effNightMult = 1.0
            effNightYen = 0
        } else if (nightBonusMode == "yen") {
            effNightMult = 1.25
            effNightYen =
                nightYenText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("深夜加算額（円）は0以上の整数で入力してください"))
        } else {
            effNightMult = percentTextToMultiplier(nightPercentText).getOrElse { return Result.failure(it) }
            effNightYen = 0
        }

        val effHnEnabled = payType != "daily" && holidayEnabled && nightEnabled && holidayNightEnabled
        val effHnMult: Double?
        val effHnYen: Int?
        if (!effHnEnabled) {
            effHnMult = null
            effHnYen = null
        } else if (hnBonusMode == "yen") {
            effHnMult = null
            effHnYen =
                hnYenText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("休日深夜加算額（円）は0以上の整数で入力してください"))
        } else {
            effHnMult = percentTextToMultiplier(hnPercentText).getOrElse { return Result.failure(it) }
            effHnYen = null
        }

        val otThreshold = currentOtThresholdMinutes().getOrElse { return Result.failure(it) }
        val effOtMult: Double
        val effOtYen: Int
        if (payType == "daily" || !overtimeEnabled) {
            effOtMult = 1.0
            effOtYen = 0
        } else if (otBonusMode == "yen") {
            effOtMult = 1.25
            effOtYen =
                otYenText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("残業加算額（円）は0以上の整数で入力してください"))
        } else {
            effOtMult = percentTextToMultiplier(otPercentText).getOrElse { return Result.failure(it) }
            effOtYen = 0
        }

        val rules =
            if (!breakSectionEnabled) {
                emptyList()
            } else {
                parseBreakRuleDrafts(breakDrafts).getOrElse { return Result.failure(it) }
            }
        val defaultBreak =
            if (!breakSectionEnabled || breakText.isBlank()) {
                0
            } else {
                breakText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("標準休憩は0以上の整数で入力してください"))
            }

        return Result.success(
            WorkplaceRequest(
                id = existing?.id,
                name = cleanName,
                hourlyYen = hourly,
                nightMultiplier = effNightMult,
                overtimeMultiplier = effOtMult,
                overtimeThresholdMinutes = otThreshold,
                weekendBonusYen = weekendBonus,
                transportYen = transport,
                defaultBreakMinutes = defaultBreak,
                cutoffDay = cutoffDay,
                colorKey = colorKey,
                payType = payType,
                dailyYen = daily,
                transportMode = transportMode,
                transportMonthlyCapYen = transportCap,
                paydayMonthOffset = paydayMonthOffset,
                paydayDay = paydayDay,
                paydayHolidayShift = paydayHolidayShift,
                holidayDays = holidayDays.sorted().distinct(),
                holidayIncludeJpHolidays = holidayIncludeJp,
                nightStartMinute = effNightStart,
                nightEndMinute = effNightEnd,
                nightBonusMode = if (payType == "daily") "percent" else nightBonusMode,
                nightBonusYen = effNightYen,
                holidayNightEnabled = effHnEnabled,
                holidayNightBonusMode = if (effHnEnabled) hnBonusMode else "percent",
                holidayNightMultiplier = effHnMult,
                holidayNightBonusYen = effHnYen,
                overtimeBonusMode = if (payType == "daily") "percent" else otBonusMode,
                overtimeBonusYen = effOtYen,
                // Explicit lists preserve server clear semantics when all rules are deleted.
                wageRates = ArrayList(wageRates.sortedBy { it.effectiveFrom }),
                breakRules = ArrayList(rules),
            ),
        )
    }

    fun snapshotForNewRevision(): WageRateEntry {
        val latest = wageRates.maxByOrNull { it.effectiveFrom }
        if (latest != null) return latest
        return WageRateEntry(
            effectiveFrom = "",
            hourlyYen = hourlyText.toIntOrNull() ?: existing?.hourlyYen ?: 1200,
            payType = payType,
            dailyYen = dailyText.toIntOrNull() ?: existing?.dailyYen,
            transportMode = transportMode,
            transportYen = transportText.toIntOrNull() ?: 0,
            transportMonthlyCapYen = if (transportMode == "daily" && transportCapEnabled) transportCapText.toIntOrNull() else null,
            weekendBonusYen = if (holidayEnabled) weekendBonusText.toIntOrNull() ?: 0 else 0,
            holidayDays = holidayDays,
            holidayIncludeJpHolidays = holidayIncludeJp,
            nightStartMinute = parseMinuteOfDay(nightStartText) ?: 1320,
            nightEndMinute = parseMinuteOfDay(nightEndText) ?: 300,
            nightBonusMode = nightBonusMode,
            nightMultiplier = if (nightEnabled && nightBonusMode == "percent") percentTextToMultiplier(nightPercentText).getOrNull() ?: 1.25 else 1.0,
            nightBonusYen = if (nightEnabled && nightBonusMode == "yen") nightYenText.toIntOrNull() ?: 0 else 0,
            holidayNightEnabled = holidayEnabled && nightEnabled && holidayNightEnabled,
            holidayNightBonusMode = hnBonusMode,
            holidayNightMultiplier = if (holidayNightEnabled && hnBonusMode == "percent") percentTextToMultiplier(hnPercentText).getOrNull() else null,
            holidayNightBonusYen = if (holidayNightEnabled && hnBonusMode == "yen") hnYenText.toIntOrNull() else null,
            overtimeThresholdMinutes = currentOtThresholdMinutes().getOrNull() ?: 480,
            overtimeBonusMode = otBonusMode,
            overtimeMultiplier = if (overtimeEnabled && otBonusMode == "percent") percentTextToMultiplier(otPercentText).getOrNull() ?: 1.25 else 1.0,
            overtimeBonusYen = if (overtimeEnabled && otBonusMode == "yen") otYenText.toIntOrNull() ?: 0 else 0,
            note = "",
        )
    }

    CalendarFormDialog(
        title = if (existing == null) "勤務先を追加" else "勤務先を編集",
        primaryLabel = if (saving) "保存中…" else if (existing == null) "追加" else "保存",
        primaryEnabled = !saving && name.isNotBlank(),
        onPrimary = {
            validate().fold(
                onSuccess = { req ->
                    coroutine.launch {
                        submitError = null
                        onSave(existing?.id, req).fold(
                            onSuccess = { onDismiss() },
                            onFailure = { err -> submitError = calendarErrorMessage(err) },
                        )
                    }
                },
                onFailure = { err -> submitError = err.message },
            )
        },
        onDismiss = { if (!saving) onDismiss() },
        dismissEnabled = !saving,
        modifier = Modifier.testTag("workplace_editor_sheet"),
    ) {
        submitError?.let { InlineNotice(text = it, tone = NoticeTone.Error) }

        val (textKeys, textActions) = formKeyboard(focusManager)
        val (numberKeys, numberActions) = formKeyboard(focusManager, KeyboardType.Number)

        // --- 1. 基本設定 ---
        HermesTextField(
            value = name,
            onValueChange = {
                name = it
                submitError = null
            },
            label = { Text("勤務先名") },
            placeholder = { Text("例: コンビニ / 塾講師") },
            singleLine = true,
            enabled = !saving,
            keyboardOptions = textKeys,
            keyboardActions = textActions,
            modifier = Modifier.fillMaxWidth().testTag("workplace_name_input"),
        )

        Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text("表示色", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                WORKPLACE_COLOR_OPTIONS.forEach { option ->
                    WorkplaceColorChip(
                        option = option,
                        selected = colorKey == option.key,
                        enabled = !saving,
                        onClick = { colorKey = option.key },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text("給与形態と金額", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                FilterChip(
                    selected = payType == "hourly",
                    onClick = { payType = "hourly"; submitError = null },
                    label = { Text("時給") },
                    border = null,
                    enabled = !saving,
                )
                FilterChip(
                    selected = payType == "daily",
                    onClick = { payType = "daily"; submitError = null },
                    label = { Text("日給") },
                    border = null,
                    enabled = !saving,
                )
            }
            if (payType == "hourly") {
                HermesTextField(
                    value = hourlyText,
                    onValueChange = {
                        hourlyText = it.filter(Char::isDigit)
                        submitError = null
                    },
                    label = { Text("基本時給（円）") },
                    placeholder = { Text("1200") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.fillMaxWidth().testTag("workplace_hourly_input"),
                )
            } else {
                HermesTextField(
                    value = dailyText,
                    onValueChange = {
                        dailyText = it.filter(Char::isDigit)
                        submitError = null
                    },
                    label = { Text("基本日給（円）") },
                    placeholder = { Text("10000") },
                    supportingText = { Text("日給制では深夜・残業の自動時給加算は適用されません") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.fillMaxWidth().testTag("workplace_daily_input"),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text("交通費", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                FilterChip(
                    selected = transportMode == "daily",
                    onClick = { transportMode = "daily"; submitError = null },
                    label = { Text("1日あたり") },
                    border = null,
                    enabled = !saving,
                )
                FilterChip(
                    selected = transportMode == "monthly",
                    onClick = { transportMode = "monthly"; submitError = null },
                    label = { Text("1ヶ月固定") },
                    border = null,
                    enabled = !saving,
                )
            }
            HermesTextField(
                value = transportText,
                onValueChange = {
                    transportText = it.filter(Char::isDigit)
                    submitError = null
                },
                label = { Text(if (transportMode == "monthly") "月額交通費（円）" else "1回の交通費（円）") },
                placeholder = { Text("0") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
            if (transportMode == "daily") {
                ProgressiveSwitchRow(
                    title = "交通費に月額上限を設定",
                    checked = transportCapEnabled,
                    enabled = !saving,
                    onCheckedChange = { transportCapEnabled = it },
                )
                if (transportCapEnabled) {
                    HermesTextField(
                        value = transportCapText,
                        onValueChange = {
                            transportCapText = it.filter(Char::isDigit)
                            submitError = null
                        },
                        label = { Text("1ヶ月の交通費上限（円）") },
                        placeholder = { Text("15000") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text("締め日", style = MaterialTheme.typography.labelMedium, color = muted)
            val cutoffInt = cutoffDayText.toIntOrNull() ?: 0
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                listOf(0, 10, 15, 20, 25).forEach { day ->
                    FilterChip(
                        selected = cutoffInt == day,
                        onClick = {
                            cutoffDayText = if (day == 0) "" else day.toString()
                            submitError = null
                        },
                        label = { Text(if (day == 0) "末日" else "${day}日") },
                        border = null,
                        enabled = !saving,
                    )
                }
            }
            HermesTextField(
                value = cutoffDayText,
                onValueChange = {
                    cutoffDayText = it.filter(Char::isDigit).take(2)
                    submitError = null
                },
                label = { Text("締め日（1〜28日・空欄で末日）") },
                placeholder = { Text("末日") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text("給料日", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                listOf(0 to "当月", 1 to "翌月", 2 to "翌々月").forEach { (offset, label) ->
                    FilterChip(
                        selected = paydayMonthOffset == offset,
                        onClick = { paydayMonthOffset = offset },
                        label = { Text(label) },
                        border = null,
                        enabled = !saving,
                    )
                }
            }
            val paydayInt = paydayDayText.toIntOrNull() ?: 0
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                listOf(0, 10, 15, 25).forEach { day ->
                    FilterChip(
                        selected = paydayInt == day,
                        onClick = { paydayDayText = if (day == 0) "" else day.toString() },
                        label = { Text(if (day == 0) "末日" else "${day}日") },
                        border = null,
                        enabled = !saving,
                    )
                }
            }
            HermesTextField(
                value = paydayDayText,
                onValueChange = {
                    paydayDayText = it.filter(Char::isDigit).take(2)
                    submitError = null
                },
                label = { Text("支払日（1〜31日・空欄で末日）") },
                placeholder = { Text("末日") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("土日祝と重なった場合", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                listOf("none" to "変更なし", "before" to "前日", "after" to "翌日").forEach { (shiftKey, label) ->
                    FilterChip(
                        selected = paydayHolidayShift == shiftKey,
                        onClick = { paydayHolidayShift = shiftKey },
                        label = { Text(label) },
                        border = null,
                        enabled = !saving,
                    )
                }
            }
            val nextPayday =
                computePaydayDate(
                    YearMonth.from(currentJstDate()),
                    paydayMonthOffset,
                    paydayDayText.toIntOrNull() ?: 0,
                    paydayHolidayShift,
                )
            Text(
                text = "今月分の支給予定: ${nextPayday.monthValue}月${nextPayday.dayOfMonth}日（${formatPaydayRuleJa(paydayMonthOffset, paydayDayText.toIntOrNull() ?: 0, paydayHolidayShift)}）",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // --- 2. 割増・手当（ON/OFFスイッチ） ---
        SectionHeader(
            title = "割増・手当（必要な項目のみON）",
            contentPadding = PaddingValues(top = spacing.xs),
        )

        ProgressiveSwitchRow(
            title = "休日給料",
            subtitle = if (holidayEnabled) "選択した曜日・祝日に加算" else "OFF",
            checked = holidayEnabled,
            enabled = !saving,
            onCheckedChange = { holidayEnabled = it },
        )
        if (holidayEnabled) {
            HermesTextField(
                value = weekendBonusText,
                onValueChange = {
                    weekendBonusText = it.filter(Char::isDigit)
                    submitError = null
                },
                label = { Text(if (payType == "daily") "休日加算（+円/日）" else "休日加算（+円/時）") },
                placeholder = { Text("100") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                WEEKDAY_SHORT_LABELS.forEachIndexed { dayIndex, dayLabel ->
                    val selected = dayIndex in holidayDays
                    FilterChip(
                        selected = selected,
                        onClick = {
                            holidayDays =
                                if (selected) {
                                    holidayDays - dayIndex
                                } else {
                                    (holidayDays + dayIndex).sorted()
                                }
                        },
                        label = { Text(dayLabel) },
                        border = null,
                        enabled = !saving,
                    )
                }
                FilterChip(
                    selected = holidayIncludeJp,
                    onClick = { holidayIncludeJp = !holidayIncludeJp },
                    label = { Text("祝日") },
                    border = null,
                    enabled = !saving,
                )
            }
        }

        if (payType != "daily") {
            ProgressiveSwitchRow(
                title = "深夜給料",
                subtitle = if (nightEnabled) "$nightStartText–$nightEndText" else "OFF",
                checked = nightEnabled,
                enabled = !saving,
                onCheckedChange = { nightEnabled = it },
            )
            if (nightEnabled) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    FilterChip(
                        selected = nightBonusMode == "percent",
                        onClick = { nightBonusMode = "percent" },
                        label = { Text("%割増（例: 25%）") },
                        border = null,
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = nightBonusMode == "yen",
                        onClick = { nightBonusMode = "yen" },
                        label = { Text("+円/時") },
                        border = null,
                        enabled = !saving,
                    )
                }
                if (nightBonusMode == "percent") {
                    HermesTextField(
                        value = nightPercentText,
                        onValueChange = {
                            nightPercentText = it.filter(Char::isDigit).take(3)
                            submitError = null
                        },
                        label = { Text("深夜割増率（%）") },
                        placeholder = { Text("25") },
                        supportingText = { Text("25% = 1.25倍") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    HermesTextField(
                        value = nightYenText,
                        onValueChange = {
                            nightYenText = it.filter(Char::isDigit)
                            submitError = null
                        },
                        label = { Text("深夜加算額（+円/時）") },
                        placeholder = { Text("300") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    HermesTextField(
                        value = nightStartText,
                        onValueChange = { nightStartText = it; submitError = null },
                        label = { Text("深夜開始") },
                        placeholder = { Text("22:00") },
                        singleLine = true,
                        enabled = !saving,
                        trailingIcon = {
                            IconButton(onClick = { activeNightPicker = NightWindowTarget.START }, enabled = !saving) {
                                Icon(Icons.Outlined.Schedule, contentDescription = "深夜開始時刻を選択")
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    HermesTextField(
                        value = nightEndText,
                        onValueChange = { nightEndText = it; submitError = null },
                        label = { Text("深夜終了") },
                        placeholder = { Text("05:00") },
                        singleLine = true,
                        enabled = !saving,
                        trailingIcon = {
                            IconButton(onClick = { activeNightPicker = NightWindowTarget.END }, enabled = !saving) {
                                Icon(Icons.Outlined.Schedule, contentDescription = "深夜終了時刻を選択")
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (holidayEnabled && nightEnabled) {
                ProgressiveSwitchRow(
                    title = "休日深夜給料",
                    subtitle = "休日の深夜帯に通常の深夜割増の代わりに適用",
                    checked = holidayNightEnabled,
                    enabled = !saving,
                    onCheckedChange = { holidayNightEnabled = it },
                )
                if (holidayNightEnabled) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                        FilterChip(
                            selected = hnBonusMode == "percent",
                            onClick = { hnBonusMode = "percent" },
                            label = { Text("%割増") },
                            border = null,
                            enabled = !saving,
                        )
                        FilterChip(
                            selected = hnBonusMode == "yen",
                            onClick = { hnBonusMode = "yen" },
                            label = { Text("+円/時") },
                            border = null,
                            enabled = !saving,
                        )
                    }
                    if (hnBonusMode == "percent") {
                        HermesTextField(
                            value = hnPercentText,
                            onValueChange = {
                                hnPercentText = it.filter(Char::isDigit).take(3)
                                submitError = null
                            },
                            label = { Text("休日深夜割増率（%）") },
                            placeholder = { Text("35") },
                            singleLine = true,
                            enabled = !saving,
                            keyboardOptions = numberKeys,
                            keyboardActions = numberActions,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        HermesTextField(
                            value = hnYenText,
                            onValueChange = {
                                hnYenText = it.filter(Char::isDigit)
                                submitError = null
                            },
                            label = { Text("休日深夜加算（+円/時）") },
                            placeholder = { Text("400") },
                            singleLine = true,
                            enabled = !saving,
                            keyboardOptions = numberKeys,
                            keyboardActions = numberActions,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            ProgressiveSwitchRow(
                title = "残業手当",
                subtitle = if (overtimeEnabled) "${otHoursText}時間${otMinsText}分超に適用" else "OFF",
                checked = overtimeEnabled,
                enabled = !saving,
                onCheckedChange = { overtimeEnabled = it },
            )
            if (overtimeEnabled) {
                Text("適用時間（この実働時間を超えた分を残業計算）", style = MaterialTheme.typography.labelMedium, color = muted)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    HermesTextField(
                        value = otHoursText,
                        onValueChange = {
                            otHoursText = it.filter(Char::isDigit).take(2)
                            submitError = null
                        },
                        label = { Text("時間") },
                        placeholder = { Text("8") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("workplace_overtime_hours"),
                    )
                    HermesTextField(
                        value = otMinsText,
                        onValueChange = {
                            otMinsText = it.filter(Char::isDigit).take(2)
                            submitError = null
                        },
                        label = { Text("分") },
                        placeholder = { Text("0") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("workplace_overtime_minutes"),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    listOf(Triple(7, 30, "7時間30分"), Triple(7, 45, "7時間45分"), Triple(8, 0, "8時間")).forEach { (h, m, label) ->
                        FilterChip(
                            selected = otHoursText.toIntOrNull() == h && (otMinsText.toIntOrNull() ?: 0) == m,
                            onClick = {
                                otHoursText = h.toString()
                                otMinsText = m.toString()
                            },
                            label = { Text(label) },
                            border = null,
                            enabled = !saving,
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    FilterChip(
                        selected = otBonusMode == "percent",
                        onClick = { otBonusMode = "percent" },
                        label = { Text("%割増（例: 25%）") },
                        border = null,
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = otBonusMode == "yen",
                        onClick = { otBonusMode = "yen" },
                        label = { Text("+円/時") },
                        border = null,
                        enabled = !saving,
                    )
                }
                if (otBonusMode == "percent") {
                    HermesTextField(
                        value = otPercentText,
                        onValueChange = {
                            otPercentText = it.filter(Char::isDigit).take(3)
                            submitError = null
                        },
                        label = { Text("残業割増率（%）") },
                        placeholder = { Text("25") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    HermesTextField(
                        value = otYenText,
                        onValueChange = {
                            otYenText = it.filter(Char::isDigit)
                            submitError = null
                        },
                        label = { Text("残業加算額（+円/時）") },
                        placeholder = { Text("300") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // --- 3. 自動休憩ルール ---
        ProgressiveSwitchRow(
            title = "勤務時間に応じた自動休憩ルール",
            subtitle = if (breakDrafts.isNotEmpty()) "${breakDrafts.size}段階設定中" else "SHIFT登録時に休憩を自動入力",
            checked = breakSectionEnabled,
            enabled = !saving,
            onCheckedChange = { breakSectionEnabled = it },
        )
        if (breakSectionEnabled) {
            breakDrafts.forEachIndexed { index, draft ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HermesTextField(
                        value = draft.minShift,
                        onValueChange = { value ->
                            breakDrafts = breakDrafts.toMutableList().also {
                                it[index] = draft.copy(minShift = value.filter(Char::isDigit).take(4))
                            }
                            submitError = null
                        },
                        label = { Text("〜分以上") },
                        supportingText = draft.minShift.toIntOrNull()?.let { { Text(shiftThresholdLabel(it)) } },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("workplace_break_rule_min_$index"),
                    )
                    HermesTextField(
                        value = draft.breakMinutes,
                        onValueChange = { value ->
                            breakDrafts = breakDrafts.toMutableList().also {
                                it[index] = draft.copy(breakMinutes = value.filter(Char::isDigit).take(4))
                            }
                            submitError = null
                        },
                        label = { Text("休憩（分）") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("workplace_break_rule_break_$index"),
                    )
                    IconButton(
                        onClick = { breakDrafts = breakDrafts.filterIndexed { i, _ -> i != index } },
                        enabled = !saving,
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "休憩ルール${index + 1}を削除", modifier = Modifier.size(20.dp))
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                TextButton(
                    onClick = {
                        breakDrafts = STATUTORY_BREAK_RULES.map {
                            BreakRuleDraft(it.minShiftMinutes.toString(), it.breakMinutes.toString())
                        }
                        submitError = null
                    },
                    enabled = !saving,
                    modifier = Modifier.testTag("workplace_break_statutory"),
                ) { Text("法定基準（6h超45分・8h超60分）") }
                TextButton(onClick = { breakDrafts = breakDrafts + BreakRuleDraft() }, enabled = !saving) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("ルール追加")
                }
            }
            if (breakDrafts.isEmpty()) {
                HermesTextField(
                    value = breakText,
                    onValueChange = {
                        breakText = it.filter(Char::isDigit)
                        submitError = null
                    },
                    label = { Text("固定の標準休憩（分）") },
                    placeholder = { Text("0") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // --- 4. 給料改定履歴（期間ごとの全項目上書き） ---
        SectionHeader(
            title = "給料改定履歴（任意）",
            contentPadding = PaddingValues(top = spacing.xs),
            trailing = {
                TextButton(
                    onClick = { showCreateRevision = true },
                    enabled = !saving,
                    modifier = Modifier.testTag("workplace_rate_add"),
                ) {
                    Text("改定を追加")
                }
            },
        )
        Text(
            "昇給・時給改定・勤務形態変更の開始時期を登録すると、過去分を壊さず勤務日に合った条件で自動計算されます。",
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        if (wageRates.isNotEmpty()) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                wageRates.forEach { rate ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "${rate.effectiveFrom} 〜",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = summarizeWageRateJa(rate, existing),
                                style = MaterialTheme.typography.bodySmall,
                                color = muted,
                            )
                        }
                        IconButton(
                            onClick = { editingRevision = rate },
                            enabled = !saving,
                        ) {
                            Icon(Icons.Outlined.Edit, contentDescription = "改定を編集", modifier = Modifier.size(20.dp), tint = muted)
                        }
                        IconButton(
                            onClick = { wageRates = wageRates - rate },
                            enabled = !saving,
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "改定を削除", modifier = Modifier.size(20.dp), tint = muted)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }

        if (existing != null) {
            TextButton(
                onClick = { showDeleteConfirm = true },
                enabled = !saving,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.padding(top = spacing.md),
            ) {
                Text("この勤務先を削除")
            }
        }
    }

    if (showCreateRevision) {
        val seed = remember(wageRates, payType, hourlyText, dailyText) { snapshotForNewRevision() }
        WageRevisionDialog(
            initial = seed,
            isNew = true,
            onSave = { saved ->
                val normKey = if (saved.effectiveFrom.length == 7) "${saved.effectiveFrom}-01" else saved.effectiveFrom
                wageRates =
                    (wageRates.filterNot {
                        val existingKey = if (it.effectiveFrom.length == 7) "${it.effectiveFrom}-01" else it.effectiveFrom
                        existingKey == normKey
                    } + saved).sortedBy { it.effectiveFrom }
                showCreateRevision = false
            },
            onDismiss = { showCreateRevision = false },
        )
    }

    editingRevision?.let { target ->
        WageRevisionDialog(
            initial = target,
            isNew = false,
            onSave = { saved ->
                val origKey = if (target.effectiveFrom.length == 7) "${target.effectiveFrom}-01" else target.effectiveFrom
                val newKey = if (saved.effectiveFrom.length == 7) "${saved.effectiveFrom}-01" else saved.effectiveFrom
                wageRates =
                    (wageRates.filterNot {
                        val k = if (it.effectiveFrom.length == 7) "${it.effectiveFrom}-01" else it.effectiveFrom
                        k == origKey || k == newKey
                    } + saved).sortedBy { it.effectiveFrom }
                editingRevision = null
            },
            onDismiss = { editingRevision = null },
        )
    }

    activeNightPicker?.let { target ->
        val raw = if (target == NightWindowTarget.START) nightStartText else nightEndText
        val mins = parseMinuteOfDay(raw) ?: if (target == NightWindowTarget.START) 1320 else 300
        val state = rememberTimePickerState(initialHour = mins / 60, initialMinute = mins % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { activeNightPicker = null },
            title = { Text(if (target == NightWindowTarget.START) "深夜開始時刻" else "深夜終了時刻") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val formatted = "%02d:%02d".format(state.hour, state.minute)
                        if (target == NightWindowTarget.START) nightStartText = formatted else nightEndText = formatted
                        activeNightPicker = null
                    },
                ) { Text("決定") }
            },
            dismissButton = {
                TextButton(onClick = { activeNightPicker = null }) { Text("キャンセル") }
            },
        )
    }

    if (showDeleteConfirm && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("勤務先を削除しますか？") },
            text = { Text("「${existing.name}」を削除します。既存のシフト履歴は保持されます。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        coroutine.launch {
                            onDelete(existing.id).fold(
                                onSuccess = { onDismiss() },
                                onFailure = { err -> submitError = calendarErrorMessage(err) },
                            )
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("削除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("キャンセル") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WageRevisionDialog(
    initial: WageRateEntry,
    isNew: Boolean,
    onSave: (WageRateEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val key = if (isNew) "new_rev" else "edit_rev:${initial.effectiveFrom}"
    val spacing = LocalSpacing.current
    val focusManager = LocalFocusManager.current
    val (numberKeys, numberActions) = formKeyboard(focusManager, KeyboardType.Number)
    val (textKeys, textActions) = formKeyboard(focusManager)

    var effectiveFrom by rememberSaveable(key) { mutableStateOf(initial.effectiveFrom) }
    var payType by rememberSaveable(key) { mutableStateOf(initial.payType ?: "hourly") }
    var hourlyText by rememberSaveable(key) { mutableStateOf(initial.hourlyYen.toString()) }
    var dailyText by rememberSaveable(key) { mutableStateOf(initial.dailyYen?.toString().orEmpty()) }
    var transportMode by rememberSaveable(key) { mutableStateOf(initial.transportMode ?: "daily") }
    var transportText by rememberSaveable(key) { mutableStateOf(initial.transportYen?.toString().orEmpty()) }
    var capText by rememberSaveable(key) { mutableStateOf(initial.transportMonthlyCapYen?.toString().orEmpty()) }

    var weekendEnabled by rememberSaveable(key) { mutableStateOf((initial.weekendBonusYen ?: 0) > 0) }
    var weekendYenText by rememberSaveable(key) { mutableStateOf(initial.weekendBonusYen?.takeIf { it > 0 }?.toString().orEmpty()) }
    var holidayDays by rememberSaveable(key, stateSaver = intListSaver) {
        mutableStateOf(initial.holidayDays ?: listOf(5, 6))
    }
    var holidayIncludeJp by rememberSaveable(key) { mutableStateOf(initial.holidayIncludeJpHolidays ?: false) }

    var nightEnabled by rememberSaveable(key) {
        mutableStateOf(
            if (initial.nightBonusMode == "yen") (initial.nightBonusYen ?: 0) > 0 else (initial.nightMultiplier ?: 1.25) > 1.0,
        )
    }
    var nightMode by rememberSaveable(key) { mutableStateOf(initial.nightBonusMode ?: "percent") }
    var nightPctText by rememberSaveable(key) { mutableStateOf(multiplierToPercentText(initial.nightMultiplier)) }
    var nightYenText by rememberSaveable(key) { mutableStateOf(initial.nightBonusYen?.takeIf { it > 0 }?.toString() ?: "300") }

    var otEnabled by rememberSaveable(key) {
        mutableStateOf(
            if (initial.overtimeBonusMode == "yen") (initial.overtimeBonusYen ?: 0) > 0 else (initial.overtimeMultiplier ?: 1.25) > 1.0,
        )
    }
    val initOtMin = initial.overtimeThresholdMinutes ?: 480
    var otHoursText by rememberSaveable(key) { mutableStateOf((initOtMin / 60).toString()) }
    var otMinsText by rememberSaveable(key) { mutableStateOf((initOtMin % 60).toString()) }
    var otMode by rememberSaveable(key) { mutableStateOf(initial.overtimeBonusMode ?: "percent") }
    var otPctText by rememberSaveable(key) { mutableStateOf(multiplierToPercentText(initial.overtimeMultiplier)) }
    var otYenText by rememberSaveable(key) { mutableStateOf(initial.overtimeBonusYen?.takeIf { it > 0 }?.toString() ?: "300") }

    var note by rememberSaveable(key) { mutableStateOf(initial.note) }
    var error by remember(key) { mutableStateOf<String?>(null) }

    fun validateRevision(): Result<WageRateEntry> {
        val rawDate = effectiveFrom.trim()
        if (!MONTH_PATTERN.matches(rawDate) && !DATE_PATTERN.matches(rawDate)) {
            return Result.failure(IllegalArgumentException("適用開始は YYYY-MM または YYYY-MM-DD で入力してください"))
        }
        val hourly =
            if (payType == "daily") {
                hourlyText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
            } else {
                hourlyText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("改定後の時給を入力してください"))
            }
        val daily =
            if (payType == "daily") {
                dailyText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("改定後の日給を入力してください"))
            } else {
                null
            }
        val trans =
            if (transportText.isBlank()) {
                0
            } else {
                transportText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("交通費は0以上の整数で入力してください"))
            }
        val cap =
            if (transportMode == "daily" && capText.isNotBlank()) {
                capText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("交通費上限は0以上の整数で入力してください"))
            } else {
                null
            }
        val wkBonus =
            if (!weekendEnabled || weekendYenText.isBlank()) {
                0
            } else {
                weekendYenText.trim().toIntOrNull()?.takeIf { it >= 0 }
                    ?: return Result.failure(IllegalArgumentException("休日加算は0以上の整数で入力してください"))
            }
        val nMult: Double
        val nYen: Int
        if (payType == "daily" || !nightEnabled) {
            nMult = 1.0
            nYen = 0
        } else if (nightMode == "yen") {
            nMult = 1.25
            nYen = nightYenText.trim().toIntOrNull()?.takeIf { it >= 0 }
                ?: return Result.failure(IllegalArgumentException("深夜加算額を確認してください"))
        } else {
            nMult = percentTextToMultiplier(nightPctText).getOrElse { return Result.failure(it) }
            nYen = 0
        }
        val otH = otHoursText.trim().toIntOrNull() ?: 8
        val otM = otMinsText.trim().toIntOrNull() ?: 0
        val otThresh = if (payType == "daily" || !otEnabled) 480 else (otH * 60 + otM).also {
            if (otM !in 0..59 || it !in 1..1440) {
                return Result.failure(IllegalArgumentException("残業適用時間を確認してください"))
            }
        }
        val oMult: Double
        val oYen: Int
        if (payType == "daily" || !otEnabled) {
            oMult = 1.0
            oYen = 0
        } else if (otMode == "yen") {
            oMult = 1.25
            oYen = otYenText.trim().toIntOrNull()?.takeIf { it >= 0 }
                ?: return Result.failure(IllegalArgumentException("残業加算額を確認してください"))
        } else {
            oMult = percentTextToMultiplier(otPctText).getOrElse { return Result.failure(it) }
            oYen = 0
        }
        return Result.success(
            initial.copy(
                effectiveFrom = rawDate,
                payType = payType,
                hourlyYen = hourly,
                dailyYen = daily,
                transportMode = transportMode,
                transportYen = trans,
                transportMonthlyCapYen = cap,
                weekendBonusYen = wkBonus,
                holidayDays = holidayDays.sorted().distinct(),
                holidayIncludeJpHolidays = holidayIncludeJp,
                nightBonusMode = nightMode,
                nightMultiplier = nMult,
                nightBonusYen = nYen,
                overtimeThresholdMinutes = otThresh,
                overtimeBonusMode = otMode,
                overtimeMultiplier = oMult,
                overtimeBonusYen = oYen,
                note = note.trim(),
            ),
        )
    }

    CalendarFormDialog(
        title = if (isNew) "給料改定を追加" else "給料改定を編集",
        primaryLabel = if (isNew) "追加" else "更新",
        primaryEnabled = effectiveFrom.isNotBlank(),
        onPrimary = {
            validateRevision().fold(
                onSuccess = onSave,
                onFailure = { error = it.message },
            )
        },
        onDismiss = onDismiss,
    ) {
        error?.let { InlineNotice(text = it, tone = NoticeTone.Error) }

        val thisMonth = YearMonth.from(currentJstDate())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            val nextApril = if (thisMonth.monthValue < 4) thisMonth.withMonth(4) else thisMonth.plusYears(1).withMonth(4)
            listOf("今月" to thisMonth, "来月" to thisMonth.plusMonths(1), "${nextApril.year}年4月" to nextApril).forEach { (label, m) ->
                FilterChip(
                    selected = effectiveFrom == m.toApiMonth(),
                    onClick = { effectiveFrom = m.toApiMonth(); error = null },
                    label = { Text(label) },
                    border = null,
                )
            }
        }
        HermesTextField(
            value = effectiveFrom,
            onValueChange = { effectiveFrom = it.filter { ch -> ch.isDigit() || ch == '-' }.take(10); error = null },
            label = { Text("適用開始（YYYY-MM または YYYY-MM-DD）") },
            placeholder = { Text("2026-04") },
            singleLine = true,
            keyboardOptions = numberKeys,
            keyboardActions = numberActions,
            modifier = Modifier.fillMaxWidth().testTag("workplace_rate_month"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            FilterChip(selected = payType == "hourly", onClick = { payType = "hourly" }, label = { Text("時給") }, border = null)
            FilterChip(selected = payType == "daily", onClick = { payType = "daily" }, label = { Text("日給") }, border = null)
        }
        HermesTextField(
            value = if (payType == "daily") dailyText else hourlyText,
            onValueChange = { value ->
                val digits = value.filter(Char::isDigit)
                if (payType == "daily") dailyText = digits else hourlyText = digits
                error = null
            },
            label = { Text(if (payType == "daily") "改定後の日給（円）" else "改定後の時給（円）") },
            singleLine = true,
            keyboardOptions = numberKeys,
            keyboardActions = numberActions,
            modifier = Modifier.fillMaxWidth().testTag("workplace_rate_yen"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            FilterChip(selected = transportMode == "daily", onClick = { transportMode = "daily" }, label = { Text("交通費 1日") }, border = null)
            FilterChip(selected = transportMode == "monthly", onClick = { transportMode = "monthly" }, label = { Text("交通費 1ヶ月") }, border = null)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = transportText,
                onValueChange = { transportText = it.filter(Char::isDigit) },
                label = { Text("交通費（円）") },
                singleLine = true,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f),
            )
            if (transportMode == "daily") {
                HermesTextField(
                    value = capText,
                    onValueChange = { capText = it.filter(Char::isDigit) },
                    label = { Text("月額上限（任意）") },
                    singleLine = true,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        ProgressiveSwitchRow(
            title = "休日加算",
            checked = weekendEnabled,
            enabled = true,
            onCheckedChange = { weekendEnabled = it },
        )
        if (weekendEnabled) {
            HermesTextField(
                value = weekendYenText,
                onValueChange = { weekendYenText = it.filter(Char::isDigit) },
                label = { Text(if (payType == "daily") "休日加算（+円/日）" else "休日加算（+円/時）") },
                singleLine = true,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                WEEKDAY_SHORT_LABELS.forEachIndexed { idx, lbl ->
                    FilterChip(
                        selected = idx in holidayDays,
                        onClick = { holidayDays = if (idx in holidayDays) holidayDays - idx else (holidayDays + idx).sorted() },
                        label = { Text(lbl) },
                        border = null,
                    )
                }
                FilterChip(selected = holidayIncludeJp, onClick = { holidayIncludeJp = !holidayIncludeJp }, label = { Text("祝日") }, border = null)
            }
        }
        if (payType != "daily") {
            ProgressiveSwitchRow(title = "深夜割増", checked = nightEnabled, enabled = true, onCheckedChange = { nightEnabled = it })
            if (nightEnabled) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = nightMode == "percent", onClick = { nightMode = "percent" }, label = { Text("%") }, border = null)
                    FilterChip(selected = nightMode == "yen", onClick = { nightMode = "yen" }, label = { Text("+円") }, border = null)
                    HermesTextField(
                        value = if (nightMode == "yen") nightYenText else nightPctText,
                        onValueChange = { v -> if (nightMode == "yen") nightYenText = v.filter(Char::isDigit) else nightPctText = v.filter(Char::isDigit).take(3) },
                        label = { Text(if (nightMode == "yen") "深夜加算（+円/時）" else "深夜割増（%）") },
                        singleLine = true,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            ProgressiveSwitchRow(title = "残業手当", checked = otEnabled, enabled = true, onCheckedChange = { otEnabled = it })
            if (otEnabled) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    HermesTextField(
                        value = otHoursText,
                        onValueChange = { otHoursText = it.filter(Char::isDigit).take(2) },
                        label = { Text("残業時間") },
                        singleLine = true,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f),
                    )
                    HermesTextField(
                        value = otMinsText,
                        onValueChange = { otMinsText = it.filter(Char::isDigit).take(2) },
                        label = { Text("分") },
                        singleLine = true,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = otMode == "percent", onClick = { otMode = "percent" }, label = { Text("%") }, border = null)
                    FilterChip(selected = otMode == "yen", onClick = { otMode = "yen" }, label = { Text("+円") }, border = null)
                    HermesTextField(
                        value = if (otMode == "yen") otYenText else otPctText,
                        onValueChange = { v -> if (otMode == "yen") otYenText = v.filter(Char::isDigit) else otPctText = v.filter(Char::isDigit).take(3) },
                        label = { Text(if (otMode == "yen") "残業加算（+円/時）" else "残業割増（%）") },
                        singleLine = true,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        HermesTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("メモ（任意・例: 春から昇給）") },
            singleLine = true,
            keyboardOptions = textKeys,
            keyboardActions = textActions,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
