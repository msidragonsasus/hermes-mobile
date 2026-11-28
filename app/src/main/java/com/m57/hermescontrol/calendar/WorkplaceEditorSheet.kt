package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    var overtimeHoursText by rememberSaveable(sheetKey) {
        mutableStateOf(((existing?.overtimeThresholdMinutes ?: 480) / 60).toString())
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
    var cutoffDay by rememberSaveable(sheetKey) { mutableStateOf(existing?.cutoffDay ?: 0) }
    var submitError by remember(sheetKey) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember(sheetKey) { mutableStateOf(false) }

    val coroutine = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val spacing = LocalSpacing.current

    fun validate(): Result<WorkplaceRequest> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("勤務先名を入力してください"))
        val hourly = hourlyText.trim().toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("時給は整数で入力してください"))
        if (hourly < 0) return Result.failure(IllegalArgumentException("時給は0円以上で入力してください"))
        val nightMult = nightMultText.trim().toDoubleOrNull()?.coerceIn(1.0, 3.0)
            ?: return Result.failure(IllegalArgumentException("深夜割増率は数値（例: 1.25）で入力してください"))
        val otMult = overtimeMultText.trim().toDoubleOrNull()?.coerceIn(1.0, 3.0)
            ?: return Result.failure(IllegalArgumentException("残業割増率は数値（例: 1.25）で入力してください"))
        val otHours = overtimeHoursText.trim().toIntOrNull()?.coerceIn(1, 24) ?: 8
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
                overtimeThresholdMinutes = otHours * 60,
                weekendBonusYen = weekendBonus.coerceAtLeast(0),
                transportYen = transport.coerceAtLeast(0),
                defaultBreakMinutes = defaultBreak.coerceAtLeast(0),
                cutoffDay = cutoffDay.coerceIn(0, 28),
            ),
        )
    }

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = sheetState,
        modifier = Modifier.testTag("workplace_editor_sheet"),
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
                text = if (existing == null) "勤務先を追加" else "勤務先を編集",
                style = MaterialTheme.typography.titleLarge,
            )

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
                modifier = Modifier.fillMaxWidth().testTag("workplace_name_input"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                HermesTextField(
                    value = overtimeHoursText,
                    onValueChange = {
                        overtimeHoursText = it.filter(Char::isDigit)
                        submitError = null
                    },
                    label = { Text("残業基準（時間）") },
                    placeholder = { Text("8") },
                    singleLine = true,
                    enabled = !saving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            HermesTextField(
                value = breakText,
                onValueChange = {
                    breakText = it.filter(Char::isDigit)
                    submitError = null
                },
                label = { Text("デフォルト休憩（分）") },
                placeholder = { Text("0") },
                singleLine = true,
                enabled = !saving,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(
                    text = "給与の締め日",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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

            submitError?.let { InlineNotice(text = it, tone = NoticeTone.Error) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (existing != null) {
                    TextButton(
                        onClick = { showDeleteConfirm = true },
                        enabled = !saving,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Text("削除")
                    }
                }
                TextButton(onClick = onDismiss, enabled = !saving) { Text("キャンセル") }
                Button(
                    onClick = {
                        val reqResult = validate()
                        reqResult.fold(
                            onSuccess = { req ->
                                coroutine.launch {
                                    submitError = null
                                    onSave(existing?.id, req).fold(
                                        onSuccess = {
                                            sheetState.hide()
                                            if (!sheetState.isVisible) onDismiss()
                                        },
                                        onFailure = { err -> submitError = calendarErrorMessage(err) },
                                    )
                                }
                            },
                            onFailure = { err -> submitError = err.message },
                        )
                    },
                    enabled = !saving && name.isNotBlank(),
                    modifier = Modifier.testTag("workplace_save_button"),
                ) {
                    Text(if (saving) "保存中…" else if (existing == null) "追加" else "保存")
                }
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
                                onSuccess = {
                                    sheetState.hide()
                                    if (!sheetState.isVisible) onDismiss()
                                },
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
