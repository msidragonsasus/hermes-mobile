package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.homeFailureOf
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

internal sealed interface CalendarEditorTarget {
    data class Create(
        val initialDate: LocalDate,
    ) : CalendarEditorTarget

    data class Edit(
        val entry: CalendarEntry,
    ) : CalendarEditorTarget
}

private enum class DateFieldTarget { START, END }

private enum class TimeFieldTarget { START, END }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalendarEditorSheet(
    target: CalendarEditorTarget,
    saving: Boolean,
    onSave: suspend (existingId: String?, request: CalendarEntryRequest) -> Result<CalendarEntry>,
    onDelete: suspend (entry: CalendarEntry) -> Result<Unit>,
    onDismiss: () -> Unit,
) {
    val existing = (target as? CalendarEditorTarget.Edit)?.entry
    val initialDate =
        when (target) {
            is CalendarEditorTarget.Create -> target.initialDate.toString()
            is CalendarEditorTarget.Edit -> target.entry.start.take(10)
        }
    val sheetKey = existing?.id ?: "new:$initialDate"
    var kind by rememberSaveable(sheetKey) { mutableStateOf(existing?.kind ?: "shift") }
    var title by rememberSaveable(sheetKey) { mutableStateOf(existing?.title.orEmpty()) }
    var startDate by rememberSaveable(sheetKey) { mutableStateOf(existing?.start?.take(10) ?: initialDate) }
    var startTime by rememberSaveable(sheetKey) { mutableStateOf(existing?.start?.substring(11, 16) ?: "18:00") }
    var endDate by rememberSaveable(sheetKey) { mutableStateOf(existing?.end?.take(10) ?: initialDate) }
    var endTime by rememberSaveable(sheetKey) { mutableStateOf(existing?.end?.substring(11, 16) ?: "22:00") }
    var breakText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.breakMinutes?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var hourlyYenText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.hourlyYen?.toString().orEmpty())
    }
    var submitError by remember(sheetKey) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember(sheetKey) { mutableStateOf(false) }
    var activeDatePicker by remember { mutableStateOf<DateFieldTarget?>(null) }
    var activeTimePicker by remember { mutableStateOf<TimeFieldTarget?>(null) }

    val validation =
        remember(kind, title, startDate, startTime, endDate, endTime, breakText, hourlyYenText) {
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
            )
        }

    val coroutine = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val spacing = LocalSpacing.current

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = sheetState,
        modifier = Modifier.testTag("calendar_editor_sheet"),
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
            Text(
                text = if (existing == null) "予定・シフトを追加" else "予定・シフトを編集",
                style = MaterialTheme.typography.titleLarge,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = kind == "shift",
                    onClick = { kind = "shift" },
                    label = { Text("勤務シフト") },
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_kind_shift"),
                )
                FilterChip(
                    selected = kind == "event",
                    onClick = { kind = "event" },
                    label = { Text("予定") },
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_kind_event"),
                )
            }

            HermesTextField(
                value = title,
                onValueChange = {
                    title = it
                    submitError = null
                },
                label = { Text(if (kind == "shift") "勤務先・シフト名" else "件名") },
                placeholder = { Text(if (kind == "shift") "例: コンビニ夜勤" else "例: 歯医者") },
                singleLine = true,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().testTag("calendar_title_input"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                HermesTextField(
                    value = startDate,
                    onValueChange = {
                        startDate = it
                        submitError = null
                    },
                    label = { Text("開始日") },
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
                    onValueChange = {
                        startTime = it
                        submitError = null
                    },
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                HermesTextField(
                    value = endDate,
                    onValueChange = {
                        endDate = it
                        submitError = null
                    },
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
                    onValueChange = {
                        endTime = it
                        submitError = null
                    },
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

            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        runCatching { LocalDate.parse(startDate.trim()) }
                            .onSuccess { endDate = it.toString() }
                    },
                    enabled = !saving,
                ) {
                    Text("同日終了")
                }
                TextButton(
                    onClick = {
                        runCatching { LocalDate.parse(startDate.trim()) }
                            .onSuccess { endDate = it.plusDays(1).toString() }
                    },
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_next_day_button"),
                ) {
                    Text("翌日終了（夜勤）")
                }
            }

            if (kind == "shift") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    HermesTextField(
                        value = breakText,
                        onValueChange = {
                            breakText = it.filter(Char::isDigit)
                            submitError = null
                        },
                        label = { Text("休憩（分）") },
                        placeholder = { Text("0") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("calendar_break_input"),
                    )
                    HermesTextField(
                        value = hourlyYenText,
                        onValueChange = {
                            hourlyYenText = it.filter(Char::isDigit)
                            submitError = null
                        },
                        label = { Text("時給（円・任意）") },
                        placeholder = { Text("1200") },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("calendar_wage_input"),
                    )
                }
            }

            when (validation) {
                is EntryValidation.Valid -> {
                    val preview =
                        buildList {
                            validation.paidMinutes?.let { add("実働 ${formatDurationJa(it)}") }
                            validation.estimatedYen?.let { add("概算 ${formatYenJa(it)}") }
                        }.joinToString(" · ")
                    if (preview.isNotEmpty()) {
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is EntryValidation.Invalid -> {
                    if (title.isNotBlank() || existing != null) {
                        Text(
                            text = validation.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            submitError?.let { errorText ->
                InlineNotice(text = errorText, tone = NoticeTone.Error)
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                TextButton(
                    onClick = onDismiss,
                    enabled = !saving,
                ) {
                    Text("キャンセル")
                }
                Button(
                    onClick = {
                        val valid = validation as? EntryValidation.Valid ?: return@Button
                        coroutine.launch {
                            submitError = null
                            val result = onSave(existing?.id, valid.request)
                            result.fold(
                                onSuccess = {
                                    sheetState.hide()
                                    if (!sheetState.isVisible) onDismiss()
                                },
                                onFailure = { error ->
                                    submitError = calendarErrorMessage(error)
                                },
                            )
                        }
                    },
                    enabled = !saving && validation is EntryValidation.Valid,
                    modifier = Modifier.testTag("calendar_save_button"),
                ) {
                    Text(if (saving) "保存中…" else if (existing == null) "追加" else "保存")
                }
            }
        }
    }

    activeDatePicker?.let { pickerTarget ->
        val raw = if (pickerTarget == DateFieldTarget.START) startDate else endDate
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
                            if (pickerTarget == DateFieldTarget.START) {
                                val previousStart = runCatching { LocalDate.parse(startDate.trim()) }.getOrNull()
                                val previousEnd = runCatching { LocalDate.parse(endDate.trim()) }.getOrNull()
                                startDate = iso
                                if (previousStart != null && previousEnd != null && previousEnd == previousStart) {
                                    endDate = iso
                                } else if (previousEnd != null && previousEnd.isBefore(picked)) {
                                    endDate = iso
                                }
                            } else {
                                endDate = iso
                            }
                        }
                        activeDatePicker = null
                    },
                ) {
                    Text("決定")
                }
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
        val state =
            rememberTimePickerState(
                initialHour = parsed.hour,
                initialMinute = parsed.minute,
                is24Hour = true,
            )
        AlertDialog(
            onDismissRequest = { activeTimePicker = null },
            title = { Text(if (pickerTarget == TimeFieldTarget.START) "開始時刻" else "終了時刻") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val formatted = "%02d:%02d".format(state.hour, state.minute)
                        if (pickerTarget == TimeFieldTarget.START) {
                            startTime = formatted
                        } else {
                            endTime = formatted
                        }
                        activeTimePicker = null
                    },
                ) {
                    Text("決定")
                }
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
                            val result = onDelete(existing)
                            result.fold(
                                onSuccess = {
                                    sheetState.hide()
                                    if (!sheetState.isVisible) onDismiss()
                                },
                                onFailure = { error ->
                                    submitError = calendarErrorMessage(error)
                                },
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

internal fun calendarErrorMessage(error: Throwable): String =
    when (homeFailureOf(error)) {
        HomeFailure.AuthRequired -> "ログインが必要です。接続設定を確認してください。"
        HomeFailure.NotGated -> "この接続方式ではカレンダーを保存できません。"
        HomeFailure.Offline -> "オフラインのためサーバーへ保存できませんでした。"
        is HomeFailure.ServerOutdated -> "サーバーに hermes_calendar プラグインが導入されていません。"
        HomeFailure.ProfileUnavailable -> "接続プロファイルを確認できません。"
        else -> "保存できませんでした。入力内容と接続状態を確認してください。"
    }
