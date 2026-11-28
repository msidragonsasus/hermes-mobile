package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.homeFailureOf
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

internal sealed interface CalendarEditorTarget {
    data class Create(
        val initialDate: LocalDate,
        val initialKind: String = "shift",
    ) : CalendarEditorTarget

    data class Edit(
        val entry: CalendarEntry,
    ) : CalendarEditorTarget
}

private enum class DateFieldTarget { START, END }

private enum class TimeFieldTarget { START, END }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CalendarEditorSheet(
    target: CalendarEditorTarget,
    saving: Boolean,
    workplaces: List<Workplace> = emptyList(),
    googleConnected: Boolean = false,
    settings: CalendarSettings = CalendarSettings(),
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
        when (target) {
            is CalendarEditorTarget.Create -> target.initialKind
            is CalendarEditorTarget.Edit -> target.entry.kind
        }
    val sheetKey = existing?.id ?: "new:$initialDate:$initialKind"
    var kind by rememberSaveable(sheetKey) { mutableStateOf(initialKind) }
    var selectedWorkplaceId by rememberSaveable(sheetKey) { mutableStateOf(existing?.workplaceId) }
    var title by rememberSaveable(sheetKey) { mutableStateOf(existing?.title.orEmpty()) }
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
    // Blank inherits the workplace's effective-dated wage; only a real override is pre-filled.
    var hourlyYenText by rememberSaveable(sheetKey) {
        mutableStateOf(
            existing
                ?.takeIf { it.hourlyYenIsOverride || it.workplaceId == null }
                ?.hourlyYen
                ?.toString()
                .orEmpty(),
        )
    }
    var breakEditedManually by rememberSaveable(sheetKey) { mutableStateOf(existing != null) }
    var breakAutoFilled by rememberSaveable(sheetKey) { mutableStateOf(false) }
    var transportText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.transportYen?.toString().orEmpty())
    }
    var noteText by rememberSaveable(sheetKey) {
        mutableStateOf(existing?.note.orEmpty())
    }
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

    val selectedWorkplace = remember(workplaces, selectedWorkplaceId) {
        workplaces.firstOrNull { it.id == selectedWorkplaceId }
    }
    val resolvedRate = remember(selectedWorkplace, startDate) { selectedWorkplace?.effectiveRateForDate(startDate) }

    // Break follows the workplace's shift-length rules until the user types their own value.
    LaunchedEffect(kind, startDate, startTime, endDate, endTime, selectedWorkplace, breakEditedManually) {
        val workplace = selectedWorkplace
        if (kind != "shift" || workplace == null || breakEditedManually) return@LaunchedEffect
        val minutes = durationMinutes("${startDate.trim()}T${startTime.trim()}", "${endDate.trim()}T${endTime.trim()}")
        if (minutes == null || minutes <= 0) return@LaunchedEffect
        val suggested = workplace.defaultBreakMinutesForShift(minutes)
        breakText = if (suggested > 0) suggested.toString() else ""
        breakAutoFilled = true
    }

    val validation =
        remember(
            kind,
            title,
            startDate,
            startTime,
            endDate,
            endTime,
            breakText,
            hourlyYenText,
            selectedWorkplace,
            transportText,
            noteText,
            pushToGoogle,
            googleConnected,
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
            )
        }

    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val focusManager = LocalFocusManager.current
    val (textKeys, textActions) = formKeyboard(focusManager)
    val (numberKeys, numberActions) = formKeyboard(focusManager, KeyboardType.Number)
    val (lastKeys, lastActions) = formKeyboard(focusManager, last = true)

    CalendarFormDialog(
        title = if (existing == null) "予定・シフト・締切を追加" else "予定・シフトを編集",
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
        run {

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                FilterChip(
                    selected = kind == "shift",
                    onClick = {
                        kind = "shift"
                        if (existing == null) pushToGoogle = settings.googleAutoPushShifts
                    },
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
                FilterChip(
                    selected = kind == "deadline",
                    onClick = {
                        kind = "deadline"
                        if (existing == null) {
                            if (startTime == "18:00" && endTime == "22:00") {
                                startTime = "23:00"
                                endTime = "23:59"
                            }
                            pushToGoogle = settings.googleAutoPushDeadlines
                        }
                    },
                    label = { Text("重要な締切") },
                    enabled = !saving,
                    modifier = Modifier.testTag("calendar_kind_deadline"),
                )
            }

            if (kind == "shift" && workplaces.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    Text(
                        text = "勤務先プリセット",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                        FilterChip(
                            selected = selectedWorkplaceId == null,
                            onClick = { selectedWorkplaceId = null },
                            label = { Text("指定なし") },
                            enabled = !saving,
                        )
                        workplaces.forEach { wp ->
                            FilterChip(
                                selected = selectedWorkplaceId == wp.id,
                                onClick = {
                                    val prevName = selectedWorkplace?.name
                                    selectedWorkplaceId = wp.id
                                    if (title.isBlank() || title == prevName) {
                                        title = wp.name
                                    }
                                    // Inherit wage and transport from the workplace's dated rates.
                                    hourlyYenText = ""
                                    transportText = ""
                                    breakEditedManually = false
                                },
                                label = {
                                    Text("${wp.name} (${formatYenJa(wp.effectiveRateForDate(startDate).hourlyYen)})")
                                },
                                enabled = !saving,
                            )
                        }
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
                        when (kind) {
                            "shift" -> "勤務先・シフト名"
                            "deadline" -> "締切の件名"
                            else -> "件名"
                        },
                    )
                },
                placeholder = {
                    Text(
                        when (kind) {
                            "shift" -> "例: コンビニ夜勤"
                            "deadline" -> "例: インターンES提出"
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

            if (kind != "deadline") {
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
                    HermesTextField(
                        value = hourlyYenText,
                        onValueChange = {
                            hourlyYenText = it.filter(Char::isDigit)
                            submitError = null
                        },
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
                HermesTextField(
                    value = transportText,
                    onValueChange = {
                        transportText = it.filter(Char::isDigit)
                        submitError = null
                    },
                    label = { Text("交通費（円・任意）") },
                    placeholder = { Text(resolvedRate?.transportYen?.toString() ?: "0") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = numberKeys,
                    keyboardActions = numberActions,
                    modifier = Modifier.fillMaxWidth(),
                )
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
                                if (pay.weekendBonusYen > 0) add("土日+${formatYenJa(pay.weekendBonusYen)}")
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
                    if (title.isNotBlank() || existing != null) {
                        Text(
                            text = validation.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (googleConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = pushToGoogle,
                        onCheckedChange = { pushToGoogle = it },
                        enabled = !saving,
                    )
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
                                onSuccess = { onDismiss() },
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
