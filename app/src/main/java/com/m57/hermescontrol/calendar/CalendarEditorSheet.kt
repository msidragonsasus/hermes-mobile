package com.m57.hermescontrol.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.HomeFoldRow
import com.m57.hermescontrol.home.homeFailureOf
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.math.abs

internal sealed interface CalendarEditorTarget {
    data class Create(
        val initialDate: LocalDate,
        val initialKind: String = "shift",
    ) : CalendarEditorTarget

    data class Edit(
        val entry: CalendarEntry,
    ) : CalendarEditorTarget
}

private enum class DateFieldTarget { START, END, PAYDAY }

private enum class TimeFieldTarget { START, END }

private val editorAdjJson = Json { ignoreUnknownKeys = true }

private val adjustmentsSaver =
    Saver<List<ShiftAdjustment>, String>(
        save = { editorAdjJson.encodeToString(it) },
        restore = { runCatching { editorAdjJson.decodeFromString<List<ShiftAdjustment>>(it) }.getOrDefault(emptyList()) },
    )

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CalendarEditorSheet(
    target: CalendarEditorTarget,
    saving: Boolean,
    workplaces: List<Workplace> = emptyList(),
    googleConnected: Boolean = false,
    settings: CalendarSettings = CalendarSettings(),
    shiftOnly: Boolean = false,
    onSave: suspend (existingId: String?, request: CalendarEntryRequest) -> Result<CalendarEntry>,
    onDelete: suspend (entry: CalendarEntry) -> Result<Unit>,
    onPushGoogle: (suspend (entryId: String) -> Result<CalendarEntry>)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val existing = (target as? CalendarEditorTarget.Edit)?.entry
    val initialDate =
        when (target) {
            is CalendarEditorTarget.Create -> target.initialDate.toString()
            is CalendarEditorTarget.Edit -> target.entry.start.take(10)
        }
    val initialKind =
        when {
            shiftOnly -> "shift"
            target is CalendarEditorTarget.Create -> target.initialKind
            target is CalendarEditorTarget.Edit -> target.entry.kind
            else -> "shift"
        }
    val sheetKey = existing?.id ?: "new:$initialDate:$initialKind:$shiftOnly"

    var kind by rememberSaveable(sheetKey) { mutableStateOf(initialKind) }
    var isOneOff by rememberSaveable(sheetKey) { mutableStateOf(existing?.isOneOff ?: false) }
    var selectedWorkplaceId by rememberSaveable(sheetKey) {
        mutableStateOf(if (existing?.isOneOff == true) null else existing?.workplaceId)
    }
    var title by rememberSaveable(sheetKey) { mutableStateOf(existing?.title.orEmpty()) }
    var oneOffColorKey by rememberSaveable(sheetKey) { mutableStateOf(existing?.colorKey ?: "tertiary") }
    var oneOffPayType by rememberSaveable(sheetKey) { mutableStateOf(existing?.payType ?: "hourly") }
    var paydayDateText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.paydayDate ?: initialDate)
    }

    var startDate by rememberSaveable(sheetKey) { mutableStateOf(existing?.start?.take(10) ?: initialDate) }
    var startTime by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing?.start?.substring(11, 16)
                ?: if (initialKind == "deadline") "23:00" else "18:00",
        )
    }
    var endDate by rememberSaveable(sheetKey) { mutableStateOf(existing?.end?.take(10) ?: initialDate) }
    var endTime by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing?.end?.substring(11, 16)
                ?: if (initialKind == "deadline") "23:59" else "22:00",
        )
    }
    var breakText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.breakMinutes?.takeIf { it > 0 }?.toString().orEmpty())
    }
    // Blank inherits the workplace's effective-dated wage; only a real override or one-off is pre-filled.
    var hourlyYenText by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing
                ?.takeIf { it.isOneOff || it.hourlyYenIsOverride || it.workplaceId == null }
                ?.hourlyYen
                ?.toString()
                .orEmpty(),
        )
    }
    var dailyYenText by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing
                ?.takeIf { it.isOneOff || it.dailyYenIsOverride || it.workplaceId == null }
                ?.dailyYen
                ?.toString()
                .orEmpty(),
        )
    }
    var breakEditedManually by rememberSaveable(sheetKey) { mutableStateOf(existing != null) }
    var breakAutoFilled by rememberSaveable(sheetKey) { mutableStateOf(false) }
    var transportText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.transportYen?.toString().orEmpty())
    }

    // One-off hourly optional allowances
    val hasExistingOneOffAdv =
        existing?.isOneOff == true &&
            (existing.nightMultiplier != null ||
                existing.nightBonusYenRate != null ||
                existing.overtimeMultiplier != null ||
                existing.overtimeBonusYenRate != null)
    var ooAdvEnabled by rememberSaveable(sheetKey) { mutableStateOf(hasExistingOneOffAdv) }
    var ooNightEnabled by rememberSaveable(sheetKey) {
        mutableStateOf((existing?.nightBonusYenRate ?: 0) > 0 || (existing?.nightMultiplier ?: 1.0) > 1.0)
    }
    var ooNightMode by rememberSaveable(sheetKey) { mutableStateOf(existing?.nightBonusMode ?: "percent") }
    var ooNightPctText by rememberSaveable(sheetKey) { mutableStateOf(multiplierToPercentText(existing?.nightMultiplier)) }
    var ooNightYenText by rememberSaveable(sheetKey) { mutableStateOf(existing?.nightBonusYenRate?.toString() ?: "300") }
    var ooOtEnabled by rememberSaveable(sheetKey) {
        mutableStateOf((existing?.overtimeBonusYenRate ?: 0) > 0 || (existing?.overtimeMultiplier ?: 1.0) > 1.0)
    }
    val initOoOtMin = existing?.overtimeThresholdMinutes ?: 480
    var ooOtHoursText by rememberSaveable(sheetKey) { mutableStateOf((initOoOtMin / 60).toString()) }
    var ooOtMinsText by rememberSaveable(sheetKey) { mutableStateOf((initOoOtMin % 60).toString()) }
    var ooOtMode by rememberSaveable(sheetKey) { mutableStateOf(existing?.overtimeBonusMode ?: "percent") }
    var ooOtPctText by rememberSaveable(sheetKey) { mutableStateOf(multiplierToPercentText(existing?.overtimeMultiplier)) }
    var ooOtYenText by rememberSaveable(sheetKey) { mutableStateOf(existing?.overtimeBonusYenRate?.toString() ?: "300") }

    // Shift adjustments (手当・天引)
    var adjustments by rememberSaveable(sheetKey, stateSaver = adjustmentsSaver) {
        mutableStateOf(existing?.adjustments.orEmpty())
    }
    var expandAdjustments by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.adjustments?.isNotEmpty() == true)
    }
    var adjPositive by rememberSaveable(sheetKey) { mutableStateOf(true) }
    var adjLabelText by rememberSaveable(sheetKey) { mutableStateOf("") }
    var adjAmountText by rememberSaveable(sheetKey) { mutableStateOf("") }

    var noteText by rememberSaveable(sheetKey) { mutableStateOf(existing?.note.orEmpty()) }
    var pushToGoogle by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing?.googleEventId != null ||
                (initialKind == "shift" && settings.googleAutoPushShifts) ||
                (initialKind == "deadline" && settings.googleAutoPushDeadlines),
        )
    }
    var submitError by remember(sheetKey) { mutableStateOf<String?>(null) }
    var actionNotice by remember(sheetKey) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember(sheetKey) { mutableStateOf(false) }
    var activeDatePicker by remember { mutableStateOf<DateFieldTarget?>(null) }
    var activeTimePicker by remember { mutableStateOf<TimeFieldTarget?>(null) }

    val selectedWorkplace =
        remember(workplaces, selectedWorkplaceId, isOneOff) {
            if (isOneOff) null else workplaces.firstOrNull { it.id == selectedWorkplaceId }
        }
    val resolvedRate = remember(selectedWorkplace, startDate) { selectedWorkplace?.effectiveRateForDate(startDate) }

    // Break follows the workplace's shift-length rules until the user edits the break field.
    LaunchedEffect(kind, startDate, startTime, endDate, endTime, selectedWorkplace, breakEditedManually, isOneOff) {
        val workplace = selectedWorkplace
        if (kind != "shift" || isOneOff || workplace == null || breakEditedManually) return@LaunchedEffect
        val minutes = durationMinutes("${startDate.trim()}T${startTime.trim()}", "${endDate.trim()}T${endTime.trim()}")
        if (minutes == null || minutes <= 0) return@LaunchedEffect
        val suggested = workplace.defaultBreakMinutesForShift(minutes)
        breakText = if (suggested > 0) suggested.toString() else ""
        breakAutoFilled = true
    }

    val ooNightMult =
        if (isOneOff && ooAdvEnabled && ooNightEnabled && ooNightMode == "percent") {
            percentTextToMultiplier(ooNightPctText).getOrNull()
        } else {
            null
        }
    val ooNightYen =
        if (isOneOff && ooAdvEnabled && ooNightEnabled && ooNightMode == "yen") {
            ooNightYenText.trim().toIntOrNull()
        } else {
            null
        }
    val ooOtThresh =
        if (isOneOff && ooAdvEnabled && ooOtEnabled) {
            val h = ooOtHoursText.trim().toIntOrNull() ?: 8
            val m = ooOtMinsText.trim().toIntOrNull() ?: 0
            (h * 60 + m).coerceIn(1, 1440)
        } else {
            null
        }
    val ooOtMult =
        if (isOneOff && ooAdvEnabled && ooOtEnabled && ooOtMode == "percent") {
            percentTextToMultiplier(ooOtPctText).getOrNull()
        } else {
            null
        }
    val ooOtYen =
        if (isOneOff && ooAdvEnabled && ooOtEnabled && ooOtMode == "yen") {
            ooOtYenText.trim().toIntOrNull()
        } else {
            null
        }

    val validation =
        remember(
            kind,
            isOneOff,
            oneOffPayType,
            oneOffColorKey,
            paydayDateText,
            title,
            startDate,
            startTime,
            endDate,
            endTime,
            breakText,
            hourlyYenText,
            dailyYenText,
            selectedWorkplace,
            transportText,
            noteText,
            pushToGoogle,
            googleConnected,
            ooAdvEnabled,
            ooNightEnabled,
            ooNightMode,
            ooNightMult,
            ooNightYen,
            ooOtEnabled,
            ooOtMode,
            ooOtThresh,
            ooOtMult,
            ooOtYen,
            adjustments,
        ) {
            validateCalendarInput(
                id = existing?.id,
                kind = kind,
                title = title,
                startDate = startDate,
                startTime = startTime,
                endDate = endDate,
                endTime = endTime,
                breakText = breakText,
                hourlyYenText = hourlyYenText,
                workplace = selectedWorkplace,
                transportYenText = transportText,
                noteText = noteText,
                pushToGoogle = if (googleConnected && pushToGoogle) true else null,
                isOneOff = isOneOff,
                payTypeOverride = if (isOneOff) oneOffPayType else null,
                dailyYenText = dailyYenText,
                paydayDateText = if (isOneOff) paydayDateText else "",
                colorKey = if (isOneOff) oneOffColorKey else null,
                nightBonusModeOverride = if (isOneOff && ooAdvEnabled && ooNightEnabled) ooNightMode else null,
                nightMultiplierOverride = ooNightMult,
                nightBonusYenOverride = ooNightYen,
                overtimeBonusModeOverride = if (isOneOff && ooAdvEnabled && ooOtEnabled) ooOtMode else null,
                overtimeMultiplierOverride = ooOtMult,
                overtimeBonusYenOverride = ooOtYen,
                overtimeThresholdMinutesOverride = ooOtThresh,
                adjustments = adjustments,
            )
        }

    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current
    val focusManager = LocalFocusManager.current
    val (textKeys, textActions) = formKeyboard(focusManager)
    val (numberKeys, numberActions) = formKeyboard(focusManager, KeyboardType.Number)
    val (lastKeys, lastActions) = formKeyboard(focusManager, last = true)

    CalendarFormDialog(
        title =
            when {
                shiftOnly && existing == null -> "シフトを追加"
                shiftOnly -> "シフトを編集"
                existing == null -> "予定・シフト・締切を追加"
                else -> "予定・シフトを編集"
            },
        primaryLabel = if (saving) "保存中…" else if (existing == null) "追加" else "保存",
        primaryEnabled = !saving && validation is EntryValidation.Valid,
        onPrimary = {
            val valid = validation as? EntryValidation.Valid ?: return@CalendarFormDialog
            coroutine.launch {
                submitError = null
                onSave(existing?.id, valid.request).fold(
                    onSuccess = { onDismiss() },
                    onFailure = { error -> submitError = calendarErrorMessage(error) },
                )
            }
        },
        onDismiss = { if (!saving) onDismiss() },
        dismissEnabled = !saving,
        modifier = Modifier.testTag("calendar_editor_sheet"),
    ) {
        if (!shiftOnly) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                FilterChip(
                    selected = kind == "shift",
                    onClick = {
                        kind = "shift"
                        if (existing == null) pushToGoogle = settings.googleAutoPushShifts
                    },
                    label = { Text("勤務シフト") },
                    border = null,
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_kind_shift"),
                )
                FilterChip(
                    selected = kind == "event",
                    onClick = { kind = "event"; isOneOff = false },
                    label = { Text("予定") },
                    border = null,
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_kind_event"),
                )
                FilterChip(
                    selected = kind == "deadline",
                    onClick = {
                        kind = "deadline"
                        isOneOff = false
                        if (existing == null) {
                            if (startTime == "18:00" && endTime == "22:00") {
                                startTime = "23:00"
                                endTime = "23:59"
                            }
                            pushToGoogle = settings.googleAutoPushDeadlines
                        }
                    },
                    label = { Text("重要な締切") },
                    border = null,
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_kind_deadline"),
                )
            }
        }

        if (kind == "shift") {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(
                    text = "勤務形態 / 勤務先",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    workplaces.forEach { wp ->
                        val rate = wp.effectiveRateForDate(startDate)
                        val (_, _, wpAccent) = workplaceColorTokens(wp.colorKey)
                        val wageBadge =
                            if (rate.payType == "daily" && rate.dailyYen != null) {
                                "日給 ${formatYenJa(rate.dailyYen)}"
                            } else {
                                formatYenJa(rate.hourlyYen)
                            }
                        FilterChip(
                            selected = !isOneOff && selectedWorkplaceId == wp.id,
                            onClick = {
                                val prevName = selectedWorkplace?.name
                                isOneOff = false
                                selectedWorkplaceId = wp.id
                                if (title.isBlank() || title == prevName || title == "単発バイト") {
                                    title = wp.name
                                }
                                hourlyYenText = ""
                                dailyYenText = ""
                                transportText = ""
                                breakEditedManually = false
                            },
                            leadingIcon = {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(wpAccent))
                            },
                            label = { Text("${wp.name} ($wageBadge)") },
                            border = null,
                            enabled = !saving,
                        )
                    }
                    FilterChip(
                        selected = isOneOff,
                        onClick = {
                            val prevName = selectedWorkplace?.name
                            isOneOff = true
                            selectedWorkplaceId = null
                            if (title == prevName) title = ""
                            if (paydayDateText.isBlank()) paydayDateText = startDate
                        },
                        label = { Text("単発バイト") },
                        border = null,
                        enabled = !saving,
                        modifier = Modifier.testTag("calendar_one_off_chip"),
                    )
                    FilterChip(
                        selected = !isOneOff && selectedWorkplaceId == null,
                        onClick = {
                            isOneOff = false
                            selectedWorkplaceId = null
                        },
                        label = { Text("指定なし") },
                        border = null,
                        enabled = !saving,
                    )
                }
            }
        }

        HermesTextField(
            value = title,
            onValueChange = {
                title = it
                submitError = null
            },
            label = {
                Text(
                    when {
                        kind == "shift" && isOneOff -> "単発バイト名（任意・空欄で「単発バイト」）"
                        kind == "shift" -> "勤務先・シフト名"
                        kind == "deadline" -> "締切の件名"
                        else -> "件名"
                    },
                )
            },
            placeholder = {
                Text(
                    when {
                        kind == "shift" && isOneOff -> "単発バイト（例: 引越し / 試験監督）"
                        kind == "shift" -> "例: コンビニ夜勤"
                        kind == "deadline" -> "例: インターンES提出"
                        else -> "例: 歯医者"
                    },
                )
            },
            singleLine = true,
            enabled = !saving,
            keyboardOptions = textKeys,
            keyboardActions = textActions,
            modifier = Modifier.fillMaxWidth().testTag("calendar_title_input"),
        )

        if (kind == "shift" && isOneOff) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text("表示色", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    WORKPLACE_COLOR_OPTIONS.forEach { option ->
                        WorkplaceColorChip(
                            option = option,
                            selected = oneOffColorKey == option.key,
                            enabled = !saving,
                            onClick = { oneOffColorKey = option.key },
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = startDate,
                onValueChange = { startDate = it; submitError = null },
                label = { Text(if (kind == "deadline") "締切日" else "開始日") },
                placeholder = { Text("YYYY-MM-DD") },
                singleLine = true,
                enabled = !saving,
                trailingIcon = {
                    IconButton(onClick = { activeDatePicker = DateFieldTarget.START }, enabled = !saving) {
                        Icon(Icons.Outlined.CalendarToday, contentDescription = "開始日を選択")
                    }
                },
                modifier = Modifier.weight(1.25f).testTag("calendar_start_date"),
            )
            HermesTextField(
                value = startTime,
                onValueChange = { startTime = it; submitError = null },
                label = { Text("開始時刻") },
                placeholder = { Text("HH:MM") },
                singleLine = true,
                enabled = !saving,
                trailingIcon = {
                    IconButton(onClick = { activeTimePicker = TimeFieldTarget.START }, enabled = !saving) {
                        Icon(Icons.Outlined.Schedule, contentDescription = "開始時刻を選択")
                    }
                },
                modifier = Modifier.weight(1f).testTag("calendar_start_time"),
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            HermesTextField(
                value = endDate,
                onValueChange = { endDate = it; submitError = null },
                label = { Text("終了日") },
                placeholder = { Text("YYYY-MM-DD") },
                singleLine = true,
                enabled = !saving,
                trailingIcon = {
                    IconButton(onClick = { activeDatePicker = DateFieldTarget.END }, enabled = !saving) {
                        Icon(Icons.Outlined.CalendarToday, contentDescription = "終了日を選択")
                    }
                },
                modifier = Modifier.weight(1.25f).testTag("calendar_end_date"),
            )
            HermesTextField(
                value = endTime,
                onValueChange = { endTime = it; submitError = null },
                label = { Text("終了時刻") },
                placeholder = { Text("HH:MM") },
                singleLine = true,
                enabled = !saving,
                trailingIcon = {
                    IconButton(onClick = { activeTimePicker = TimeFieldTarget.END }, enabled = !saving) {
                        Icon(Icons.Outlined.Schedule, contentDescription = "終了時刻を選択")
                    }
                },
                modifier = Modifier.weight(1f).testTag("calendar_end_time"),
            )
        }

        if (kind != "deadline") {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        runCatching { LocalDate.parse(startDate.trim()) }
                            .onSuccess { endDate = it.toString() }
                    },
                    enabled = !saving,
                ) { Text("同日終了") }
                TextButton(
                    onClick = {
                        runCatching { LocalDate.parse(startDate.trim()) }
                            .onSuccess { endDate = it.plusDays(1).toString() }
                    },
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_next_day_button"),
                ) { Text("翌日終了（夜勤）") }
            }
        }

        if (kind == "shift" && isOneOff) {
            // One-off direct pay fields
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                FilterChip(
                    selected = oneOffPayType == "hourly",
                    onClick = { oneOffPayType = "hourly"; submitError = null },
                    label = { Text("時給") },
                    border = null,
                    enabled = !saving,
                )
                FilterChip(
                    selected = oneOffPayType == "daily",
                    onClick = { oneOffPayType = "daily"; submitError = null },
                    label = { Text("日給") },
                    border = null,
                    enabled = !saving,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                if (oneOffPayType == "daily") {
                    HermesTextField(
                        value = dailyYenText,
                        onValueChange = { dailyYenText = it.filter(Char::isDigit); submitError = null },
                        label = { Text("日給（円）") },
                        placeholder = { Text("10000") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("calendar_one_off_daily_input"),
                    )
                } else {
                    HermesTextField(
                        value = hourlyYenText,
                        onValueChange = { hourlyYenText = it.filter(Char::isDigit); submitError = null },
                        label = { Text("時給（円）") },
                        placeholder = { Text("1300") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("calendar_wage_input"),
                    )
                    HermesTextField(
                        value = breakText,
                        onValueChange = {
                            breakText = it.filter(Char::isDigit)
                            breakEditedManually = true
                            submitError = null
                        },
                        label = { Text("休憩（分）") },
                        placeholder = { Text("0") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("calendar_break_input"),
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                HermesTextField(
                    value = paydayDateText,
                    onValueChange = { paydayDateText = it; submitError = null },
                    label = { Text("給料日（任意）") },
                    placeholder = { Text("YYYY-MM-DD") },
                    singleLine = true,
                    enabled = !saving,
                    trailingIcon = {
                        IconButton(onClick = { activeDatePicker = DateFieldTarget.PAYDAY }, enabled = !saving) {
                            Icon(Icons.Outlined.CalendarToday, contentDescription = "給料日を選択")
                        }
                    },
                    modifier = Modifier.weight(1.2f),
                )
                HermesTextField(
                    value = transportText,
                    onValueChange = { transportText = it.filter(Char::isDigit); submitError = null },
                    label = { Text("交通費（円）") },
                    placeholder = { Text("0") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.weight(1f),
                )
            }
            if (oneOffPayType == "hourly") {
                ProgressiveSwitchRow(
                    title = "深夜・残業の割増を設定",
                    checked = ooAdvEnabled,
                    enabled = !saving,
                    onCheckedChange = { ooAdvEnabled = it },
                )
                if (ooAdvEnabled) {
                    ProgressiveSwitchRow(
                        title = "深夜割増（22:00–05:00）",
                        checked = ooNightEnabled,
                        enabled = !saving,
                        onCheckedChange = { ooNightEnabled = it },
                    )
                    if (ooNightEnabled) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = ooNightMode == "percent", onClick = { ooNightMode = "percent" }, label = { Text("%") }, border = null, enabled = !saving)
                            FilterChip(selected = ooNightMode == "yen", onClick = { ooNightMode = "yen" }, label = { Text("+円") }, border = null, enabled = !saving)
                            HermesTextField(
                                value = if (ooNightMode == "yen") ooNightYenText else ooNightPctText,
                                onValueChange = { v -> if (ooNightMode == "yen") ooNightYenText = v.filter(Char::isDigit) else ooNightPctText = v.filter(Char::isDigit).take(3) },
                                label = { Text(if (ooNightMode == "yen") "深夜加算（+円/時）" else "深夜割増（%）") },
                                singleLine = true,
                                enabled = !saving,
                                keyboardOptions = numberKeys,
                                keyboardActions = numberActions,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    ProgressiveSwitchRow(
                        title = "残業割増",
                        checked = ooOtEnabled,
                        enabled = !saving,
                        onCheckedChange = { ooOtEnabled = it },
                    )
                    if (ooOtEnabled) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                            HermesTextField(
                                value = ooOtHoursText,
                                onValueChange = { ooOtHoursText = it.filter(Char::isDigit).take(2) },
                                label = { Text("適用（時間）") },
                                singleLine = true,
                                enabled = !saving,
                                keyboardOptions = numberKeys,
                                keyboardActions = numberActions,
                                modifier = Modifier.weight(1f),
                            )
                            HermesTextField(
                                value = ooOtMinsText,
                                onValueChange = { ooOtMinsText = it.filter(Char::isDigit).take(2) },
                                label = { Text("分") },
                                singleLine = true,
                                enabled = !saving,
                                keyboardOptions = numberKeys,
                                keyboardActions = numberActions,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = ooOtMode == "percent", onClick = { ooOtMode = "percent" }, label = { Text("%") }, border = null, enabled = !saving)
                            FilterChip(selected = ooOtMode == "yen", onClick = { ooOtMode = "yen" }, label = { Text("+円") }, border = null, enabled = !saving)
                            HermesTextField(
                                value = if (ooOtMode == "yen") ooOtYenText else ooOtPctText,
                                onValueChange = { v -> if (ooOtMode == "yen") ooOtYenText = v.filter(Char::isDigit) else ooOtPctText = v.filter(Char::isDigit).take(3) },
                                label = { Text(if (ooOtMode == "yen") "残業加算（+円/時）" else "残業割増（%）") },
                                singleLine = true,
                                enabled = !saving,
                                keyboardOptions = numberKeys,
                                keyboardActions = numberActions,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        } else if (kind == "shift") {
            val workplaceIsDaily = resolvedRate?.payType == "daily"
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                HermesTextField(
                    value = breakText,
                    onValueChange = {
                        breakText = it.filter(Char::isDigit)
                        breakEditedManually = true
                        breakAutoFilled = false
                        submitError = null
                    },
                    label = { Text("休憩（分）") },
                    placeholder = { Text("0") },
                    supportingText =
                        if (breakAutoFilled && selectedWorkplace != null) {
                            { Text("勤務先ルールから自動入力") }
                        } else {
                            null
                        },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.weight(1f).testTag("calendar_break_input"),
                )
                if (workplaceIsDaily) {
                    val dailyRateYen = resolvedRate.dailyYen
                    HermesTextField(
                        value = dailyYenText,
                        onValueChange = { dailyYenText = it.filter(Char::isDigit); submitError = null },
                        label = { Text("日給（円・任意）") },
                        placeholder = { Text(dailyRateYen?.toString() ?: "10000") },
                        supportingText =
                            dailyRateYen?.takeIf { dailyYenText.isBlank() }?.let { d ->
                                { Text("自動: 日給 ${formatYenJa(d)}") }
                            },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("calendar_daily_wage_override"),
                    )
                } else {
                    HermesTextField(
                        value = hourlyYenText,
                        onValueChange = { hourlyYenText = it.filter(Char::isDigit); submitError = null },
                        label = { Text("時給（円・任意）") },
                        placeholder = { Text(resolvedRate?.hourlyYen?.toString() ?: "1200") },
                        supportingText =
                            resolvedRate?.takeIf { hourlyYenText.isBlank() }?.let { rate ->
                                { Text("自動: ${formatYenJa(rate.hourlyYen)}（${rate.effectiveFrom?.take(7) ?: "基本"}適用）") }
                            },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(1f).testTag("calendar_wage_input"),
                    )
                }
            }
            HermesTextField(
                value = transportText,
                onValueChange = { transportText = it.filter(Char::isDigit); submitError = null },
                label = { Text("交通費（円・任意）") },
                placeholder = {
                    Text(
                        if (selectedWorkplace?.transportMode == "monthly") {
                            "月額固定（追加分のみ入力）"
                        } else {
                            resolvedRate?.transportYen?.toString() ?: "0"
                        },
                    )
                },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = numberKeys,
                keyboardActions = numberActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // --- Per-shift 手当・天引 ---
        if (kind == "shift") {
            HomeFoldRow(
                label = if (adjustments.isEmpty()) "手当・天引を追加（任意）" else "手当・天引（${adjustments.size}件）",
                expanded = expandAdjustments,
                onToggle = { expandAdjustments = !expandAdjustments },
                modifier = Modifier.testTag("calendar_adjustments_toggle"),
            )
            if (expandAdjustments) {
                if (adjustments.isNotEmpty()) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        adjustments.forEachIndexed { index, adj ->
                            val sign = if (adj.amountYen >= 0) "+" else "-"
                            val color = if (adj.amountYen >= 0) statusColors.success else statusColors.error
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(adj.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Text("$sign${formatYenJa(abs(adj.amountYen))}", style = MaterialTheme.typography.bodyMedium, color = color)
                                IconButton(
                                    onClick = { adjustments = adjustments.filterIndexed { i, _ -> i != index } },
                                    enabled = !saving,
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "項目を削除", modifier = Modifier.size(18.dp))
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = adjPositive,
                        onClick = { adjPositive = true },
                        label = { Text("手当 (+)") },
                        border = null,
                        enabled = !saving,
                    )
                    FilterChip(
                        selected = !adjPositive,
                        onClick = { adjPositive = false },
                        label = { Text("天引 (-)") },
                        border = null,
                        enabled = !saving,
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    HermesTextField(
                        value = adjLabelText,
                        onValueChange = { adjLabelText = it },
                        label = { Text("項目名") },
                        placeholder = { Text(if (adjPositive) "大入手当・交通補助" else "まかない・寮費") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = textKeys,
                        keyboardActions = textActions,
                        modifier = Modifier.weight(1.2f),
                    )
                    HermesTextField(
                        value = adjAmountText,
                        onValueChange = { adjAmountText = it.filter(Char::isDigit) },
                        label = { Text("金額（円）") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = numberKeys,
                        keyboardActions = numberActions,
                        modifier = Modifier.weight(0.9f),
                    )
                    TextButton(
                        onClick = {
                            val lbl = adjLabelText.trim()
                            val amt = adjAmountText.trim().toIntOrNull()
                            if (lbl.isNotEmpty() && amt != null && amt > 0) {
                                val signed = if (adjPositive) amt else -amt
                                adjustments = adjustments + ShiftAdjustment(lbl, signed)
                                adjLabelText = ""
                                adjAmountText = ""
                                focusManager.clearFocus()
                            }
                        },
                        enabled = !saving && adjLabelText.isNotBlank() && (adjAmountText.toIntOrNull() ?: 0) > 0,
                    ) { Text("追加") }
                }
            }
        }

        HermesTextField(
            value = noteText,
            onValueChange = { noteText = it },
            label = { Text("メモ（任意）") },
            placeholder = { Text("持ち物・URL・備考など") },
            singleLine = false,
            maxLines = 3,
            enabled = !saving,
            keyboardOptions = lastKeys,
            keyboardActions = lastActions,
            modifier = Modifier.fillMaxWidth(),
        )

        when (validation) {
            is EntryValidation.Valid -> {
                val pay = validation.payPreview
                if (pay != null) {
                    val preview =
                        buildList {
                            add("実働 ${formatDurationJa(pay.paidMinutes)}")
                            if (pay.nightMinutes > 0) add("深夜 ${formatDurationJa(pay.nightMinutes)}")
                            if (pay.nightBonusYen > 0) add("深夜+${formatYenJa(pay.nightBonusYen)}")
                            if (pay.overtimeBonusYen > 0) add("残業+${formatYenJa(pay.overtimeBonusYen)}")
                            if (pay.weekendBonusYen > 0) add("休日+${formatYenJa(pay.weekendBonusYen)}")
                            if (pay.adjustmentsYen != 0) {
                                val s = if (pay.adjustmentsYen > 0) "+" else "-"
                                add("手当/天引 $s${formatYenJa(abs(pay.adjustmentsYen))}")
                            }
                            if (pay.transportYen > 0) add("交通費 ${formatYenJa(pay.transportYen)}")
                            pay.totalYen?.let { add("概算 ${formatYenJa(it)}") }
                        }.joinToString(" · ")
                    if (preview.isNotEmpty()) {
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            is EntryValidation.Invalid -> {
                if (title.isNotBlank() || existing != null || isOneOff) {
                    Text(
                        text = validation.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        if (googleConnected) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = pushToGoogle, onCheckedChange = { pushToGoogle = it }, enabled = !saving)
                Text(
                    text =
                        if (existing?.googleEventId != null) {
                            "Googleカレンダーの同期済み予定も更新"
                        } else {
                            "保存と同時にGoogleカレンダーへ反映"
                        },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (existing != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                if (googleConnected && onPushGoogle != null) {
                    TextButton(
                        onClick = {
                            coroutine.launch {
                                actionNotice = null
                                onPushGoogle(existing.id).fold(
                                    onSuccess = { actionNotice = "Googleカレンダーに反映しました" },
                                    onFailure = { err -> submitError = calendarErrorMessage(err) },
                                )
                            }
                        },
                        enabled = !saving,
                    ) {
                        Text(if (existing.googleEventId != null) "Googleを再同期" else "Googleへ反映")
                    }
                }
                TextButton(
                    onClick = {
                        coroutine.launch {
                            val res =
                                withContext(Dispatchers.IO) {
                                    DeviceCalendarBridge.exportEntryToDeviceCalendar(context, existing)
                                }
                            res.fold(
                                onSuccess = { actionNotice = "端末カレンダーに登録しました" },
                                onFailure = { err -> submitError = err.message ?: "端末カレンダーへの登録に失敗しました" },
                            )
                        }
                    },
                    enabled = !saving,
                ) {
                    Text("端末カレンダーに登録")
                }
                TextButton(
                    onClick = { DeviceCalendarBridge.openInDeviceCalendarApp(context, existing) },
                    enabled = !saving,
                ) {
                    Text("カレンダーアプリで開く")
                }
            }
        }

        actionNotice?.let { InlineNotice(text = it, tone = NoticeTone.Info) }
        submitError?.let { InlineNotice(text = it, tone = NoticeTone.Error) }

        if (existing != null) {
            TextButton(
                onClick = { showDeleteConfirm = true },
                enabled = !saving,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("calendar_delete_button"),
            ) {
                Text("削除")
            }
        }
    }

    activeDatePicker?.let { pickerTarget ->
        val raw =
            when (pickerTarget) {
                DateFieldTarget.START -> startDate
                DateFieldTarget.END -> endDate
                DateFieldTarget.PAYDAY -> paydayDateText
            }
        val initialMillis =
            runCatching { LocalDate.parse(raw.trim()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
                .getOrNull()
        val state = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { activeDatePicker = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { millis ->
                            val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            val iso = picked.toString()
                            when (pickerTarget) {
                                DateFieldTarget.START -> {
                                    val previousStart = runCatching { LocalDate.parse(startDate.trim()) }.getOrNull()
                                    val previousEnd = runCatching { LocalDate.parse(endDate.trim()) }.getOrNull()
                                    startDate = iso
                                    if (previousStart != null && previousEnd != null && previousEnd == previousStart) {
                                        endDate = iso
                                    } else if (previousEnd != null && previousEnd.isBefore(picked)) {
                                        endDate = iso
                                    }
                                }
                                DateFieldTarget.END -> endDate = iso
                                DateFieldTarget.PAYDAY -> paydayDateText = iso
                            }
                        }
                        activeDatePicker = null
                    },
                ) { Text("決定") }
            },
            dismissButton = {
                TextButton(onClick = { activeDatePicker = null }) { Text("キャンセル") }
            },
        ) {
            DatePicker(state = state)
        }
    }

    activeTimePicker?.let { pickerTarget ->
        val raw = if (pickerTarget == TimeFieldTarget.START) startTime else endTime
        val parsed = runCatching { LocalTime.parse(raw.trim()) }.getOrDefault(LocalTime.of(18, 0))
        val state = rememberTimePickerState(initialHour = parsed.hour, initialMinute = parsed.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { activeTimePicker = null },
            title = { Text(if (pickerTarget == TimeFieldTarget.START) "開始時刻" else "終了時刻") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val formatted = "%02d:%02d".format(state.hour, state.minute)
                        if (pickerTarget == TimeFieldTarget.START) startTime = formatted else endTime = formatted
                        activeTimePicker = null
                    },
                ) { Text("決定") }
            },
            dismissButton = {
                TextButton(onClick = { activeTimePicker = null }) { Text("キャンセル") }
            },
        )
    }

    if (showDeleteConfirm && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("予定・シフトを削除しますか？") },
            text = { Text("「${existing.title}」をカレンダーから削除します。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        coroutine.launch {
                            submitError = null
                            onDelete(existing).fold(
                                onSuccess = { onDismiss() },
                                onFailure = { error -> submitError = calendarErrorMessage(error) },
                            )
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("削除") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("キャンセル") }
            },
        )
    }
}

internal fun calendarErrorMessage(error: Throwable): String =
    when (homeFailureOf(error)) {
        HomeFailure.AuthRequired -> "ログインが必要です。接続設定を確認してください。"
        HomeFailure.NotGated -> "この接続方式ではカレンダーを保存できません。"
        HomeFailure.Offline -> "オフラインのためサーバーへ保存できませんでした。"
        is HomeFailure.ServerOutdated -> "サーバーに hermes_calendar プラグインが導入されていません。"
        HomeFailure.ProfileUnavailable -> "接続プロファイルを確認できません。"
        else -> "保存できませんでした。入力内容と接続状態を確認してください。"
    }
