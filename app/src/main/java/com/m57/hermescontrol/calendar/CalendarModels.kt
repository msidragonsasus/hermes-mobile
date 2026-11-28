package com.m57.hermescontrol.calendar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.text.NumberFormat
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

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
    @SerialName("workplace_id") val workplaceId: String? = null,
    @SerialName("workplace_name") val workplaceName: String? = null,
    @SerialName("transport_yen") val transportYen: Int? = null,
    @SerialName("night_multiplier") val nightMultiplier: Double? = null,
    @SerialName("overtime_multiplier") val overtimeMultiplier: Double? = null,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int? = null,
    @SerialName("night_minutes") val nightMinutes: Int = 0,
    @SerialName("overtime_minutes") val overtimeMinutes: Int = 0,
    @SerialName("wage_only_yen") val wageOnlyYen: Int? = null,
    @SerialName("night_bonus_yen") val nightBonusYen: Int = 0,
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int = 0,
    @SerialName("weekend_bonus_total_yen") val weekendBonusTotalYen: Int = 0,
    @SerialName("effective_transport_yen") val effectiveTransportYen: Int = 0,
    val source: String = "hermes",
    @SerialName("source_ref") val sourceRef: String? = null,
    val url: String? = null,
    val note: String? = null,
    val completed: Boolean = false,
    @SerialName("google_calendar_id") val googleCalendarId: String? = null,
    @SerialName("google_event_id") val googleEventId: String? = null,
    @SerialName("all_day") val allDay: Boolean = false,
    val readonly: Boolean = false,
    @SerialName("hourly_yen_is_override") val hourlyYenIsOverride: Boolean = false,
) {
    val isShift: Boolean get() = kind == "shift"
    val isDeadline: Boolean get() = kind == "deadline"
    val isExternal: Boolean get() = readonly || source in setOf("google", "device")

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
    @SerialName("night_minutes") val nightMinutes: Int = 0,
    @SerialName("overtime_minutes") val overtimeMinutes: Int = 0,
    @SerialName("estimated_yen") val estimatedYen: Int = 0,
    @SerialName("wage_only_yen") val wageOnlyYen: Int = 0,
    @SerialName("transport_yen") val transportYen: Int = 0,
    @SerialName("unpriced_shift_count") val unpricedShiftCount: Int = 0,
    @SerialName("carry_in_shift_count") val carryInShiftCount: Int = 0,
    @SerialName("event_count") val eventCount: Int = 0,
    @SerialName("deadline_count") val deadlineCount: Int = 0,
)

@Serializable
data class GoogleCalendarStatus(
    val connected: Boolean = false,
    val account: String? = null,
    @SerialName("source_kind") val sourceKind: String? = null,
    val error: String? = null,
    @SerialName("calendars_count") val calendarsCount: Int = 0,
)

@Serializable
data class GoogleCalendarInfo(
    val id: String,
    val summary: String,
    val primary: Boolean = false,
    @SerialName("access_role") val accessRole: String = "reader",
    val writable: Boolean = false,
    val selected: Boolean = false,
)

@Serializable
data class CalendarSettings(
    @SerialName("google_sync_enabled") val googleSyncEnabled: Boolean = true,
    @SerialName("google_selected_calendars") val googleSelectedCalendars: List<String> = emptyList(),
    @SerialName("google_write_calendar_id") val googleWriteCalendarId: String = "primary",
    @SerialName("google_auto_push_shifts") val googleAutoPushShifts: Boolean = false,
    @SerialName("google_auto_push_deadlines") val googleAutoPushDeadlines: Boolean = false,
    @SerialName("deadline_sync_career") val deadlineSyncCareer: Boolean = true,
    @SerialName("deadline_sync_today") val deadlineSyncToday: Boolean = true,
    @SerialName("annual_income_cap_yen") val annualIncomeCapYen: Int = 1030000,
)

@Serializable
data class CalendarSettingsPatch(
    @SerialName("google_sync_enabled") val googleSyncEnabled: Boolean? = null,
    @SerialName("google_selected_calendars") val googleSelectedCalendars: List<String>? = null,
    @SerialName("google_write_calendar_id") val googleWriteCalendarId: String? = null,
    @SerialName("google_auto_push_shifts") val googleAutoPushShifts: Boolean? = null,
    @SerialName("google_auto_push_deadlines") val googleAutoPushDeadlines: Boolean? = null,
    @SerialName("deadline_sync_career") val deadlineSyncCareer: Boolean? = null,
    @SerialName("deadline_sync_today") val deadlineSyncToday: Boolean? = null,
    @SerialName("annual_income_cap_yen") val annualIncomeCapYen: Int? = null,
)

@Serializable
data class CalendarSettingsResponse(
    val settings: CalendarSettings,
)

@Serializable
data class GoogleCalendarsResponse(
    val calendars: List<GoogleCalendarInfo> = emptyList(),
    val status: GoogleCalendarStatus = GoogleCalendarStatus(),
    val settings: CalendarSettings = CalendarSettings(),
)

@Serializable
data class CalendarSyncResponse(
    @SerialName("pushed_to_google") val pushedToGoogle: Int = 0,
    @SerialName("push_errors") val pushErrors: List<String> = emptyList(),
)

@Serializable
data class CalendarPushGoogleRequest(
    @SerialName("calendar_id") val calendarId: String? = null,
)

@Serializable
data class CalendarPushGoogleResponse(
    val entry: CalendarEntry,
)

@Serializable
data class CalendarMonthResponse(
    val month: String,
    val entries: List<CalendarEntry> = emptyList(),
    val summary: CalendarSummary = CalendarSummary(),
    @SerialName("google_status") val googleStatus: GoogleCalendarStatus = GoogleCalendarStatus(),
    @SerialName("synced_deadlines") val syncedDeadlines: Int = 0,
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
    @SerialName("workplace_id") val workplaceId: String? = null,
    @SerialName("transport_yen") val transportYen: Int? = null,
    @SerialName("night_multiplier") val nightMultiplier: Double? = null,
    @SerialName("overtime_multiplier") val overtimeMultiplier: Double? = null,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int? = null,
    val url: String? = null,
    val note: String? = null,
    val completed: Boolean = false,
    @SerialName("push_to_google") val pushToGoogle: Boolean? = null,
)

@Serializable
data class CalendarEntryResponse(
    val entry: CalendarEntry,
    @SerialName("google_push_error") val googlePushError: String? = null,
)

@Serializable
data class CalendarDeleteResponse(
    val id: String,
    val deleted: Boolean,
)

// --- Workplaces & Payroll ---

@Serializable
data class WageRateEntry(
    @SerialName("effective_from") val effectiveFrom: String,
    @SerialName("hourly_yen") val hourlyYen: Int,
    @SerialName("night_multiplier") val nightMultiplier: Double? = null,
    @SerialName("overtime_multiplier") val overtimeMultiplier: Double? = null,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int? = null,
    @SerialName("transport_yen") val transportYen: Int? = null,
    val note: String = "",
)

@Serializable
data class BreakRule(
    @SerialName("min_shift_minutes") val minShiftMinutes: Int,
    @SerialName("break_minutes") val breakMinutes: Int,
)

data class ResolvedWorkplaceRate(
    val hourlyYen: Int,
    val nightMultiplier: Double,
    val overtimeMultiplier: Double,
    val weekendBonusYen: Int,
    val transportYen: Int,
    val effectiveFrom: String?,
)

fun Workplace.effectiveRateForDate(dateIso: String): ResolvedWorkplaceRate {
    val day = dateIso.take(10)
    val match = wageRates.map { rate ->
        val start = if (rate.effectiveFrom.length == 7) rate.effectiveFrom + "-01" else rate.effectiveFrom
        start to rate
    }.filter { it.first <= day }.maxByOrNull { it.first }
    val tier = match?.second
    return ResolvedWorkplaceRate(
        tier?.hourlyYen ?: hourlyYen,
        tier?.nightMultiplier ?: nightMultiplier,
        tier?.overtimeMultiplier ?: overtimeMultiplier,
        tier?.weekendBonusYen ?: weekendBonusYen,
        tier?.transportYen ?: transportYen,
        match?.first,
    )
}

fun Workplace.currentEffectiveHourlyYen(today: LocalDate = currentJstDate()): Int =
    effectiveRateForDate(today.toString()).hourlyYen

fun Workplace.defaultBreakMinutesForShift(shiftMinutes: Int): Int {
    if (breakRules.isEmpty()) return defaultBreakMinutes
    return breakRules.filter { it.minShiftMinutes <= shiftMinutes }.maxByOrNull { it.minShiftMinutes }?.breakMinutes ?: 0
}

fun formatOvertimeThresholdJa(minutes: Int): String = "${formatDurationJa(minutes)}（${minutes}分）"

@Serializable
data class Workplace(
    val id: String,
    val name: String,
    @SerialName("hourly_yen") val hourlyYen: Int,
    @SerialName("night_multiplier") val nightMultiplier: Double = 1.25,
    @SerialName("overtime_multiplier") val overtimeMultiplier: Double = 1.25,
    @SerialName("overtime_threshold_minutes") val overtimeThresholdMinutes: Int = 480,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int = 0,
    @SerialName("transport_yen") val transportYen: Int = 0,
    @SerialName("default_break_minutes") val defaultBreakMinutes: Int = 0,
    @SerialName("cutoff_day") val cutoffDay: Int = 0,
    @SerialName("color_key") val colorKey: String = "primary",
    val archived: Boolean = false,
    @SerialName("wage_rates") val wageRates: List<WageRateEntry> = emptyList(),
    @SerialName("break_rules") val breakRules: List<BreakRule> = emptyList(),
    @SerialName("current_hourly_yen") val currentHourlyYen: Int? = null,
)

// Distinguishes older callers omitting rules from an editor intentionally clearing a list.
private val omittedWorkplaceRules: List<Nothing> = java.util.Collections.unmodifiableList(ArrayList())

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class WorkplaceRequest(
    val id: String? = null,
    val name: String,
    @SerialName("hourly_yen") val hourlyYen: Int,
    @SerialName("night_multiplier") val nightMultiplier: Double = 1.25,
    @SerialName("overtime_multiplier") val overtimeMultiplier: Double = 1.25,
    @SerialName("overtime_threshold_minutes") val overtimeThresholdMinutes: Int = 480,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int = 0,
    @SerialName("transport_yen") val transportYen: Int = 0,
    @SerialName("default_break_minutes") val defaultBreakMinutes: Int = 0,
    @SerialName("cutoff_day") val cutoffDay: Int = 0,
    @SerialName("color_key") val colorKey: String = "primary",
    val archived: Boolean = false,
    @kotlinx.serialization.EncodeDefault @SerialName("wage_rates") val wageRates: List<WageRateEntry> = omittedWorkplaceRules,
    @kotlinx.serialization.EncodeDefault @SerialName("break_rules") val breakRules: List<BreakRule> = omittedWorkplaceRules,
) {
    internal fun wirePayload(json: Json): JsonObject {
        val fields = json.encodeToJsonElement(this).jsonObject.toMutableMap()
        if (wageRates === omittedWorkplaceRules) fields.remove("wage_rates")
        if (breakRules === omittedWorkplaceRules) fields.remove("break_rules")
        return JsonObject(fields)
    }
}

@Serializable
data class WorkplacesResponse(
    val workplaces: List<Workplace> = emptyList(),
)

@Serializable
data class WorkplaceResponse(
    val workplace: Workplace,
)

@Serializable
data class WorkplaceDeleteResponse(
    val id: String,
    val deleted: Boolean = false,
    val archived: Boolean = false,
)

@Serializable
data class PayrollTotals(
    @SerialName("shift_count") val shiftCount: Int = 0,
    @SerialName("paid_minutes") val paidMinutes: Int = 0,
    @SerialName("night_minutes") val nightMinutes: Int = 0,
    @SerialName("overtime_minutes") val overtimeMinutes: Int = 0,
    @SerialName("wage_yen") val wageYen: Int = 0,
    @SerialName("transport_yen") val transportYen: Int = 0,
    @SerialName("total_yen") val totalYen: Int = 0,
)

@Serializable
data class WorkplacePayrollBreakdown(
    @SerialName("workplace_id") val workplaceId: String? = null,
    @SerialName("workplace_name") val workplaceName: String,
    @SerialName("cutoff_day") val cutoffDay: Int = 0,
    @SerialName("period_start") val periodStart: String = "",
    @SerialName("period_end") val periodEnd: String = "",
    @SerialName("shift_count") val shiftCount: Int = 0,
    @SerialName("paid_minutes") val paidMinutes: Int = 0,
    @SerialName("night_minutes") val nightMinutes: Int = 0,
    @SerialName("overtime_minutes") val overtimeMinutes: Int = 0,
    @SerialName("wage_yen") val wageYen: Int = 0,
    @SerialName("night_bonus_yen") val nightBonusYen: Int = 0,
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int = 0,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int = 0,
    @SerialName("transport_yen") val transportYen: Int = 0,
    @SerialName("total_yen") val totalYen: Int = 0,
)

@Serializable
data class MonthlyPayrollPoint(
    val month: String,
    @SerialName("shift_count") val shiftCount: Int = 0,
    @SerialName("paid_minutes") val paidMinutes: Int = 0,
    @SerialName("wage_yen") val wageYen: Int = 0,
    @SerialName("transport_yen") val transportYen: Int = 0,
    @SerialName("total_yen") val totalYen: Int = 0,
)

@Serializable
data class AnnualPayrollSummary(
    val year: Int,
    @SerialName("cap_yen") val capYen: Int = 1030000,
    @SerialName("ytd_wage_yen") val ytdWageYen: Int = 0,
    @SerialName("ytd_total_yen") val ytdTotalYen: Int = 0,
    @SerialName("planned_wage_yen") val plannedWageYen: Int = 0,
    @SerialName("planned_total_yen") val plannedTotalYen: Int = 0,
    @SerialName("remaining_ytd_yen") val remainingYtdYen: Int = 1030000,
    @SerialName("remaining_planned_yen") val remainingPlannedYen: Int = 1030000,
    val months: List<MonthlyPayrollPoint> = emptyList(),
)

@Serializable
data class PayrollResponse(
    val month: String,
    val year: Int,
    val mode: String = "calendar",
    @SerialName("accounting_rule") val accountingRule: String = "start_date",
    @SerialName("month_totals") val monthTotals: PayrollTotals = PayrollTotals(),
    @SerialName("workplace_breakdown") val workplaceBreakdown: List<WorkplacePayrollBreakdown> = emptyList(),
    val workplaces: List<Workplace> = emptyList(),
    val annual: AnnualPayrollSummary = AnnualPayrollSummary(year = currentJstDate().year),
)

// --- Today Hub & Manual Todos ---

@Serializable
data class ManualTodo(
    val id: String,
    val title: String,
    @SerialName("due_date") val dueDate: String? = null,
    val priority: Int = 2,
    val note: String = "",
    @SerialName("add_to_calendar") val addToCalendar: Boolean = false,
    val done: Boolean = false,
)

@Serializable
data class TodoCreateRequest(
    val id: String? = null,
    val title: String,
    @SerialName("due_date") val dueDate: String? = null,
    val priority: Int = 2,
    val note: String = "",
    @SerialName("add_to_calendar") val addToCalendar: Boolean = false,
)

@Serializable
data class TodoPatchRequest(
    val done: Boolean? = null,
    val title: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    val priority: Int? = null,
    val note: String? = null,
    @SerialName("add_to_calendar") val addToCalendar: Boolean? = null,
)

@Serializable
data class TodoResponse(
    val todo: ManualTodo,
)

@Serializable
data class TodayHubTask(
    val id: String,
    @SerialName("raw_id") val rawId: String = "",
    val title: String,
    val source: String = "manual",
    @SerialName("source_label") val sourceLabel: String = "",
    val deadline: String? = null,
    val priority: Int = 2,
    val done: Boolean = false,
    val overdue: Boolean = false,
    @SerialName("in_calendar") val inCalendar: Boolean = false,
    @SerialName("calendar_entry_id") val calendarEntryId: String? = null,
    val url: String? = null,
    val note: String? = null,
    @SerialName("company_name") val companyName: String? = null,
    @SerialName("can_toggle_done") val canToggleDone: Boolean = false,
    @SerialName("can_delete") val canDelete: Boolean = false,
)

@Serializable
data class TodayHubPlanMeta(
    val available: Boolean = false,
    val enabled: Boolean = false,
    @SerialName("plan_day") val planDay: String = "",
    @SerialName("checked_at") val checkedAt: String = "",
    val state: String = "idle",
    val fresh: Boolean = false,
)

@Serializable
data class TodayHubResponse(
    val today: String = "",
    val schedule: List<CalendarEntry> = emptyList(),
    val tasks: List<TodayHubTask> = emptyList(),
    val overdue: List<TodayHubTask> = emptyList(),
    val done: List<TodayHubTask> = emptyList(),
    @SerialName("review_count") val reviewCount: Int = 0,
    @SerialName("today_plan_meta") val todayPlanMeta: TodayHubPlanMeta = TodayHubPlanMeta(),
    @SerialName("google_status") val googleStatus: GoogleCalendarStatus = GoogleCalendarStatus(),
)

// --- Helpers & Formatters ---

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

internal fun countNightMinutes(
    startDt: LocalDateTime,
    endDt: LocalDateTime,
): Int {
    if (!endDt.isAfter(startDt)) return 0
    var total = 0L
    var dayCursor = startDt.toLocalDate().minusDays(1)
    val limit = endDt.toLocalDate().plusDays(2)
    while (dayCursor.isBefore(limit)) {
        val windows =
            listOf(
                dayCursor.atTime(0, 0) to dayCursor.atTime(5, 0),
                dayCursor.atTime(22, 0) to dayCursor.plusDays(1).atTime(0, 0),
            )
        for ((wStart, wEnd) in windows) {
            val lo = if (startDt.isAfter(wStart)) startDt else wStart
            val hi = if (endDt.isBefore(wEnd)) endDt else wEnd
            if (hi.isAfter(lo)) {
                total += Duration.between(lo, hi).toMinutes()
            }
        }
        dayCursor = dayCursor.plusDays(1)
    }
    return total.toInt()
}

internal data class ShiftPayPreview(
    val paidMinutes: Int,
    val nightMinutes: Int,
    val overtimeMinutes: Int,
    val baseYen: Int?,
    val nightBonusYen: Int,
    val overtimeBonusYen: Int,
    val weekendBonusYen: Int,
    val transportYen: Int,
    val wageOnlyYen: Int?,
    val totalYen: Int?,
)

internal fun computeShiftPayPreview(
    startDt: LocalDateTime,
    endDt: LocalDateTime,
    breakMinutes: Int,
    hourlyYen: Int?,
    workplace: Workplace? = null,
    transportOverride: Int? = null,
): ShiftPayPreview {
    val totalMin = Duration.between(startDt, endDt).toMinutes().toInt().coerceAtLeast(0)
    val paid = (totalMin - breakMinutes).coerceAtLeast(0)
    val rawNight = countNightMinutes(startDt, endDt)
    val rawDay = max(0, totalMin - rawNight)
    val remBreak = max(0, breakMinutes - rawDay)
    val paidNight = max(0, rawNight - remBreak)

    val rate = workplace?.effectiveRateForDate(startDt.toLocalDate().toString())
    val effHourly = hourlyYen ?: rate?.hourlyYen
    val hasAdvanced = workplace != null || transportOverride != null
    if (!hasAdvanced) {
        val base = effHourly?.let { paid * it / 60 }
        return ShiftPayPreview(
            paidMinutes = paid,
            nightMinutes = paidNight,
            overtimeMinutes = 0,
            baseYen = base,
            nightBonusYen = 0,
            overtimeBonusYen = 0,
            weekendBonusYen = 0,
            transportYen = 0,
            wageOnlyYen = base,
            totalYen = base,
        )
    }
    val nightMult = rate?.nightMultiplier ?: 1.0
    val otMult = rate?.overtimeMultiplier ?: 1.0
    val otThresh = workplace?.overtimeThresholdMinutes ?: 480
    val wkBonus = rate?.weekendBonusYen ?: 0
    val transport = transportOverride ?: rate?.transportYen ?: 0
    val otMin = if (otMult > 1.0) max(0, paid - otThresh) else 0
    if (effHourly == null) {
        return ShiftPayPreview(
            paidMinutes = paid,
            nightMinutes = paidNight,
            overtimeMinutes = otMin,
            baseYen = null,
            nightBonusYen = 0,
            overtimeBonusYen = 0,
            weekendBonusYen = 0,
            transportYen = transport,
            wageOnlyYen = null,
            totalYen = null,
        )
    }
    val base = paid * effHourly / 60
    val nightBonus = round(paidNight * effHourly * max(0.0, nightMult - 1.0) / 60.0).toInt()
    val otBonus = round(otMin * effHourly * max(0.0, otMult - 1.0) / 60.0).toInt()
    val isWeekend = startDt.dayOfWeek.value >= 6
    val weekendTotal = if (isWeekend && wkBonus > 0) paid * wkBonus / 60 else 0
    val wageOnly = base + nightBonus + otBonus + weekendTotal
    return ShiftPayPreview(
        paidMinutes = paid,
        nightMinutes = paidNight,
        overtimeMinutes = otMin,
        baseYen = base,
        nightBonusYen = nightBonus,
        overtimeBonusYen = otBonus,
        weekendBonusYen = weekendTotal,
        transportYen = transport,
        wageOnlyYen = wageOnly,
        totalYen = wageOnly + transport,
    )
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

/** Merge Android device calendar entries into server entries without duplicating same-title same-time items. */
internal fun mergeDeviceCalendarEntries(
    serverEntries: List<CalendarEntry>,
    deviceEntries: List<CalendarEntry>,
): List<CalendarEntry> {
    if (deviceEntries.isEmpty()) return serverEntries
    val existingKeys =
        serverEntries
            .map { normalizeDedupKey(it.title) to it.start.take(16) }
            .toHashSet()
    val existingHermesIds = serverEntries.map { it.id }.toHashSet()
    val merged = serverEntries.toMutableList()
    for (dev in deviceEntries) {
        val markerId = dev.sourceRef?.takeIf { it.startsWith("hermes:") }?.removePrefix("hermes:")
        if (markerId != null && markerId in existingHermesIds) continue
        val key = normalizeDedupKey(dev.title) to dev.start.take(16)
        if (key in existingKeys) continue
        existingKeys.add(key)
        merged.add(dev)
    }
    return merged.sortedWith(compareBy<CalendarEntry>({ it.start }, { it.id }))
}

private fun normalizeDedupKey(title: String): String =
    title
        .lowercase(Locale.JAPAN)
        .replace(Regex("""^\[(シフト|締切)]\s*"""), "")
        .replace(Regex("""[\s　・\-_/()（）【】\[\]]+"""), "")
        .take(48)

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
    var nightMinutes = 0
    var overtimeMinutes = 0
    var estimatedYen = 0
    var wageOnlyYen = 0
    var transportYen = 0
    var unpricedShiftCount = 0
    var carryInShiftCount = 0
    var eventCount = 0
    var deadlineCount = 0

    for (entry in entries) {
        when {
            entry.isShift -> {
                if (entry.start.take(7) == monthKey) {
                    shiftCount++
                    paidMinutes += entry.effectivePaidMinutes ?: 0
                    nightMinutes += entry.nightMinutes
                    overtimeMinutes += entry.overtimeMinutes
                    val yen = entry.effectiveEstimatedYen
                    if (yen != null) {
                        val wage = entry.wageOnlyYen ?: yen
                        estimatedYen += yen
                        wageOnlyYen += wage
                        transportYen += max(0, yen - wage)
                    } else {
                        unpricedShiftCount++
                    }
                } else {
                    carryInShiftCount++
                }
            }
            entry.isDeadline -> deadlineCount++
            else -> eventCount++
        }
    }
    return CalendarSummary(
        accountingRule = "start_date",
        shiftCount = shiftCount,
        paidMinutes = paidMinutes,
        nightMinutes = nightMinutes,
        overtimeMinutes = overtimeMinutes,
        estimatedYen = estimatedYen,
        wageOnlyYen = wageOnlyYen,
        transportYen = transportYen,
        unpricedShiftCount = unpricedShiftCount,
        carryInShiftCount = carryInShiftCount,
        eventCount = eventCount,
        deadlineCount = deadlineCount,
    )
}

internal fun CalendarEntry.sourceLabelJa(): String =
    when (source) {
        "google" -> "Google"
        "device" -> "端末カレンダー"
        "career" -> if (isDeadline) "就活締切" else "就活予定"
        "today_home" -> "課題・メール締切"
        else ->
            when (kind) {
                "shift" -> workplaceName ?: "シフト"
                "deadline" -> "締切"
                else -> "予定"
            }
    }

internal fun formatTimeRangeForDate(
    entry: CalendarEntry,
    date: LocalDate,
): String {
    if (entry.allDay) return "終日"
    val startDt = parseCalendarTimestamp(entry.start)
    val endDt = parseCalendarTimestamp(entry.end)
    if (startDt == null || endDt == null) return "${entry.start}–${entry.end}"
    val startDate = startDt.toLocalDate()
    val endDate = endDt.toLocalDate()
    val startClock = entry.start.substring(11, 16)
    val endClock = entry.end.substring(11, 16)
    if (entry.isDeadline && startClock == "23:00" && endClock == "23:59") {
        return "締切（終日）"
    }
    return when {
        startDate == date && endDate == date -> if (entry.isDeadline) "締切 $startClock" else "$startClock–$endClock"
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

internal fun formatCutoffDayJa(cutoffDay: Int): String =
    if (cutoffDay <= 0) "末日締め" else "${cutoffDay}日締め"

internal fun formatShiftMeta(entry: CalendarEntry): String? {
    if (!entry.isShift) return null
    val parts = mutableListOf<String>()
    entry.workplaceName?.let { parts.add(it) }
    entry.effectivePaidMinutes?.let { parts.add("実働 ${formatDurationJa(it)}") }
    if (entry.nightMinutes > 0) parts.add("深夜 ${formatDurationJa(entry.nightMinutes)}")
    if (entry.breakMinutes > 0) parts.add("休憩 ${entry.breakMinutes}分")
    entry.hourlyYen?.let { parts.add("時給 ${formatYenJa(it)}") }
    if (entry.effectiveTransportYen > 0) parts.add("交通費 ${formatYenJa(entry.effectiveTransportYen)}")
    entry.effectiveEstimatedYen?.let { parts.add("概算 ${formatYenJa(it)}") }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

internal sealed interface EntryValidation {
    data class Valid(
        val request: CalendarEntryRequest,
        val paidMinutes: Int?,
        val estimatedYen: Int?,
        val payPreview: ShiftPayPreview? = null,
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
    workplace: Workplace? = null,
    transportYenText: String = "",
    noteText: String = "",
    pushToGoogle: Boolean? = null,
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

    val cleanKind = when (kind) {
        "shift" -> "shift"
        "deadline" -> "deadline"
        else -> "event"
    }
    val isShift = cleanKind == "shift"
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

    val transportYen =
        if (!isShift || transportYenText.isBlank()) {
            null
        } else {
            transportYenText.trim().toIntOrNull()
                ?: return EntryValidation.Invalid("交通費は整数（円）で入力してください")
        }
    if (transportYen != null && transportYen < 0) {
        return EntryValidation.Invalid("交通費は0円以上で入力してください")
    }

    val preview =
        if (isShift) {
            computeShiftPayPreview(
                startDt = startDt,
                endDt = endDt,
                breakMinutes = breakMinutes,
                hourlyYen = hourlyYen,
                workplace = workplace,
                transportOverride = transportYen,
            )
        } else {
            null
        }
    return EntryValidation.Valid(
        request =
            CalendarEntryRequest(
                id = id,
                kind = cleanKind,
                title = cleanTitle,
                start = startDt.format(TIMESTAMP_FORMATTER),
                end = endDt.format(TIMESTAMP_FORMATTER),
                breakMinutes = breakMinutes,
                hourlyYen = hourlyYen,
                workplaceId = if (isShift) workplace?.id else null,
                transportYen = transportYen,
                note = noteText.trim().takeIf { it.isNotEmpty() },
                pushToGoogle = pushToGoogle,
            ),
        paidMinutes = preview?.paidMinutes,
        estimatedYen = preview?.totalYen,
        payPreview = preview,
    )
}
