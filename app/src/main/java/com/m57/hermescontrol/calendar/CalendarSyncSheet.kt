package com.m57.hermescontrol.calendar

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SettingsFootnote
import com.m57.hermescontrol.ui.common.SettingsGroup
import com.m57.hermescontrol.ui.common.SettingsGroupLabel
import com.m57.hermescontrol.ui.common.SettingsRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CalendarSyncSheet(
    settings: CalendarSettings,
    googleStatus: GoogleCalendarStatus,
    googleCalendars: List<GoogleCalendarInfo>,
    saving: Boolean,
    syncing: Boolean,
    onUpdateSettings: suspend (CalendarSettingsPatch) -> Result<CalendarSettings>,
    onTriggerSync: suspend (pushDeadlines: Boolean) -> Result<CalendarSyncResponse>,
    onDevicePrefsChanged: suspend () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var hasReadPerm by remember { mutableStateOf(DeviceCalendarBridge.hasReadPermission(context)) }
    var hasWritePerm by remember { mutableStateOf(DeviceCalendarBridge.hasWritePermission(context)) }
    var devicePrefs by remember { mutableStateOf(DeviceCalendarBridge.loadPrefs(context)) }
    var deviceCalendars by remember { mutableStateOf<List<DeviceCalendarInfo>>(emptyList()) }
    var feedback by remember { mutableStateOf<Pair<NoticeTone, String>?>(null) }

    suspend fun reloadDeviceList() {
        hasReadPerm = DeviceCalendarBridge.hasReadPermission(context)
        hasWritePerm = DeviceCalendarBridge.hasWritePermission(context)
        if (hasReadPerm) {
            deviceCalendars = withContext(Dispatchers.IO) { DeviceCalendarBridge.listCalendars(context) }
        }
    }

    LaunchedEffect(Unit) {
        reloadDeviceList()
    }

    val permLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            coroutine.launch {
                val readOk = results[Manifest.permission.READ_CALENDAR] == true || DeviceCalendarBridge.hasReadPermission(context)
                reloadDeviceList()
                if (readOk && !devicePrefs.enabled) {
                    val updated = devicePrefs.copy(enabled = true)
                    devicePrefs = updated
                    DeviceCalendarBridge.savePrefs(context, updated)
                    onDevicePrefsChanged()
                }
                feedback =
                    if (readOk) {
                        NoticeTone.Info to "端末カレンダーの権限を許可しました"
                    } else {
                        NoticeTone.Warning to "端末カレンダーの権限が拒否されました"
                    }
            }
        }

    fun applyPatch(patch: CalendarSettingsPatch) {
        coroutine.launch {
            feedback = null
            onUpdateSettings(patch).onFailure { err ->
                feedback = NoticeTone.Error to calendarErrorMessage(err)
            }
        }
    }

    fun updateDevicePrefs(transform: (DeviceCalendarPrefs) -> DeviceCalendarPrefs) {
        val next = transform(devicePrefs)
        devicePrefs = next
        DeviceCalendarBridge.savePrefs(context, next)
        coroutine.launch { onDevicePrefsChanged() }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!saving && !syncing) onDismiss() },
        sheetState = sheetState,
        modifier = Modifier.testTag("calendar_sync_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = spacing.md)
                    .padding(bottom = spacing.xl),
        ) {
            Text(
                text = "カレンダー連携・同期設定",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = spacing.md, vertical = spacing.xs),
            )

            feedback?.let { (tone, msg) ->
                InlineNotice(
                    text = msg,
                    tone = tone,
                    modifier = Modifier.padding(vertical = spacing.xs),
                )
            }

            // --- Section 1: Google Calendar ---
            SettingsGroupLabel("Googleカレンダー連携")
            SettingsGroup {
                row {
                    val accountLine =
                        when {
                            googleStatus.connected -> {
                                val acc = googleStatus.account?.takeIf { it.isNotBlank() } ?: "接続済み"
                                "$acc（${googleCalendars.size}件のカレンダー）"
                            }
                            !googleStatus.error.isNullOrBlank() -> "未接続: ${googleStatus.error}"
                            else -> "サーバーのGoogle認証トークンを確認できません"
                        }
                    SettingsRow(
                        title = "Googleカレンダーを読み込む",
                        subtitle = accountLine,
                        checked = settings.googleSyncEnabled,
                        enabled = !saving,
                        onCheckedChange = { applyPatch(CalendarSettingsPatch(googleSyncEnabled = it)) },
                        modifier = Modifier.testTag("sync_google_enabled"),
                    )
                }
                row {
                    SettingsRow(
                        title = "シフト保存時にGoogleへ自動反映",
                        subtitle = "Hermesで追加・編集した勤務シフトを書き込み先カレンダーへ同期",
                        checked = settings.googleAutoPushShifts,
                        enabled = !saving && googleStatus.connected,
                        onCheckedChange = { applyPatch(CalendarSettingsPatch(googleAutoPushShifts = it)) },
                    )
                }
                row {
                    SettingsRow(
                        title = "重要な締切をGoogleへ自動反映",
                        subtitle = "手動締切・就活・課題の重要な締切をGoogleへ書き出し",
                        checked = settings.googleAutoPushDeadlines,
                        enabled = !saving && googleStatus.connected,
                        onCheckedChange = { applyPatch(CalendarSettingsPatch(googleAutoPushDeadlines = it)) },
                    )
                }
            }

            if (googleStatus.connected && googleCalendars.isNotEmpty()) {
                SettingsGroupLabel("表示するGoogleカレンダー")
                SettingsGroup {
                    googleCalendars.forEach { cal ->
                        val activeIds =
                            settings.googleSelectedCalendars.ifEmpty {
                                listOfNotNull(googleCalendars.firstOrNull { it.primary }?.id ?: googleCalendars.firstOrNull()?.id)
                            }
                        val isSelected = cal.id in activeIds
                        row {
                            SettingsRow(
                                title = cal.summary,
                                subtitle =
                                    buildList {
                                        if (cal.primary) add("メイン")
                                        add(if (cal.writable) "書込可" else "閲覧のみ")
                                    }.joinToString(" · "),
                                checked = isSelected,
                                enabled = !saving,
                                onCheckedChange = { checked ->
                                    val updated =
                                        if (checked) {
                                            (activeIds + cal.id).distinct()
                                        } else {
                                            (activeIds - cal.id).ifEmpty { listOf(cal.id) }
                                        }
                                    applyPatch(CalendarSettingsPatch(googleSelectedCalendars = updated))
                                },
                            )
                        }
                    }
                }

                val writableCalendars = googleCalendars.filter { it.writable }
                if (writableCalendars.size > 1) {
                    SettingsGroupLabel("Googleの書き込み先カレンダー")
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.sm, vertical = spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        writableCalendars.forEach { cal ->
                            val selected =
                                settings.googleWriteCalendarId == cal.id ||
                                    (settings.googleWriteCalendarId == "primary" && cal.primary)
                            FilterChip(
                                selected = selected,
                                onClick = { applyPatch(CalendarSettingsPatch(googleWriteCalendarId = cal.id)) },
                                label = { Text(cal.summary) },
                                enabled = !saving,
                            )
                        }
                    }
                }
            }

            // --- Section 2: Phone / Device Calendar ---
            SettingsGroupLabel("スマホのカレンダーアプリ連携")
            if (!hasReadPerm) {
                SettingsGroup {
                    row {
                        SettingsRow(
                            title = "端末カレンダーにアクセス権限が必要です",
                            subtitle = "Android標準カレンダー（Google / Galaxy / 予定表アプリ等）の予定を統合・書き出しできます",
                            subtitleMaxLines = 3,
                        )
                    }
                }
                Spacer(Modifier.height(spacing.xs))
                OutlinedButton(
                    onClick = {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_CALENDAR,
                                Manifest.permission.WRITE_CALENDAR,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth().testTag("sync_request_device_perm"),
                ) {
                    Text("端末カレンダーの権限を許可")
                }
            } else {
                SettingsGroup {
                    row {
                        SettingsRow(
                            title = "スマホのカレンダー予定を表示",
                            subtitle =
                                if (hasWritePerm) {
                                    "読込・書込ともに利用可能（Google重複は自動除外）"
                                } else {
                                    "読込のみ許可（書込を許可すると端末カレンダーへ直接登録可能）"
                                },
                            checked = devicePrefs.enabled,
                            onCheckedChange = { enabled ->
                                updateDevicePrefs { it.copy(enabled = enabled) }
                            },
                            modifier = Modifier.testTag("sync_device_enabled"),
                        )
                    }
                    if (devicePrefs.enabled && deviceCalendars.isNotEmpty()) {
                        deviceCalendars.forEach { cal ->
                            val isSelected =
                                devicePrefs.selectedCalendarIds.isEmpty() || cal.id in devicePrefs.selectedCalendarIds
                            row {
                                SettingsRow(
                                    title = cal.displayName,
                                    subtitle =
                                        buildList {
                                            if (cal.accountName.isNotBlank()) add(cal.accountName)
                                            if (cal.isPrimary) add("メイン")
                                        }.joinToString(" · ").ifEmpty { null },
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        val base =
                                            devicePrefs.selectedCalendarIds.ifEmpty {
                                                deviceCalendars.map { it.id }.toSet()
                                            }
                                        val nextIds = if (checked) base + cal.id else base - cal.id
                                        updateDevicePrefs { it.copy(selectedCalendarIds = nextIds) }
                                    },
                                )
                            }
                        }
                    }
                }
                if (!hasWritePerm) {
                    Spacer(Modifier.height(spacing.xs))
                    OutlinedButton(
                        onClick = {
                            permLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_CALENDAR,
                                    Manifest.permission.WRITE_CALENDAR,
                                ),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("端末カレンダーへの書き込みも許可")
                    }
                }
            }
            SettingsFootnote("Googleカレンダーとスマホのカレンダーに同じ予定がある場合、重複しないように自動で1件にまとめます。")

            // --- Section 3: Automatic Deadlines ---
            SettingsGroupLabel("重要な締切の自動カレンダー登録")
            SettingsGroup {
                row {
                    SettingsRow(
                        title = "就活の締切・面接をカレンダーへ登録",
                        subtitle = "ES締切・選考締切・内定承諾期限・面接日程を自動同期",
                        checked = settings.deadlineSyncCareer,
                        enabled = !saving,
                        onCheckedChange = { applyPatch(CalendarSettingsPatch(deadlineSyncCareer = it)) },
                    )
                }
                row {
                    SettingsRow(
                        title = "課題・メールの締切をカレンダーへ登録",
                        subtitle = "manaba課題や重要メールの締切を自動同期",
                        checked = settings.deadlineSyncToday,
                        enabled = !saving,
                        onCheckedChange = { applyPatch(CalendarSettingsPatch(deadlineSyncToday = it)) },
                    )
                }
            }

            Spacer(Modifier.height(spacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Button(
                    onClick = {
                        coroutine.launch {
                            feedback = null
                            val res = onTriggerSync(settings.googleAutoPushDeadlines)
                            res.fold(
                                onSuccess = {
                                    feedback =
                                        NoticeTone.Info to
                                            if (it.pushedToGoogle > 0) {
                                                "同期完了（Googleへ${it.pushedToGoogle}件反映）"
                                            } else {
                                                "最新の予定・締切を同期しました"
                                            }
                                },
                                onFailure = { err ->
                                    feedback = NoticeTone.Error to calendarErrorMessage(err)
                                },
                            )
                        }
                    },
                    enabled = !syncing && !saving,
                    modifier = Modifier.weight(1f).testTag("sync_now_button"),
                ) {
                    Text(if (syncing) "同期中…" else "今すぐ同期")
                }
            }
        }
    }
}
