package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import kotlinx.serialization.json.Json
import java.time.YearMonth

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

private val MONTH_PATTERN = Regex("""^\d{4}-(0[1-9]|1[0-2])$""")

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

/** `6時間超（361分）` style label for a rule threshold. */
private fun shiftThresholdLabel(minutes: Int): String =
    if (minutes % 60 == 1) "${formatDurationJa(minutes - 1)}超（${minutes}分〜）" else "${formatDurationJa(minutes)}以上"

@OptIn(ExperimentalLayoutApi::class)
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
    var hourlyText by rememberSaveable(sheetKey) { mutableStateOf(existing?.hourlyYen?.toString() ?: "1200") }
    var nightMultText by rememberSaveable(sheetKey) { mutableStateOf((existing?.nightMultiplier ?: 1.25).toString()) }
    var overtimeMultText by rememberSaveable(sheetKey) { mutableStateOf((existing?.overtimeMultiplier ?: 1.25).toString()) }
    var overtimeMinutesText by rememberSaveable(sheetKey) {
        mutableStateOf((existing?.overtimeThresholdMinutes ?: 480).toString())
    }
    var weekendBonusText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.weekendBonusYen?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var transportText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.transportYen?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var breakText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.defaultBreakMinutes?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var breakDrafts by rememberSaveable(sheetKey, stateSaver = breakDraftSaver) {
        mutableStateOf(existing?.breakRules.orEmpty().map { BreakRuleDraft(it.minShiftMinutes.toString(), it.breakMinutes.toString()) })
    }
    var wageRates by rememberSaveable(sheetKey, stateSaver = wageRateSaver) {
        mutableStateOf(existing?.wageRates.orEmpty().sortedBy { it.effectiveFrom })
    }
    var rateMonth by rememberSaveable(sheetKey) { mutableStateOf("") }
    var rateYen by rememberSaveable(sheetKey) { mutableStateOf("") }
    var rateNote by rememberSaveable(sheetKey) { mutableStateOf("") }
    var rateError by remember(sheetKey) { mutableStateOf<String?>(null) }
    var cutoffDay by rememberSaveable(sheetKey) { mutableStateOf(existing?.cutoffDay ?: 0) }
    var submitError by remember(sheetKey) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember(sheetKey) { mutableStateOf(false) }

    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val focusManager = LocalFocusManager.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val overtimeMinutes = overtimeMinutesText.trim().toIntOrNull()

    fun validate(): Result<WorkplaceRequest> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("勤務先名を入力してください"))
        val hourly =
            hourlyText.trim().toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("時給は整数で入力してください"))
        if (hourly < 0) return Result.failure(IllegalArgumentException("時給は0円以上で入力してください"))
        val nightMult =
            nightMultText.trim().toDoubleOrNull()?.coerceIn(1.0, 3.0)
                ?: return Result.failure(IllegalArgumentException("深夜割増率は数値（例: 1.25）で入力してください"))
        val otMult =
            overtimeMultText.trim().toDoubleOrNull()?.coerceIn(1.0, 3.0)
                ?: return Result.failure(IllegalArgumentException("残業割増率は数値（例: 1.25）で入力してください"))
        val otMinutes = overtimeMinutes?.takeIf { it in 1..1440 }
            ?: return Result.failure(IllegalArgumentException("残業基準は1〜1440分で入力してください"))
        val rules = parseBreakRuleDrafts(breakDrafts).getOrElse { return Result.failure(it) }
        val weekendBonus = weekendBonusText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        val transport = transportText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        val defaultBreak = breakText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return Result.success(
            WorkplaceRequest(
                id = existing?.id,
                name = cleanName,
                hourlyYen = hourly,
                nightMultiplier = nightMult,
                overtimeMultiplier = otMult,
                overtimeThresholdMinutes = otMinutes,
                weekendBonusYen = weekendBonus.coerceAtLeast(0),
                transportYen = transport.coerceAtLeast(0),
                defaultBreakMinutes = defaultBreak.coerceAtLeast(0),
                cutoffDay = cutoffDay.coerceIn(0, 28),
                // Explicit lists, empty included: clearing every rule or revision must reach the server.
                wageRates = ArrayList(wageRates.sortedBy { it.effectiveFrom }),
                breakRules = ArrayList(rules),
            ),
        )
    }

    fun addRate() {
        val month = rateMonth.trim()
        val yen = rateYen.trim().toIntOrNull()
        rateError =
            when {
                !MONTH_PATTERN.matches(month) -> "適用開始月は YYYY-MM で入力してください"
                yen == null || yen <= 0 -> "改定後の時給を入力してください"
                else -> null
            }
        if (rateError != null || yen == null) return
        wageRates =
            (wageRates.filterNot { it.effectiveFrom.take(7) == month } + WageRateEntry(month, yen, note = rateNote.trim()))
                .sortedBy { it.effectiveFrom }
        rateMonth = ""
        rateYen = ""
        rateNote = ""
        submitError = null
        focusManager.clearFocus()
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
        val (decimalKeys, decimalActions) = formKeyboard(focusManager, KeyboardType.Decimal)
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
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = hourlyText,
                onValueChange = {
                    hourlyText = it.filter(Char::isDigit)
                    submitError = null
                },
                label = { Text("基本（初期）時給（円）") },
                placeholder = { Text("1200") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f).testTag("workplace_hourly_input"),
            )
            HermesTextField(
                value = transportText,
                onValueChange = {
                    transportText = it.filter(Char::isDigit)
                    submitError = null
                },
                label = { Text("交通費 / 回（円）") },
                placeholder = { Text("0") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f),
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = nightMultText,
                onValueChange = {
                    nightMultText = it.filter { ch -> ch.isDigit() || ch == '.' }
                    submitError = null
                },
                label = { Text("深夜割増（22–5時）") },
                placeholder = { Text("1.25") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = decimalKeys,
                keyboardActions = decimalActions,
                modifier = Modifier.weight(1f),
            )
            HermesTextField(
                value = overtimeMultText,
                onValueChange = {
                    overtimeMultText = it.filter { ch -> ch.isDigit() || ch == '.' }
                    submitError = null
                },
                label = { Text("残業割増") },
                placeholder = { Text("1.25") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = decimalKeys,
                keyboardActions = decimalActions,
                modifier = Modifier.weight(1f),
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = overtimeMinutesText,
                onValueChange = {
                    overtimeMinutesText = it.filter(Char::isDigit).take(4)
                    submitError = null
                },
                label = { Text("残業基準（分）") },
                placeholder = { Text("480") },
                supportingText = {
                    Text(
                        overtimeMinutes?.takeIf { it in 1..1440 }?.let(::formatOvertimeThresholdJa)
                            ?: "1〜1440分",
                    )
                },
                isError = overtimeMinutesText.isNotEmpty() && overtimeMinutes !in 1..1440,
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f).testTag("workplace_overtime_minutes"),
            )
            HermesTextField(
                value = weekendBonusText,
                onValueChange = {
                    weekendBonusText = it.filter(Char::isDigit)
                    submitError = null
                },
                label = { Text("土日加算（+円/時）") },
                placeholder = { Text("0") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            listOf(450 to "7.5h", 465 to "7.75h", 480 to "8h").forEach { (minutes, hours) ->
                FilterChip(
                    selected = overtimeMinutes == minutes,
                    onClick = {
                        overtimeMinutesText = minutes.toString()
                        submitError = null
                    },
                    label = { Text("${minutes}分（$hours）") },
                    enabled = !saving,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text("給与の締め日", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                listOf(0, 10, 15, 20, 25).forEach { day ->
                    FilterChip(
                        selected = cutoffDay == day,
                        onClick = { cutoffDay = day },
                        label = { Text(formatCutoffDayJa(day)) },
                        enabled = !saving,
                    )
                }
            }
        }

        // --- Break rules by shift length ---
        SectionHeader(
            title = "シフト時間別の自動休憩",
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = spacing.sm),
        )
        Text(
            "シフトを入れると、勤務時間に合う一番長いルールの休憩が自動で入ります。",
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        breakDrafts.forEachIndexed { index, draft ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HermesTextField(
                    value = draft.minShift,
                    onValueChange = { value ->
                        breakDrafts = breakDrafts.toMutableList().also { it[index] = draft.copy(minShift = value.filter(Char::isDigit).take(4)) }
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
                        breakDrafts = breakDrafts.toMutableList().also { it[index] = draft.copy(breakMinutes = value.filter(Char::isDigit).take(4)) }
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
                    breakDrafts = STATUTORY_BREAK_RULES.map { BreakRuleDraft(it.minShiftMinutes.toString(), it.breakMinutes.toString()) }
                    submitError = null
                },
                enabled = !saving,
                modifier = Modifier.testTag("workplace_break_statutory"),
            ) { Text("法定ルール（6h超45分・8h超60分）をセット") }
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
                label = { Text("ルールなし時の標準休憩（分）") },
                placeholder = { Text("0") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                "どのルールにも当たらない短いシフトは休憩0分になります。",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }

        // --- Effective-dated wage revisions ---
        SectionHeader(
            title = "時給の改定履歴（任意）",
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = spacing.sm),
        )
        Text(
            "勤務日に該当する最新月の時給が自動で適用され、年収換算も正確に計算されます",
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        Column {
            val base = hourlyText.toIntOrNull()
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            WageRateRow(
                month = if (wageRates.isEmpty()) "基本" else "${wageRates.first().effectiveFrom.take(7)} より前",
                yen = base,
                note = "基本（初期）時給",
                onDelete = null,
            )
            wageRates.forEach { rate ->
                WageRateRow(
                    month = "${rate.effectiveFrom.take(7)} 〜",
                    yen = rate.hourlyYen,
                    note = rate.note,
                    onDelete =
                        if (saving) {
                            null
                        } else {
                            { wageRates = wageRates - rate }
                        },
                )
            }
        }
        val thisMonth = YearMonth.from(currentJstDate())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            val nextApril = if (thisMonth.monthValue < 4) thisMonth.withMonth(4) else thisMonth.plusYears(1).withMonth(4)
            listOf("今月" to thisMonth, "来月" to thisMonth.plusMonths(1), "${nextApril.year}年4月" to nextApril).forEach { (label, month) ->
                FilterChip(
                    selected = rateMonth == month.toApiMonth(),
                    onClick = {
                        rateMonth = month.toApiMonth()
                        rateError = null
                    },
                    label = { Text(label) },
                    enabled = !saving,
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = rateMonth,
                onValueChange = {
                    rateMonth = it.filter { ch -> ch.isDigit() || ch == '-' }.take(7)
                    rateError = null
                },
                label = { Text("適用開始月") },
                placeholder = { Text("2026-04") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f).testTag("workplace_rate_month"),
            )
            HermesTextField(
                value = rateYen,
                onValueChange = {
                    rateYen = it.filter(Char::isDigit)
                    rateError = null
                },
                label = { Text("改定後の時給（円）") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.weight(1f).testTag("workplace_rate_yen"),
            )
        }
        val (lastKeys, lastActions) = formKeyboard(focusManager, last = true)
        HermesTextField(
            value = rateNote,
            onValueChange = { rateNote = it },
            label = { Text("メモ（任意・例: 昇給）") },
            singleLine = true,
            enabled = !saving,
            keyboardOptions = lastKeys,
            keyboardActions = lastActions,
            modifier = Modifier.fillMaxWidth(),
        )
        rateError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        TextButton(
            onClick = ::addRate,
            enabled = !saving && rateMonth.isNotBlank() && rateYen.isNotBlank(),
            modifier = Modifier.testTag("workplace_rate_add"),
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("時給改定を追加")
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

@Composable
private fun WageRateRow(
    month: String,
    yen: Int?,
    note: String,
    onDelete: (() -> Unit)?,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    listOfNotNull(month, yen?.let(::formatYenJa)).joinToString("  "),
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = muted)
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "$month の改定を削除", modifier = Modifier.size(20.dp), tint = muted)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
