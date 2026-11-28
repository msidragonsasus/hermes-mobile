package com.m57.hermescontrol.calendar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

internal val CALENDAR_ZONE: ZoneId = ZoneId.of("Asia/Tokyo")
private val TIMESTAMP_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
private val MONTH_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM")

@Serializable
data class ShiftAdjustment(
    val label: String,
    @SerialName("amount_yen") val amountYen: Int,
)

data class WorkplaceColorOption(
    val key: String,
    val label: String,
)

internal val WORKPLACE_COLOR_OPTIONS: List<WorkplaceColorOption> =
    listOf(
        WorkplaceColorOption("primary", "標準"),
        WorkplaceColorOption("info", "ブルー"),
        WorkplaceColorOption("success", "グリーン"),
        WorkplaceColorOption("warning", "アンバー"),
        WorkplaceColorOption("error", "コーラル"),
        WorkplaceColorOption("tertiary", "パープル"),
        WorkplaceColorOption("secondary", "スレート"),
        WorkplaceColorOption("neutral", "グレー"),
    )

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
    @SerialName("is_one_off") val isOneOff: Boolean = false,
    @SerialName("pay_type") val payType: String = "hourly",
    @SerialName("daily_yen") val dailyYen: Int? = null,
    @SerialName("daily_yen_is_override") val dailyYenIsOverride: Boolean = false,
    @SerialName("payday_date") val paydayDate: String? = null,
    @SerialName("color_key") val colorKey: String? = null,
    @SerialName("night_bonus_mode") val nightBonusMode: String? = null,
    @SerialName("night_bonus_yen_rate") val nightBonusYenRate: Int? = null,
    @SerialName("night_start_minute") val nightStartMinute: Int? = null,
    @SerialName("night_end_minute") val nightEndMinute: Int? = null,
    @SerialName("overtime_bonus_mode") val overtimeBonusMode: String? = null,
    @SerialName("overtime_bonus_yen_rate") val overtimeBonusYenRate: Int? = null,
    @SerialName("overtime_threshold_minutes") val overtimeThresholdMinutes: Int? = null,
    val adjustments: List<ShiftAdjustment> = emptyList(),
    @SerialName("adjustments_yen") val adjustmentsYen: Int = 0,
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
    @SerialName("is_one_off") val isOneOff: Boolean = false,
    @SerialName("pay_type") val payType: String? = null,
    @SerialName("daily_yen") val dailyYen: Int? = null,
    @SerialName("payday_date") val paydayDate: String? = null,
    @SerialName("color_key") val colorKey: String? = null,
    @SerialName("night_bonus_mode") val nightBonusMode: String? = null,
    @SerialName("night_bonus_yen") val nightBonusYen: Int? = null,
    @SerialName("night_start_minute") val nightStartMinute: Int? = null,
    @SerialName("night_end_minute") val nightEndMinute: Int? = null,
    @SerialName("overtime_bonus_mode") val overtimeBonusMode: String? = null,
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int? = null,
    @SerialName("overtime_threshold_minutes") val overtimeThresholdMinutes: Int? = null,
    val adjustments: List<ShiftAdjustment>? = null,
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
    @SerialName("hourly_yen") val hourlyYen: Int = 0,
    @SerialName("night_multiplier") val nightMultiplier: Double? = null,
    @SerialName("overtime_multiplier") val overtimeMultiplier: Double? = null,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int? = null,
    @SerialName("transport_yen") val transportYen: Int? = null,
    val note: String = "",
    @SerialName("pay_type") val payType: String? = null,
    @SerialName("daily_yen") val dailyYen: Int? = null,
    @SerialName("transport_mode") val transportMode: String? = null,
    @SerialName("transport_monthly_cap_yen") val transportMonthlyCapYen: Int? = null,
    @SerialName("overtime_threshold_minutes") val overtimeThresholdMinutes: Int? = null,
    @SerialName("overtime_bonus_mode") val overtimeBonusMode: String? = null,
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int? = null,
    @SerialName("night_start_minute") val nightStartMinute: Int? = null,
    @SerialName("night_end_minute") val nightEndMinute: Int? = null,
    @SerialName("night_bonus_mode") val nightBonusMode: String? = null,
    @SerialName("night_bonus_yen") val nightBonusYen: Int? = null,
    @SerialName("holiday_days") val holidayDays: List<Int>? = null,
    @SerialName("holiday_include_jp_holidays") val holidayIncludeJpHolidays: Boolean? = null,
    @SerialName("holiday_night_enabled") val holidayNightEnabled: Boolean? = null,
    @SerialName("holiday_night_bonus_mode") val holidayNightBonusMode: String? = null,
    @SerialName("holiday_night_multiplier") val holidayNightMultiplier: Double? = null,
    @SerialName("holiday_night_bonus_yen") val holidayNightBonusYen: Int? = null,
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
    val payType: String = "hourly",
    val dailyYen: Int? = null,
    val transportMode: String = "daily",
    val transportMonthlyCapYen: Int? = null,
    val overtimeThresholdMinutes: Int = 480,
    val overtimeBonusMode: String = "percent",
    val overtimeBonusYen: Int = 0,
    val nightStartMinute: Int = 1320,
    val nightEndMinute: Int = 300,
    val nightBonusMode: String = "percent",
    val nightBonusYen: Int = 0,
    val holidayDays: List<Int> = listOf(5, 6),
    val holidayIncludeJpHolidays: Boolean = false,
    val holidayNightEnabled: Boolean = false,
    val holidayNightBonusMode: String = "percent",
    val holidayNightMultiplier: Double? = null,
    val holidayNightBonusYen: Int? = null,
)

fun Workplace.effectiveRateForDate(dateIso: String): ResolvedWorkplaceRate {
    val day = dateIso.take(10)
    val match =
        wageRates
            .map { rate ->
                val start = if (rate.effectiveFrom.length == 7) rate.effectiveFrom + "-01" else rate.effectiveFrom
                start to rate
            }.filter { it.first <= day }
            .maxByOrNull { it.first }
    val tier = match?.second
    return ResolvedWorkplaceRate(
        hourlyYen = tier?.hourlyYen ?: hourlyYen,
        nightMultiplier = tier?.nightMultiplier ?: nightMultiplier,
        overtimeMultiplier = tier?.overtimeMultiplier ?: overtimeMultiplier,
        weekendBonusYen = tier?.weekendBonusYen ?: weekendBonusYen,
        transportYen = tier?.transportYen ?: transportYen,
        effectiveFrom = match?.first,
        payType = tier?.payType ?: payType,
        dailyYen = tier?.dailyYen ?: dailyYen,
        transportMode = tier?.transportMode ?: transportMode,
        transportMonthlyCapYen = tier?.transportMonthlyCapYen ?: transportMonthlyCapYen,
        overtimeThresholdMinutes = tier?.overtimeThresholdMinutes ?: overtimeThresholdMinutes,
        overtimeBonusMode = tier?.overtimeBonusMode ?: overtimeBonusMode,
        overtimeBonusYen = tier?.overtimeBonusYen ?: overtimeBonusYen,
        nightStartMinute = tier?.nightStartMinute ?: nightStartMinute,
        nightEndMinute = tier?.nightEndMinute ?: nightEndMinute,
        nightBonusMode = tier?.nightBonusMode ?: nightBonusMode,
        nightBonusYen = tier?.nightBonusYen ?: nightBonusYen,
        holidayDays = tier?.holidayDays ?: holidayDays,
        holidayIncludeJpHolidays = tier?.holidayIncludeJpHolidays ?: holidayIncludeJpHolidays,
        holidayNightEnabled = tier?.holidayNightEnabled ?: holidayNightEnabled,
        holidayNightBonusMode = tier?.holidayNightBonusMode ?: holidayNightBonusMode,
        holidayNightMultiplier = tier?.holidayNightMultiplier ?: holidayNightMultiplier,
        holidayNightBonusYen = tier?.holidayNightBonusYen ?: holidayNightBonusYen,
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
    @SerialName("hourly_yen") val hourlyYen: Int = 0,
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
    @SerialName("pay_type") val payType: String = "hourly",
    @SerialName("daily_yen") val dailyYen: Int? = null,
    @SerialName("transport_mode") val transportMode: String = "daily",
    @SerialName("transport_monthly_cap_yen") val transportMonthlyCapYen: Int? = null,
    @SerialName("payday_month_offset") val paydayMonthOffset: Int = 1,
    @SerialName("payday_day") val paydayDay: Int = 0,
    @SerialName("payday_holiday_shift") val paydayHolidayShift: String = "none",
    @SerialName("holiday_days") val holidayDays: List<Int> = listOf(5, 6),
    @SerialName("holiday_include_jp_holidays") val holidayIncludeJpHolidays: Boolean = false,
    @SerialName("night_start_minute") val nightStartMinute: Int = 1320,
    @SerialName("night_end_minute") val nightEndMinute: Int = 300,
    @SerialName("night_bonus_mode") val nightBonusMode: String = "percent",
    @SerialName("night_bonus_yen") val nightBonusYen: Int = 0,
    @SerialName("holiday_night_enabled") val holidayNightEnabled: Boolean = false,
    @SerialName("holiday_night_bonus_mode") val holidayNightBonusMode: String = "percent",
    @SerialName("holiday_night_multiplier") val holidayNightMultiplier: Double? = null,
    @SerialName("holiday_night_bonus_yen") val holidayNightBonusYen: Int? = null,
    @SerialName("overtime_bonus_mode") val overtimeBonusMode: String = "percent",
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int = 0,
    @SerialName("current_pay_type") val currentPayType: String = "hourly",
    @SerialName("current_daily_yen") val currentDailyYen: Int? = null,
)

// Distinguishes older callers omitting rules from an editor intentionally clearing a list.
private val omittedWorkplaceRules: List<Nothing> = java.util.Collections.unmodifiableList(ArrayList())

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class WorkplaceRequest(
    val id: String? = null,
    val name: String,
    @SerialName("hourly_yen") val hourlyYen: Int = 0,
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
    @SerialName("pay_type") val payType: String = "hourly",
    @SerialName("daily_yen") val dailyYen: Int? = null,
    @SerialName("transport_mode") val transportMode: String = "daily",
    @SerialName("transport_monthly_cap_yen") val transportMonthlyCapYen: Int? = null,
    @SerialName("payday_month_offset") val paydayMonthOffset: Int = 1,
    @SerialName("payday_day") val paydayDay: Int = 0,
    @SerialName("payday_holiday_shift") val paydayHolidayShift: String = "none",
    @SerialName("holiday_days") val holidayDays: List<Int> = listOf(5, 6),
    @SerialName("holiday_include_jp_holidays") val holidayIncludeJpHolidays: Boolean = false,
    @SerialName("night_start_minute") val nightStartMinute: Int = 1320,
    @SerialName("night_end_minute") val nightEndMinute: Int = 300,
    @SerialName("night_bonus_mode") val nightBonusMode: String = "percent",
    @SerialName("night_bonus_yen") val nightBonusYen: Int = 0,
    @SerialName("holiday_night_enabled") val holidayNightEnabled: Boolean = false,
    @SerialName("holiday_night_bonus_mode") val holidayNightBonusMode: String = "percent",
    @SerialName("holiday_night_multiplier") val holidayNightMultiplier: Double? = null,
    @SerialName("holiday_night_bonus_yen") val holidayNightBonusYen: Int? = null,
    @SerialName("overtime_bonus_mode") val overtimeBonusMode: String = "percent",
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int = 0,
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
    @SerialName("adjustments_yen") val adjustmentsYen: Int = 0,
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
    @SerialName("payday_date") val paydayDate: String? = null,
    @SerialName("color_key") val colorKey: String? = null,
    @SerialName("is_one_off") val isOneOff: Boolean = false,
    @SerialName("transport_mode") val transportMode: String = "daily",
    @SerialName("transport_capped") val transportCapped: Boolean = false,
    @SerialName("shift_count") val shiftCount: Int = 0,
    @SerialName("paid_minutes") val paidMinutes: Int = 0,
    @SerialName("night_minutes") val nightMinutes: Int = 0,
    @SerialName("overtime_minutes") val overtimeMinutes: Int = 0,
    @SerialName("wage_yen") val wageYen: Int = 0,
    @SerialName("night_bonus_yen") val nightBonusYen: Int = 0,
    @SerialName("overtime_bonus_yen") val overtimeBonusYen: Int = 0,
    @SerialName("weekend_bonus_yen") val weekendBonusYen: Int = 0,
    @SerialName("adjustments_yen") val adjustmentsYen: Int = 0,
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
    @SerialName("calendar_shifts") val calendarShifts: List<CalendarEntry> = emptyList(),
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

private val jpHolidaysCache = java.util.concurrent.ConcurrentHashMap<Int, Set<LocalDate>>()

internal fun jpHolidaysForYear(year: Int): Set<LocalDate> =
    jpHolidaysCache.getOrPut(year) {
        fun nthWeekday(m: Int, dow: DayOfWeek, nth: Int): LocalDate =
            LocalDate.of(year, m, 1).with(TemporalAdjusters.dayOfWeekInMonth(nth, dow))

        val base = linkedSetOf(
            LocalDate.of(year, 1, 1),
            LocalDate.of(year, 2, 11),
            LocalDate.of(year, 4, 29),
            LocalDate.of(year, 5, 3),
            LocalDate.of(year, 5, 4),
            LocalDate.of(year, 5, 5),
            LocalDate.of(year, 11, 3),
            LocalDate.of(year, 11, 23),
        )
        if (year >= 2020) base.add(LocalDate.of(year, 2, 23))
        base.add(if (year >= 2000) nthWeekday(1, DayOfWeek.MONDAY, 2) else LocalDate.of(year, 1, 15))
        when (year) {
            2020 -> base.addAll(listOf(LocalDate.of(2020, 7, 23), LocalDate.of(2020, 7, 24), LocalDate.of(2020, 8, 10)))
            2021 -> base.addAll(listOf(LocalDate.of(2021, 7, 22), LocalDate.of(2021, 7, 23), LocalDate.of(2021, 8, 8)))
            else -> {
                if (year >= 2003) base.add(nthWeekday(7, DayOfWeek.MONDAY, 3))
                else if (year >= 1996) base.add(LocalDate.of(year, 7, 20))
                if (year >= 2016) base.add(LocalDate.of(year, 8, 11))
                if (year >= 2000) base.add(nthWeekday(10, DayOfWeek.MONDAY, 2))
            }
        }
        if (year >= 2003) base.add(nthWeekday(9, DayOfWeek.MONDAY, 3))
        else if (year >= 1966) base.add(LocalDate.of(year, 9, 15))
        if (year in 1980..2099) {
            val delta = year - 1980
            val leap = delta / 4
            val vernal = (20.8431 + 0.242194 * delta - leap).toInt()
            val autumn = (23.2488 + 0.242194 * delta - leap).toInt()
            base.add(LocalDate.of(year, 3, vernal))
            base.add(LocalDate.of(year, 9, autumn))
        }
        val citizens =
            base
                .map { it.plusDays(1) }
                .filter { it !in base && it.plusDays(1) in base }
                .toSet()
        val substitute = linkedSetOf<LocalDate>()
        base.sorted().forEach { ref ->
            if (ref.dayOfWeek == DayOfWeek.SUNDAY) {
                var cand = ref.plusDays(1)
                while (cand in base || cand in citizens || cand in substitute) {
                    cand = cand.plusDays(1)
                }
                substitute.add(cand)
            }
        }
        base + citizens + substitute
    }

internal fun isJpHoliday(date: LocalDate): Boolean = date in jpHolidaysForYear(date.year)

internal fun computePaydayDate(
    month: YearMonth,
    monthOffset: Int = 1,
    paydayDay: Int = 0,
    holidayShift: String = "none",
): LocalDate {
    val targetYm = month.plusMonths(monthOffset.toLong())
    val actualDay = if (paydayDay <= 0) targetYm.lengthOfMonth() else paydayDay.coerceAtMost(targetYm.lengthOfMonth())
    var d = targetYm.atDay(actualDay)
    when (holidayShift) {
        "before" -> while (d.dayOfWeek.value >= 6 || isJpHoliday(d)) d = d.minusDays(1)
        "after" -> while (d.dayOfWeek.value >= 6 || isJpHoliday(d)) d = d.plusDays(1)
    }
    return d
}

internal fun formatPaydayRuleJa(
    monthOffset: Int,
    paydayDay: Int,
    holidayShift: String,
): String {
    val monthWord = when (monthOffset) {
        0 -> "当月"
        2 -> "翌々月"
        else -> "翌月"
    }
    val dayWord = if (paydayDay <= 0) "末日" else "${paydayDay}日"
    val shiftWord = when (holidayShift) {
        "before" -> "（土日祝は前日）"
        "after" -> "（土日祝は翌日）"
        else -> ""
    }
    return "$monthWord$dayWord$shiftWord"
}

internal fun formatMinuteOfDay(minute: Int): String {
    val norm = ((minute % 1440) + 1440) % 1440
    return "%02d:%02d".format(norm / 60, norm % 60)
}

internal fun parseMinuteOfDay(text: String): Int? {
    val parts = text.trim().split(":")
    if (parts.size != 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return h * 60 + m
}

internal fun countNightMinutes(
    startDt: LocalDateTime,
    endDt: LocalDateTime,
    nightStartMinute: Int = 1320,
    nightEndMinute: Int = 300,
): Int {
    if (!endDt.isAfter(startDt) || nightStartMinute == nightEndMinute) return 0
    var total = 0L
    var dayCursor = startDt.toLocalDate().minusDays(1)
    val limit = endDt.toLocalDate().plusDays(1)
    val crossesMidnight = nightStartMinute > nightEndMinute
    while (!dayCursor.isAfter(limit)) {
        val wStart = dayCursor.atStartOfDay().plusMinutes(nightStartMinute.toLong())
        val wEnd =
            if (crossesMidnight) {
                dayCursor.plusDays(1).atStartOfDay().plusMinutes(nightEndMinute.toLong())
            } else {
                dayCursor.atStartOfDay().plusMinutes(nightEndMinute.toLong())
            }
        val lo = if (startDt.isAfter(wStart)) startDt else wStart
        val hi = if (endDt.isBefore(wEnd)) endDt else wEnd
        if (hi.isAfter(lo)) {
            total += Duration.between(lo, hi).toMinutes()
        }
        dayCursor = dayCursor.plusDays(1)
    }
    return total.toInt()
}

internal data class ShiftPayPreview(
    val payType: String = "hourly",
    val paidMinutes: Int,
    val nightMinutes: Int,
    val overtimeMinutes: Int,
    val baseYen: Int?,
    val nightBonusYen: Int,
    val overtimeBonusYen: Int,
    val weekendBonusYen: Int,
    val adjustmentsYen: Int = 0,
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
    isOneOff: Boolean = false,
    payTypeOverride: String? = null,
    dailyYenOverride: Int? = null,
    nightBonusModeOverride: String? = null,
    nightMultiplierOverride: Double? = null,
    nightBonusYenOverride: Int? = null,
    nightStartMinuteOverride: Int? = null,
    nightEndMinuteOverride: Int? = null,
    overtimeBonusModeOverride: String? = null,
    overtimeMultiplierOverride: Double? = null,
    overtimeBonusYenOverride: Int? = null,
    overtimeThresholdMinutesOverride: Int? = null,
    adjustments: List<ShiftAdjustment> = emptyList(),
): ShiftPayPreview {
    val totalMin = Duration.between(startDt, endDt).toMinutes().toInt().coerceAtLeast(0)
    val paid = (totalMin - breakMinutes).coerceAtLeast(0)
    val rate = workplace?.effectiveRateForDate(startDt.toLocalDate().toString())
    val payType = payTypeOverride ?: rate?.payType ?: "hourly"
    val nightStartMin = nightStartMinuteOverride ?: rate?.nightStartMinute ?: 1320
    val nightEndMin = nightEndMinuteOverride ?: rate?.nightEndMinute ?: 300

    val rawNight = countNightMinutes(startDt, endDt, nightStartMin, nightEndMin)
    val rawDay = max(0, totalMin - rawNight)
    val remBreak = max(0, breakMinutes - rawDay)
    val paidNight = max(0, rawNight - remBreak)

    val adjustmentsYen = adjustments.sumOf { it.amountYen }
    val effHourly = hourlyYen ?: rate?.hourlyYen
    val effDaily = dailyYenOverride ?: rate?.dailyYen
    val hasAdvanced =
        workplace != null ||
            isOneOff ||
            payType == "daily" ||
            transportOverride != null ||
            nightMultiplierOverride != null ||
            nightBonusYenOverride != null ||
            overtimeMultiplierOverride != null ||
            overtimeBonusYenOverride != null ||
            adjustments.isNotEmpty()

    if (!hasAdvanced) {
        val base = effHourly?.let { paid * it / 60 }
        return ShiftPayPreview(
            payType = payType,
            paidMinutes = paid,
            nightMinutes = paidNight,
            overtimeMinutes = 0,
            baseYen = base,
            nightBonusYen = 0,
            overtimeBonusYen = 0,
            weekendBonusYen = 0,
            adjustmentsYen = adjustmentsYen,
            transportYen = 0,
            wageOnlyYen = base,
            totalYen = base,
        )
    }

    val transport =
        transportOverride
            ?: if (workplace != null && rate?.transportMode != "monthly") rate?.transportYen ?: 0 else 0

    val holidayDays = rate?.holidayDays ?: listOf(5, 6)
    val includeJp = rate?.holidayIncludeJpHolidays ?: false
    val startDate = startDt.toLocalDate()
    val isHoliday = ((startDate.dayOfWeek.value - 1) in holidayDays) || (includeJp && isJpHoliday(startDate))
    val wkBonus = rate?.weekendBonusYen ?: 0

    if (payType == "daily") {
        if (effDaily == null) {
            return ShiftPayPreview(
                payType = payType,
                paidMinutes = paid,
                nightMinutes = paidNight,
                overtimeMinutes = 0,
                baseYen = null,
                nightBonusYen = 0,
                overtimeBonusYen = 0,
                weekendBonusYen = 0,
                adjustmentsYen = adjustmentsYen,
                transportYen = transport,
                wageOnlyYen = null,
                totalYen = null,
            )
        }
        val weekendTotal = if (isHoliday && wkBonus > 0) wkBonus else 0
        val wageOnly = effDaily + weekendTotal + adjustmentsYen
        return ShiftPayPreview(
            payType = payType,
            paidMinutes = paid,
            nightMinutes = paidNight,
            overtimeMinutes = 0,
            baseYen = effDaily,
            nightBonusYen = 0,
            overtimeBonusYen = 0,
            weekendBonusYen = weekendTotal,
            adjustmentsYen = adjustmentsYen,
            transportYen = transport,
            wageOnlyYen = wageOnly,
            totalYen = wageOnly + transport,
        )
    }

    val nightMode = nightBonusModeOverride ?: rate?.nightBonusMode ?: "percent"
    val nightMult = nightMultiplierOverride ?: rate?.nightMultiplier ?: 1.0
    val nightYenRate = nightBonusYenOverride ?: rate?.nightBonusYen ?: 0

    val otThresh = overtimeThresholdMinutesOverride ?: rate?.overtimeThresholdMinutes ?: 480
    val otMode = overtimeBonusModeOverride ?: rate?.overtimeBonusMode ?: "percent"
    val otMult = overtimeMultiplierOverride ?: rate?.overtimeMultiplier ?: 1.0
    val otYenRate = overtimeBonusYenOverride ?: rate?.overtimeBonusYen ?: 0
    val otActive = if (otMode == "yen") otYenRate > 0 else otMult > 1.0
    val otMin = if (otActive) max(0, paid - otThresh) else 0

    if (effHourly == null) {
        return ShiftPayPreview(
            payType = payType,
            paidMinutes = paid,
            nightMinutes = paidNight,
            overtimeMinutes = otMin,
            baseYen = null,
            nightBonusYen = 0,
            overtimeBonusYen = 0,
            weekendBonusYen = 0,
            adjustmentsYen = adjustmentsYen,
            transportYen = transport,
            wageOnlyYen = null,
            totalYen = null,
        )
    }
    val base = paid * effHourly / 60
    val hasEntryNightOverride =
        nightMultiplierOverride != null || nightBonusModeOverride != null || nightBonusYenOverride != null
    val nightBonus =
        when {
            isHoliday && workplace != null && !isOneOff && !hasEntryNightOverride && rate != null && rate.holidayNightEnabled && paidNight > 0 -> {
                if (rate.holidayNightBonusMode == "yen") {
                    round(paidNight * max(0, rate.holidayNightBonusYen ?: 0) / 60.0).toInt()
                } else {
                    val hnMult = rate.holidayNightMultiplier ?: nightMult
                    round(paidNight * (effHourly + wkBonus) * max(0.0, hnMult - 1.0) / 60.0).toInt()
                }
            }
            nightMode == "yen" -> round(paidNight * max(0, nightYenRate) / 60.0).toInt()
            else -> round(paidNight * effHourly * max(0.0, nightMult - 1.0) / 60.0).toInt()
        }
    val otBonus =
        if (otMode == "yen") {
            round(otMin * max(0, otYenRate) / 60.0).toInt()
        } else {
            round(otMin * effHourly * max(0.0, otMult - 1.0) / 60.0).toInt()
        }
    val weekendTotal = if (isHoliday && wkBonus > 0) paid * wkBonus / 60 else 0
    val wageOnly = base + nightBonus + otBonus + weekendTotal + adjustmentsYen
    return ShiftPayPreview(
        payType = payType,
        paidMinutes = paid,
        nightMinutes = paidNight,
        overtimeMinutes = otMin,
        baseYen = base,
        nightBonusYen = nightBonus,
        overtimeBonusYen = otBonus,
        weekendBonusYen = weekendTotal,
        adjustmentsYen = adjustmentsYen,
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
                "shift" -> if (isOneOff) "単発" else (workplaceName ?: "シフト")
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
    if (entry.isOneOff) {
        parts.add("単発バイト")
        entry.paydayDate?.takeIf { it.length >= 10 }?.let { d ->
            val m = d.substring(5, 7).toIntOrNull()
            val day = d.substring(8, 10).toIntOrNull()
            if (m != null && day != null) parts.add("給料日 $m/$day")
        }
    } else {
        entry.workplaceName?.let { parts.add(it) }
    }
    entry.effectivePaidMinutes?.let { parts.add("実働 ${formatDurationJa(it)}") }
    if (entry.nightMinutes > 0) parts.add("深夜 ${formatDurationJa(entry.nightMinutes)}")
    if (entry.breakMinutes > 0) parts.add("休憩 ${entry.breakMinutes}分")
    if (entry.payType == "daily") {
        entry.dailyYen?.let { parts.add("日給 ${formatYenJa(it)}") }
    } else {
        entry.hourlyYen?.let { parts.add("時給 ${formatYenJa(it)}") }
    }
    if (entry.adjustmentsYen != 0) {
        val sign = if (entry.adjustmentsYen > 0) "+" else "-"
        parts.add("手当/天引 $sign${formatYenJa(kotlin.math.abs(entry.adjustmentsYen))}")
    }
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
    isOneOff: Boolean = false,
    payTypeOverride: String? = null,
    dailyYenText: String = "",
    paydayDateText: String = "",
    colorKey: String? = null,
    nightBonusModeOverride: String? = null,
    nightMultiplierOverride: Double? = null,
    nightBonusYenOverride: Int? = null,
    nightStartMinuteOverride: Int? = null,
    nightEndMinuteOverride: Int? = null,
    overtimeBonusModeOverride: String? = null,
    overtimeMultiplierOverride: Double? = null,
    overtimeBonusYenOverride: Int? = null,
    overtimeThresholdMinutesOverride: Int? = null,
    adjustments: List<ShiftAdjustment> = emptyList(),
): EntryValidation {
    val cleanKind = when (kind) {
        "shift" -> "shift"
        "deadline" -> "deadline"
        else -> "event"
    }
    val isShift = cleanKind == "shift"
    val cleanTitle =
        if (isShift && isOneOff && title.isBlank()) {
            "単発バイト"
        } else {
            title.trim()
        }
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

    val effWorkplace = if (isShift && !isOneOff) workplace else null
    val resolvedPayType =
        if (!isShift) {
            null
        } else {
            payTypeOverride ?: effWorkplace?.effectiveRateForDate(startDt.toLocalDate().toString())?.payType
        }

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
        if (!isShift || hourlyYenText.isBlank() || resolvedPayType == "daily") {
            null
        } else {
            hourlyYenText.trim().toIntOrNull()
                ?: return EntryValidation.Invalid("時給は整数（円）で入力してください")
        }
    if (hourlyYen != null && hourlyYen < 0) {
        return EntryValidation.Invalid("時給は0円以上で入力してください")
    }

    val dailyYen =
        if (!isShift || dailyYenText.isBlank() || resolvedPayType != "daily") {
            null
        } else {
            dailyYenText.trim().toIntOrNull()
                ?: return EntryValidation.Invalid("日給は整数（円）で入力してください")
        }
    if (dailyYen != null && dailyYen < 0) {
        return EntryValidation.Invalid("日給は0円以上で入力してください")
    }
    if (isShift && isOneOff) {
        if (resolvedPayType == "daily" && dailyYen == null) {
            return EntryValidation.Invalid("単発バイトの日給を入力してください")
        }
        if (resolvedPayType != "daily" && hourlyYen == null) {
            return EntryValidation.Invalid("単発バイトの時給を入力してください")
        }
    }

    val cleanPaydayDate =
        if (!isShift || !isOneOff || paydayDateText.isBlank()) {
            null
        } else {
            val trimmedPayday = paydayDateText.trim()
            runCatching { LocalDate.parse(trimmedPayday).toString() }.getOrNull()
                ?: return EntryValidation.Invalid("給料日は YYYY-MM-DD 形式で入力してください")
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
                workplace = effWorkplace,
                transportOverride = transportYen,
                isOneOff = isOneOff,
                payTypeOverride = resolvedPayType,
                dailyYenOverride = dailyYen,
                nightBonusModeOverride = nightBonusModeOverride,
                nightMultiplierOverride = nightMultiplierOverride,
                nightBonusYenOverride = nightBonusYenOverride,
                nightStartMinuteOverride = nightStartMinuteOverride,
                nightEndMinuteOverride = nightEndMinuteOverride,
                overtimeBonusModeOverride = overtimeBonusModeOverride,
                overtimeMultiplierOverride = overtimeMultiplierOverride,
                overtimeBonusYenOverride = overtimeBonusYenOverride,
                overtimeThresholdMinutesOverride = overtimeThresholdMinutesOverride,
                adjustments = adjustments,
            )
        } else {
            null
        }
    val validAdjustments = if (isShift && adjustments.isNotEmpty()) adjustments else null
    val includeHourlyOnlyOverrides = isShift && resolvedPayType != "daily"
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
                workplaceId = effWorkplace?.id,
                transportYen = transportYen,
                nightMultiplier = if (includeHourlyOnlyOverrides) nightMultiplierOverride else null,
                overtimeMultiplier = if (includeHourlyOnlyOverrides) overtimeMultiplierOverride else null,
                note = noteText.trim().takeIf { it.isNotEmpty() },
                pushToGoogle = pushToGoogle,
                isOneOff = isShift && isOneOff,
                payType = if (isShift && isOneOff) (resolvedPayType ?: "hourly") else null,
                dailyYen = dailyYen,
                paydayDate = cleanPaydayDate,
                colorKey = if (isShift && isOneOff) colorKey else null,
                nightBonusMode = if (includeHourlyOnlyOverrides) nightBonusModeOverride else null,
                nightBonusYen = if (includeHourlyOnlyOverrides) nightBonusYenOverride else null,
                nightStartMinute = if (includeHourlyOnlyOverrides) nightStartMinuteOverride else null,
                nightEndMinute = if (includeHourlyOnlyOverrides) nightEndMinuteOverride else null,
                overtimeBonusMode = if (includeHourlyOnlyOverrides) overtimeBonusModeOverride else null,
                overtimeBonusYen = if (includeHourlyOnlyOverrides) overtimeBonusYenOverride else null,
                overtimeThresholdMinutes = if (includeHourlyOnlyOverrides) overtimeThresholdMinutesOverride else null,
                adjustments = validAdjustments,
            ),
        paidMinutes = preview?.paidMinutes,
        estimatedYen = preview?.totalYen,
        payPreview = preview,
    )
}
