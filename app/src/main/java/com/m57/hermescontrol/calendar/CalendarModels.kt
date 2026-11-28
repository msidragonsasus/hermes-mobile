package com.m57.hermescontrol.calendar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.NumberFormat
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val CALENDAR_ZONE: ZoneId = ZoneId.of("Asia/Tokyo")
private val TIMESTAMP_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
private val MONTH_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM")

@Serializable
data class CalendarEntry(
    val id: String,
    val kind: String,
    val title: String,
    val start: String,
    val end: String,
    @SerialName("break_minutes") val breakMinutes: Int = 0,
    @SerialName("hourly_yen") val hourlyYen: Int? = null,
    @SerialName("paid_minutes") val paidMinutes: Int? = null,
    @SerialName("estimated_yen") val estimatedYen: Int? = null,
) {
    val isShift: Boolean get() = kind == "shift"

    val effectivePaidMinutes: Int?
        get() =
            if (!isShift) {
                null
            } else {
                paidMinutes ?: durationMinutes(start, end)?.let { (it - breakMinutes).coerceAtLeast(0) }
            }

    val effectiveEstimatedYen: Int?
        get() =
            if (!isShift) {
                null
            } else {
                estimatedYen ?: hourlyYen?.let { wage ->
                    effectivePaidMinutes?.let { minutes -> minutes * wage / 60 }
                }
            }
}

@Serializable
data class CalendarSummary(
    @SerialName("accounting_rule") val accountingRule: String = "start_date",
    @SerialName("shift_count") val shiftCount: Int = 0,
    @SerialName("paid_minutes") val paidMinutes: Int = 0,
    @SerialName("estimated_yen") val estimatedYen: Int = 0,
    @SerialName("unpriced_shift_count") val unpricedShiftCount: Int = 0,
    @SerialName("carry_in_shift_count") val carryInShiftCount: Int = 0,
    @SerialName("event_count") val eventCount: Int = 0,
)

@Serializable
data class CalendarMonthResponse(
    val month: String,
    val entries: List<CalendarEntry> = emptyList(),
    val summary: CalendarSummary = CalendarSummary(),
)

@Serializable
data class CalendarEntryRequest(
    val id: String? = null,
    val kind: String,
    val title: String,
    val start: String,
    val end: String,
    @SerialName("break_minutes") val breakMinutes: Int = 0,
    @SerialName("hourly_yen") val hourlyYen: Int? = null,
)

@Serializable
data class CalendarEntryResponse(
    val entry: CalendarEntry,
)

@Serializable
data class CalendarDeleteResponse(
    val id: String,
    val deleted: Boolean,
)

internal fun currentJstDate(): LocalDate = LocalDate.now(CALENDAR_ZONE)

internal fun YearMonth.toApiMonth(): String = format(MONTH_FORMATTER)

internal fun parseCalendarTimestamp(value: String): LocalDateTime? =
    runCatching { LocalDateTime.parse(value, TIMESTAMP_FORMATTER) }.getOrNull()

internal fun durationMinutes(
    start: String,
    end: String,
): Int? {
    val startTime = parseCalendarTimestamp(start) ?: return null
    val endTime = parseCalendarTimestamp(end) ?: return null
    return Duration.between(startTime, endTime).toMinutes().toInt()
}

internal fun CalendarEntry.overlapsDate(date: LocalDate): Boolean {
    val iso = date.toString()
    return start.take(10) <= iso && end > "${iso}T00:00"
}

internal fun entriesForDate(
    entries: List<CalendarEntry>,
    date: LocalDate,
): List<CalendarEntry> = entries.filter { it.overlapsDate(date) }

internal fun nextUpcomingEntry(
    entries: List<CalendarEntry>,
    today: LocalDate,
): CalendarEntry? {
    val todayIso = today.toString()
    return entries.firstOrNull { it.start.take(10) > todayIso }
}

/** Sunday-first cells for [month], padded with nulls on leading/trailing days. */
internal fun monthGridDays(month: YearMonth): List<LocalDate?> {
    val first = month.atDay(1)
    val leadingBlanks = first.dayOfWeek.value % 7
    val totalDays = month.lengthOfMonth()
    val cells = ArrayList<LocalDate?>(42)
    repeat(leadingBlanks) { cells.add(null) }
    for (day in 1..totalDays) {
        cells.add(month.atDay(day))
    }
    while (cells.size % 7 != 0) {
        cells.add(null)
    }
    return cells
}

/** Summarizes shifts accounted by their start date (YYYY-MM), matching the server contract. */
internal fun summarizeEntriesForMonth(
    month: YearMonth,
    entries: List<CalendarEntry>,
): CalendarSummary {
    val monthKey = month.toApiMonth()
    var shiftCount = 0
    var paidMinutes = 0
    var estimatedYen = 0
    var unpricedShiftCount = 0
    var carryInShiftCount = 0
    var eventCount = 0

    for (entry in entries) {
        if (entry.isShift) {
            if (entry.start.take(7) == monthKey) {
                shiftCount++
                paidMinutes += entry.effectivePaidMinutes ?: 0
                val yen = entry.effectiveEstimatedYen
                if (yen != null) {
                    estimatedYen += yen
                } else {
                    unpricedShiftCount++
                }
            } else {
                carryInShiftCount++
            }
        } else {
            eventCount++
        }
    }
    return CalendarSummary(
        accountingRule = "start_date",
        shiftCount = shiftCount,
        paidMinutes = paidMinutes,
        estimatedYen = estimatedYen,
        unpricedShiftCount = unpricedShiftCount,
        carryInShiftCount = carryInShiftCount,
        eventCount = eventCount,
    )
}

internal fun formatTimeRangeForDate(
    entry: CalendarEntry,
    date: LocalDate,
): String {
    val startDt = parseCalendarTimestamp(entry.start)
    val endDt = parseCalendarTimestamp(entry.end)
    if (startDt == null || endDt == null) return "${entry.start}–${entry.end}"
    val startDate = startDt.toLocalDate()
    val endDate = endDt.toLocalDate()
    val startClock = entry.start.substring(11, 16)
    val endClock = entry.end.substring(11, 16)
    return when {
        startDate == date && endDate == date -> "$startClock–$endClock"
        startDate == date && endDate == date.plusDays(1) -> "$startClock–翌$endClock"
        startDate == date -> "$startClock–${endDate.monthValue}/${endDate.dayOfMonth} $endClock"
        endDate == date -> "継続–$endClock"
        else -> "終日継続"
    }
}

internal fun formatDateHeaderJa(date: LocalDate): String {
    val weekdays = listOf("月", "火", "水", "木", "金", "土", "日")
    val weekday = weekdays[date.dayOfWeek.value - 1]
    return "${date.monthValue}月${date.dayOfMonth}日（$weekday）"
}

internal fun formatMonthTitleJa(month: YearMonth): String = "${month.year}年${month.monthValue}月"

internal fun formatDurationJa(minutes: Int): String {
    val safe = minutes.coerceAtLeast(0)
    val hours = safe / 60
    val mins = safe % 60
    return when {
        hours > 0 && mins > 0 -> "${hours}時間${mins}分"
        hours > 0 -> "${hours}時間"
        else -> "${mins}分"
    }
}

internal fun formatYenJa(yen: Int): String = "¥" + NumberFormat.getNumberInstance(Locale.JAPAN).format(yen)

internal fun formatShiftMeta(entry: CalendarEntry): String? {
    if (!entry.isShift) return null
    val parts = mutableListOf<String>()
    entry.effectivePaidMinutes?.let { parts.add("実働 ${formatDurationJa(it)}") }
    if (entry.breakMinutes > 0) parts.add("休憩 ${entry.breakMinutes}分")
    entry.hourlyYen?.let { parts.add("時給 ${formatYenJa(it)}") }
    entry.effectiveEstimatedYen?.let { parts.add("概算 ${formatYenJa(it)}") }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

internal sealed interface EntryValidation {
    data class Valid(
        val request: CalendarEntryRequest,
        val paidMinutes: Int?,
        val estimatedYen: Int?,
    ) : EntryValidation

    data class Invalid(
        val message: String,
    ) : EntryValidation
}

internal fun validateCalendarInput(
    id: String?,
    kind: String,
    title: String,
    startDate: String,
    startTime: String,
    endDate: String,
    endTime: String,
    breakText: String,
    hourlyYenText: String,
): EntryValidation {
    val cleanTitle = title.trim()
    if (cleanTitle.isEmpty()) return EntryValidation.Invalid("件名を入力してください")
    if (cleanTitle.length > 200) return EntryValidation.Invalid("件名は200文字以内で入力してください")
    val startIso = "${startDate.trim()}T${startTime.trim()}"
    val endIso = "${endDate.trim()}T${endTime.trim()}"
    val startDt = parseCalendarTimestamp(startIso)
        ?: return EntryValidation.Invalid("開始日時は YYYY-MM-DD と HH:MM 形式で入力してください")
    val endDt = parseCalendarTimestamp(endIso)
        ?: return EntryValidation.Invalid("終了日時は YYYY-MM-DD と HH:MM 形式で入力してください")
    val totalMinutes = Duration.between(startDt, endDt).toMinutes().toInt()
    if (totalMinutes <= 0) return EntryValidation.Invalid("終了日時は開始日時より後を指定してください")

    val isShift = kind == "shift"
    val breakMinutes =
        if (!isShift) {
            0
        } else if (breakText.isBlank()) {
            0
        } else {
            breakText.trim().toIntOrNull()
                ?: return EntryValidation.Invalid("休憩時間は整数（分）で入力してください")
        }
    if (breakMinutes < 0 || breakMinutes > totalMinutes) {
        return EntryValidation.Invalid("休憩時間は0〜${totalMinutes}分の範囲で入力してください")
    }

    val hourlyYen =
        if (!isShift || hourlyYenText.isBlank()) {
            null
        } else {
            hourlyYenText.trim().toIntOrNull()
                ?: return EntryValidation.Invalid("時給は整数（円）で入力してください")
        }
    if (hourlyYen != null && hourlyYen < 0) {
        return EntryValidation.Invalid("時給は0円以上で入力してください")
    }

    val paidMinutes = if (isShift) totalMinutes - breakMinutes else null
    val estimatedYen = if (isShift && hourlyYen != null && paidMinutes != null) paidMinutes * hourlyYen / 60 else null
    return EntryValidation.Valid(
        request =
            CalendarEntryRequest(
                id = id,
                kind = if (isShift) "shift" else "event",
                title = cleanTitle,
                start = startDt.format(TIMESTAMP_FORMATTER),
                end = endDt.format(TIMESTAMP_FORMATTER),
                breakMinutes = breakMinutes,
                hourlyYen = hourlyYen,
            ),
        paidMinutes = paidMinutes,
        estimatedYen = estimatedYen,
    )
}
