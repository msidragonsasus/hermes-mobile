package com.m57.hermescontrol.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

internal data class DeviceCalendarInfo(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    val writable: Boolean,
    val isPrimary: Boolean,
)

internal data class DeviceCalendarPrefs(
    val enabled: Boolean = false,
    val selectedCalendarIds: Set<Long> = emptySet(),
    val writeCalendarId: Long? = null,
)

internal object DeviceCalendarBridge {
    private const val PREFS_NAME = "hermes_device_calendar"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SELECTED_IDS = "selected_ids"
    private const val KEY_WRITE_ID = "write_id"
    private val TIMESTAMP_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    private val HERMES_MARKER_RE = Regex("""\[hermes-id:([^\]]+)]""")

    fun hasReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun hasWritePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun loadPrefs(context: Context): DeviceCalendarPrefs {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = sp.getBoolean(KEY_ENABLED, false)
        val rawSet = sp.getStringSet(KEY_SELECTED_IDS, emptySet()).orEmpty()
        val ids = rawSet.mapNotNull { it.toLongOrNull() }.toSet()
        val writeId = sp.getLong(KEY_WRITE_ID, -1L).takeIf { it > 0L }
        return DeviceCalendarPrefs(enabled = enabled, selectedCalendarIds = ids, writeCalendarId = writeId)
    }

    fun savePrefs(
        context: Context,
        prefs: DeviceCalendarPrefs,
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putBoolean(KEY_ENABLED, prefs.enabled)
            putStringSet(KEY_SELECTED_IDS, prefs.selectedCalendarIds.map { it.toString() }.toSet())
            putLong(KEY_WRITE_ID, prefs.writeCalendarId ?: -1L)
            apply()
        }
    }

    fun listCalendars(context: Context): List<DeviceCalendarInfo> {
        if (!hasReadPermission(context)) return emptyList()
        val projection =
            arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.VISIBLE,
            )
        val result = mutableListOf<DeviceCalendarInfo>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} ASC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1).orEmpty().ifBlank { "カレンダー $id" }
                    val account = cursor.getString(2).orEmpty()
                    val accountType = cursor.getString(3).orEmpty()
                    val access = cursor.getInt(4)
                    val primary = cursor.getInt(5) == 1
                    result.add(
                        DeviceCalendarInfo(
                            id = id,
                            displayName = name,
                            accountName = account,
                            accountType = accountType,
                            writable = access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR,
                            isPrimary = primary,
                        ),
                    )
                }
            }
        }
        return result
    }

    fun queryMonthEvents(
        context: Context,
        month: YearMonth,
    ): List<CalendarEntry> {
        val prefs = loadPrefs(context)
        if (!prefs.enabled || !hasReadPermission(context)) return emptyList()
        val startMillis = month.atDay(1).atStartOfDay(CALENDAR_ZONE).toInstant().toEpochMilli()
        val endMillis = month.atEndOfMonth().plusDays(1).atStartOfDay(CALENDAR_ZONE).toInstant().toEpochMilli() - 1L
        return queryRange(context, startMillis, endMillis, prefs.selectedCalendarIds)
    }

    fun queryDayEvents(
        context: Context,
        day: LocalDate,
    ): List<CalendarEntry> {
        val prefs = loadPrefs(context)
        if (!prefs.enabled || !hasReadPermission(context)) return emptyList()
        val startMillis = day.atStartOfDay(CALENDAR_ZONE).toInstant().toEpochMilli()
        val endMillis = day.plusDays(1).atStartOfDay(CALENDAR_ZONE).toInstant().toEpochMilli() - 1L
        return queryRange(context, startMillis, endMillis, prefs.selectedCalendarIds)
    }

    private fun queryRange(
        context: Context,
        startMillis: Long,
        endMillis: Long,
        selectedCalendarIds: Set<Long>,
    ): List<CalendarEntry> {
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, startMillis)
        ContentUris.appendId(uriBuilder, endMillis)
        val projection =
            arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.STATUS,
            )
        val out = mutableListOf<CalendarEntry>()
        runCatching {
            context.contentResolver.query(
                uriBuilder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val eventId = cursor.getLong(0)
                    val calendarId = cursor.getLong(1)
                    if (selectedCalendarIds.isNotEmpty() && calendarId !in selectedCalendarIds) continue
                    val status = cursor.getInt(7)
                    if (status == CalendarContract.Events.STATUS_CANCELED) continue
                    val title = cursor.getString(2).orEmpty().trim().ifEmpty { "(無題の予定)" }
                    val beginMs = cursor.getLong(3)
                    val endMs = cursor.getLong(4).coerceAtLeast(beginMs + 30 * 60_000L)
                    val allDay = cursor.getInt(5) == 1
                    val description = cursor.getString(6).orEmpty()
                    val marker = HERMES_MARKER_RE.find(description)?.groupValues?.getOrNull(1)

                    val (startStr, endStr) =
                        if (allDay) {
                            // Android all-day events are stored in UTC midnight
                            val startDate = Instant.ofEpochMilli(beginMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                            val endExclusive = Instant.ofEpochMilli(endMs).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                            val lastDay =
                                if (endExclusive.isAfter(startDate)) endExclusive.minusDays(1) else startDate
                            "${startDate}T00:00" to "${lastDay}T23:59"
                        } else {
                            val s = Instant.ofEpochMilli(beginMs).atZone(CALENDAR_ZONE).toLocalDateTime()
                            val e = Instant.ofEpochMilli(endMs).atZone(CALENDAR_ZONE).toLocalDateTime()
                            s.format(TIMESTAMP_FMT) to e.format(TIMESTAMP_FMT)
                        }

                    out.add(
                        CalendarEntry(
                            id = "dev:$calendarId:$eventId:$beginMs",
                            kind = "event",
                            title = title,
                            start = startStr,
                            end = endStr,
                            source = "device",
                            sourceRef = marker?.let { "hermes:$it" } ?: "device:$eventId",
                            note = description.take(300).takeIf { it.isNotBlank() },
                            allDay = allDay,
                            readonly = true,
                        ),
                    )
                }
            }
        }
        return out
    }

    /** Idempotently writes or updates a Hermes entry inside the chosen writable device calendar. */
    fun exportEntryToDeviceCalendar(
        context: Context,
        entry: CalendarEntry,
        preferredCalendarId: Long? = null,
    ): Result<Long> {
        if (!hasWritePermission(context)) {
            return Result.failure(IllegalStateException("端末カレンダーへの書き込み権限がありません"))
        }
        val startDt =
            parseCalendarTimestamp(entry.start)
                ?: return Result.failure(IllegalArgumentException("開始日時が不正です"))
        val endDt =
            parseCalendarTimestamp(entry.end)
                ?: return Result.failure(IllegalArgumentException("終了日時が不正です"))
        val calendars = listCalendars(context).filter { it.writable }
        val targetCalId =
            preferredCalendarId?.takeIf { id -> calendars.any { it.id == id } }
                ?: loadPrefs(context).writeCalendarId?.takeIf { id -> calendars.any { it.id == id } }
                ?: calendars.firstOrNull { it.isPrimary }?.id
                ?: calendars.firstOrNull()?.id
                ?: return Result.failure(IllegalStateException("書き込み可能な端末カレンダーが見つかりません"))

        val prefix = when (entry.kind) {
            "shift" -> "[シフト] "
            "deadline" -> "[締切] "
            else -> ""
        }
        val title = if (prefix.isNotEmpty() && !entry.title.startsWith(prefix.trim())) prefix + entry.title else entry.title
        val marker = "[hermes-id:${entry.id}]"
        val description =
            buildList {
                entry.note?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (entry.isShift) formatShiftMeta(entry)?.let { add(it) }
                entry.url?.takeIf { it.isNotBlank() }?.let { add(it) }
                add(marker)
            }.joinToString("\n")

        val values =
            ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, targetCalId)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DESCRIPTION, description)
                put(CalendarContract.Events.DTSTART, startDt.atZone(CALENDAR_ZONE).toInstant().toEpochMilli())
                put(CalendarContract.Events.DTEND, endDt.atZone(CALENDAR_ZONE).toInstant().toEpochMilli())
                put(CalendarContract.Events.EVENT_TIMEZONE, CALENDAR_ZONE.id)
            }

        return runCatching {
            val existingId = findExistingExportedEventId(context, targetCalId, marker)
            if (existingId != null) {
                val updateUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingId)
                context.contentResolver.update(updateUri, values, null, null)
                existingId
            } else {
                val inserted =
                    context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                        ?: throw IllegalStateException("端末カレンダーへの登録に失敗しました")
                ContentUris.parseId(inserted)
            }
        }
    }

    private fun findExistingExportedEventId(
        context: Context,
        calendarId: Long,
        marker: String,
    ): Long? {
        if (!hasReadPermission(context)) return null
        return runCatching {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID),
                "${CalendarContract.Events.CALENDAR_ID} = ? AND ${CalendarContract.Events.DESCRIPTION} LIKE ? AND ${CalendarContract.Events.DELETED} = 0",
                arrayOf(calendarId.toString(), "%$marker%"),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        }.getOrNull()
    }

    /** Opens the user's installed phone calendar app at the entry's date/time. */
    fun openInDeviceCalendarApp(
        context: Context,
        entry: CalendarEntry,
    ): Boolean {
        val millis =
            parseCalendarTimestamp(entry.start)?.atZone(CALENDAR_ZONE)?.toInstant()?.toEpochMilli()
                ?: System.currentTimeMillis()
        val uri =
            CalendarContract.CONTENT_URI
                .buildUpon()
                .appendPath("time")
                .appendPath(millis.toString())
                .build()
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
