package com.m57.hermescontrol.calendar

import com.m57.hermescontrol.home.TODAY_ACTIONABLE
import com.m57.hermescontrol.home.TodayPlan
import com.m57.hermescontrol.home.TodayTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

class CalendarModelsTest {
    @Test
    fun omittedWorkplaceRulesPreserveHistoryWhileExplicitEmptyListsClearIt() {
        val json = kotlinx.serialization.json.Json
        val request = WorkplaceRequest(name = "A", hourlyYen = 1100)
        assertFalse("wage_rates" in request.wirePayload(json))
        assertFalse("break_rules" in request.wirePayload(json))
        val patch = request.copy(breakRules = emptyList()).wirePayload(json)
        assertFalse("wage_rates" in patch)
        assertEquals("[]", patch["break_rules"].toString())
        assertEquals("[]", request.copy(wageRates = emptyList()).wirePayload(json)["wage_rates"].toString())
    }

    @Test
    fun shiftUsesDatedRateAndPreservesExplicitZeroOverrides() {
        val workplace = Workplace(
            id = "a", name = "A", hourlyYen = 1100, transportYen = 100,
            wageRates = listOf(
                WageRateEntry("2026-10-12", 1300, transportYen = 0),
                WageRateEntry("2026-04", 1250, nightMultiplier = 1.5),
            ),
        )
        assertEquals(1100, workplace.currentEffectiveHourlyYen(LocalDate.parse("2026-03-31")))
        assertEquals("2026-04-01", workplace.effectiveRateForDate("2026-04-01T22:00").effectiveFrom)
        assertEquals(1250, workplace.effectiveRateForDate("2026-10-11").hourlyYen)
        val october = workplace.effectiveRateForDate("2026-10-12")
        assertEquals(1300, october.hourlyYen)
        assertEquals(0, october.transportYen)
        assertEquals(1.25, october.nightMultiplier, 0.001)
        fun validate(wage: String) = validateCalendarInput(
            null, "shift", "A", "2026-04-01", "22:00", "2026-04-01", "23:00", "0", wage, workplace,
        ) as EntryValidation.Valid
        val inherited = validate("")
        assertNull(inherited.request.hourlyYen)
        assertEquals(1975, inherited.estimatedYen)
        val free = validate("0")
        assertEquals(0, free.request.hourlyYen)
        assertEquals(100, free.estimatedYen)
    }

    @Test
    fun breakTiersAndOvertimeRespectExactMinutes() {
        val workplace = Workplace(
            id = "a", name = "A", hourlyYen = 1200, overtimeThresholdMinutes = 450,
            defaultBreakMinutes = 15, breakRules = listOf(BreakRule(480, 60), BreakRule(360, 45)),
        )
        assertEquals(listOf(0, 45, 60), listOf(240, 390, 540).map(workplace::defaultBreakMinutesForShift))
        assertEquals(45, workplace.defaultBreakMinutesForShift(360))
        assertEquals(15, workplace.copy(breakRules = emptyList()).defaultBreakMinutesForShift(240))
        val start = LocalDate.parse("2026-04-01").atTime(9, 0)
        val pay = computeShiftPayPreview(start, start.plusMinutes(481), 30, null, workplace)
        assertEquals(1, pay.overtimeMinutes)
        assertEquals(5, pay.overtimeBonusYen)
        assertEquals("7時間30分（450分）", formatOvertimeThresholdJa(450))
    }

    private val nightShift =
        CalendarEntry(
            id = "check-night",
            kind = "shift",
            title = "移行テスト",
            start = "2026-11-30T22:00",
            end = "2026-12-01T05:00",
            breakMinutes = 60,
            hourlyYen = 1200,
            paidMinutes = 360,
            estimatedYen = 7200,
        )

    @Test
    fun crossMonthNightShiftOverlapsBothStartAndEndDates() {
        assertFalse(nightShift.overlapsDate(LocalDate.of(2026, 11, 29)))
        assertTrue(nightShift.overlapsDate(LocalDate.of(2026, 11, 30)))
        assertTrue(nightShift.overlapsDate(LocalDate.of(2026, 12, 1)))
        assertFalse(nightShift.overlapsDate(LocalDate.of(2026, 12, 2)))
    }

    @Test
    fun summarizeEntriesForMonthCountsCrossMonthShiftInStartMonthOnly() {
        val decShift =
            CalendarEntry(
                id = "dec-day",
                kind = "shift",
                title = "日勤",
                start = "2026-12-05T09:00",
                end = "2026-12-05T14:00",
                breakMinutes = 30,
                hourlyYen = null,
            )
        val decEvent =
            CalendarEntry(
                id = "dec-evt",
                kind = "event",
                title = "歯医者",
                start = "2026-12-05T16:00",
                end = "2026-12-05T17:00",
            )

        val novSummary = summarizeEntriesForMonth(YearMonth.of(2026, 11), listOf(nightShift))
        assertEquals(1, novSummary.shiftCount)
        assertEquals(360, novSummary.paidMinutes)
        assertEquals(7200, novSummary.estimatedYen)
        assertEquals(0, novSummary.carryInShiftCount)

        val decSummary = summarizeEntriesForMonth(YearMonth.of(2026, 12), listOf(nightShift, decShift, decEvent))
        assertEquals(1, decSummary.shiftCount)
        assertEquals(270, decSummary.paidMinutes)
        assertEquals(0, decSummary.estimatedYen)
        assertEquals(1, decSummary.unpricedShiftCount)
        assertEquals(1, decSummary.carryInShiftCount)
        assertEquals(1, decSummary.eventCount)
    }

    @Test
    fun formatsTimeRangesAcrossSameDayOvernightAndContinuationDays() {
        assertEquals("22:00–翌05:00", formatTimeRangeForDate(nightShift, LocalDate.of(2026, 11, 30)))
        assertEquals("継続–05:00", formatTimeRangeForDate(nightShift, LocalDate.of(2026, 12, 1)))

        val sameDay = nightShift.copy(start = "2026-11-28T18:00", end = "2026-11-28T22:00")
        assertEquals("18:00–22:00", formatTimeRangeForDate(sameDay, LocalDate.of(2026, 11, 28)))

        val multiDay = nightShift.copy(start = "2026-11-28T18:00", end = "2026-11-30T10:00")
        assertEquals("18:00–11/30 10:00", formatTimeRangeForDate(multiDay, LocalDate.of(2026, 11, 28)))
        assertEquals("終日継続", formatTimeRangeForDate(multiDay, LocalDate.of(2026, 11, 29)))
        assertEquals("継続–10:00", formatTimeRangeForDate(multiDay, LocalDate.of(2026, 11, 30)))
    }

    @Test
    fun validatesInputsAndComputesShiftPreview() {
        val valid =
            validateCalendarInput(
                id = null,
                kind = "shift",
                title = "  夜勤  ",
                startDate = "2026-11-30",
                startTime = "22:00",
                endDate = "2026-12-01",
                endTime = "05:00",
                breakText = "60",
                hourlyYenText = "1200",
            ) as EntryValidation.Valid
        assertEquals("夜勤", valid.request.title)
        assertEquals(360, valid.paidMinutes)
        assertEquals(7200, valid.estimatedYen)

        val eventIgnoresShiftFields =
            validateCalendarInput(
                id = "e1",
                kind = "event",
                title = "会議",
                startDate = "2026-11-28",
                startTime = "10:00",
                endDate = "2026-11-28",
                endTime = "11:00",
                breakText = "30",
                hourlyYenText = "1500",
            ) as EntryValidation.Valid
        assertEquals(0, eventIgnoresShiftFields.request.breakMinutes)
        assertNull(eventIgnoresShiftFields.request.hourlyYen)
        assertNull(eventIgnoresShiftFields.paidMinutes)

        assertTrue(
            validateCalendarInput(
                id = null,
                kind = "shift",
                title = "逆転",
                startDate = "2026-11-28",
                startTime = "12:00",
                endDate = "2026-11-28",
                endTime = "10:00",
                breakText = "0",
                hourlyYenText = "",
            ) is EntryValidation.Invalid,
        )
        assertTrue(
            validateCalendarInput(
                id = null,
                kind = "shift",
                title = "休憩過多",
                startDate = "2026-11-28",
                startTime = "10:00",
                endDate = "2026-11-28",
                endTime = "11:00",
                breakText = "61",
                hourlyYenText = "",
            ) is EntryValidation.Invalid,
        )
    }

    @Test
    fun buildsSundayFirstGridAndFindsNextUpcomingEntry() {
        // 2026-11-01 is Sunday -> 0 leading blanks, 30 days + 5 trailing blanks = 35 cells.
        val novCells = monthGridDays(YearMonth.of(2026, 11))
        assertEquals(35, novCells.size)
        assertEquals(LocalDate.of(2026, 11, 1), novCells.first())
        assertEquals(LocalDate.of(2026, 11, 30), novCells[29])
        assertNull(novCells[30])

        val upcoming =
            nextUpcomingEntry(
                listOf(
                    nightShift.copy(id = "past", start = "2026-11-27T10:00", end = "2026-11-27T12:00"),
                    nightShift.copy(id = "today", start = "2026-11-28T10:00", end = "2026-11-28T12:00"),
                    nightShift,
                ),
                today = LocalDate.of(2026, 11, 28),
            )
        assertEquals("check-night", upcoming?.id)
    }

    @Test
    fun computesShiftPayPreviewWithNightOvertimeWeekendAndTransport() {
        val wp =
            Workplace(
                id = "wp-1",
                name = "コンビニ",
                hourlyYen = 1200,
                nightMultiplier = 1.25,
                overtimeMultiplier = 1.25,
                overtimeThresholdMinutes = 480,
                weekendBonusYen = 100,
                transportYen = 500,
                defaultBreakMinutes = 60,
                cutoffDay = 15,
            )
        // 2026-11-28 is Saturday. 14:00 -> 24:00 (next day 00:00) = 10h, 60m break -> 9h paid (540m).
        // Day raw = 8h (14-22), night raw = 2h (22-24). Break 60m comes out of day -> paidNight = 120m.
        // Overtime = 540 - 480 = 60m.
        // Base = 540 * 1200 / 60 = 10800
        // Night bonus = 120 * 1200 * 0.25 / 60 = 600
        // Overtime bonus = 60 * 1200 * 0.25 / 60 = 300
        // Weekend bonus = 540 * 100 / 60 = 900
        // Wage = 12600, Transport = 500, Total = 13100.
        val valid =
            validateCalendarInput(
                id = null,
                kind = "shift",
                title = "コンビニ",
                startDate = "2026-11-28",
                startTime = "14:00",
                endDate = "2026-11-29",
                endTime = "00:00",
                breakText = "60",
                hourlyYenText = "",
                workplace = wp,
            ) as EntryValidation.Valid

        val pay = requireNotNull(valid.payPreview)
        assertEquals(540, pay.paidMinutes)
        assertEquals(120, pay.nightMinutes)
        assertEquals(60, pay.overtimeMinutes)
        assertEquals(10800, pay.baseYen)
        assertEquals(600, pay.nightBonusYen)
        assertEquals(300, pay.overtimeBonusYen)
        assertEquals(900, pay.weekendBonusYen)
        assertEquals(500, pay.transportYen)
        assertEquals(12600, pay.wageOnlyYen)
        assertEquals(13100, pay.totalYen)
        assertEquals(13100, valid.estimatedYen)
        assertEquals("wp-1", valid.request.workplaceId)
    }

    @Test
    fun mergesDeviceCalendarWithoutDuplicatingHermesOrGoogleEntries() {
        val server =
            listOf(
                nightShift,
                CalendarEntry(
                    id = "gcal:1",
                    kind = "event",
                    title = "ゼミ発表",
                    start = "2026-11-28T13:00",
                    end = "2026-11-28T14:30",
                    source = "google",
                    readonly = true,
                ),
            )
        val device =
            listOf(
                // Duplicate via [hermes-id:check-night] marker
                CalendarEntry(
                    id = "dev:1",
                    kind = "event",
                    title = "[シフト] 移行テスト",
                    start = "2026-11-30T22:00",
                    end = "2026-12-01T05:00",
                    source = "device",
                    sourceRef = "hermes:check-night",
                    readonly = true,
                ),
                // Duplicate of Google event by title + start
                CalendarEntry(
                    id = "dev:2",
                    kind = "event",
                    title = "ゼミ発表",
                    start = "2026-11-28T13:00",
                    end = "2026-11-28T14:30",
                    source = "device",
                    readonly = true,
                ),
                // Unique device-only event
                CalendarEntry(
                    id = "dev:3",
                    kind = "event",
                    title = "美容院",
                    start = "2026-11-29T11:00",
                    end = "2026-11-29T12:00",
                    source = "device",
                    readonly = true,
                ),
            )
        val merged = mergeDeviceCalendarEntries(server, device)
        assertEquals(3, merged.size)
        assertEquals(listOf("gcal:1", "dev:3", "check-night"), merged.map { it.id })
    }

    @Test
    fun validatesDeadlineKindAndFormatsLabel() {
        val valid =
            validateCalendarInput(
                id = null,
                kind = "deadline",
                title = "ES提出",
                startDate = "2026-11-29",
                startTime = "23:00",
                endDate = "2026-11-29",
                endTime = "23:59",
                breakText = "30",
                hourlyYenText = "1200",
                noteText = "マイページから提出",
            ) as EntryValidation.Valid
        assertEquals("deadline", valid.request.kind)
        assertNull(valid.request.hourlyYen)
        assertEquals("マイページから提出", valid.request.note)

        val entry =
            CalendarEntry(
                id = "dl-1",
                kind = "deadline",
                title = "ES提出",
                start = "2026-11-29T23:00",
                end = "2026-11-29T23:59",
                source = "career",
            )
        assertEquals("締切（終日）", formatTimeRangeForDate(entry, LocalDate.of(2026, 11, 29)))
        assertEquals("就活締切", entry.sourceLabelJa())
    }

    @Test
    fun mergesLiveTodayPlanMailManabaTasksAndOpenReviewCandidatesIntoHub() {
        val now = Instant.parse("2026-11-28T03:00:00Z") // 2026-11-28 12:00 JST
        val today = LocalDate.of(2026, 11, 28)
        val hub =
            TodayHubResponse(
                today = "2026-11-28",
                tasks =
                    listOf(
                        TodayHubTask(
                            id = "career:tasks:es1",
                            rawId = "es1",
                            title = "株式会社テスト ES提出",
                            source = "career",
                            sourceLabel = "就活",
                            deadline = "2026-11-28T23:59",
                            priority = 1,
                            inCalendar = true,
                        ),
                    ),
            )
        val plan =
            TodayPlan(
                day = "2026-11-28",
                plan_day = "2026-11-28",
                checked_at = "2026-11-28T08:30:00+09:00",
                state = "complete",
                tasks =
                    listOf(
                        // Duplicate of career task (should dedupe)
                        TodayTask(
                            id = "mail-dup",
                            title = "株式会社テスト ES提出",
                            reason = "案内メール",
                            source = "gmail",
                            source_title = "ES案内",
                            url = "https://mail.google.com/mail/u/0/#inbox/1",
                            priority = 1,
                            deadline = "2026-11-28T23:59",
                            actionability = TODAY_ACTIONABLE,
                        ),
                        // Actionable manaba assignment due today
                        TodayTask(
                            id = "manaba-1",
                            title = "マクロ経済学 第4回レポート",
                            reason = "manaba未提出課題",
                            source = "manaba",
                            source_title = "マクロ経済学",
                            url = "https://manaba.hit-u.ac.jp/ct/report_4",
                            priority = 1,
                            deadline = "2026-11-28T18:00",
                            actionability = TODAY_ACTIONABLE,
                        ),
                        // Overdue actionable mail task
                        TodayTask(
                            id = "mail-overdue",
                            title = "履修登録確認の返信",
                            reason = "教務課メール",
                            source = "gmail",
                            source_title = "教務課",
                            url = "https://mail.google.com/mail/u/0/#inbox/2",
                            priority = 1,
                            deadline = "2026-11-27T17:00",
                            actionability = TODAY_ACTIONABLE,
                        ),
                    ),
                review_tasks =
                    listOf(
                        // Open candidate (should be surfaced directly!)
                        TodayTask(
                            id = "rev-open",
                            title = "冬季インターン説明会申込",
                            reason = "案内メール",
                            source = "gmail",
                            source_title = "説明会",
                            url = "https://mail.google.com/mail/u/0/#inbox/3",
                            priority = 3,
                            deadline = "2026-12-01T17:00",
                            actionability = "review",
                            review_reason = "optional",
                        ),
                        // Expired candidate (should NOT clutter openReview)
                        TodayTask(
                            id = "rev-expired",
                            title = "締切済みセミナー案内",
                            reason = "案内メール",
                            source = "gmail",
                            source_title = "セミナー",
                            url = "",
                            priority = 3,
                            deadline = "2026-11-20T17:00",
                            actionability = "review",
                            review_reason = "expired",
                        ),
                    ),
            )

        val merged = mergeTodayHubWithPlan(hub, emptyList(), plan, now, today)
        // Active tasks: career ES (deduped) + manaba-1
        assertEquals(listOf("career:tasks:es1", "today:manaba-1"), merged.tasks.map { it.id })
        // Overdue: mail-overdue
        assertEquals(listOf("today:mail-overdue"), merged.overdue.map { it.id })
        // Schedule projects today's manaba deadline!
        assertTrue(merged.schedule.any { it.id == "deadline:today:manaba-1" && it.title == "マクロ経済学 第4回レポート" })
        // Open review exposes only non-expired candidate; totalReviewCount tracks both
        assertEquals(listOf("rev-open"), merged.openReview.map { it.id })
        assertEquals(2, merged.totalReviewCount)
    }

    @Test
    fun jpHolidaysAndPaydayAdjustmentsMatchServerRules() {
        assertTrue(isJpHoliday(LocalDate.of(2026, 1, 1)))
        assertTrue(isJpHoliday(LocalDate.of(2026, 1, 12)))
        assertTrue(isJpHoliday(LocalDate.of(2026, 3, 20)))
        assertTrue(isJpHoliday(LocalDate.of(2026, 5, 6)))
        assertTrue(isJpHoliday(LocalDate.of(2026, 9, 22)))
        assertFalse(isJpHoliday(LocalDate.of(2026, 11, 24)))

        assertEquals(LocalDate.of(2026, 12, 25), computePaydayDate(YearMonth.of(2026, 11), 1, 25, "none"))
        assertEquals(LocalDate.of(2026, 10, 30), computePaydayDate(YearMonth.of(2026, 10), 0, 0, "before"))
        assertEquals(LocalDate.of(2026, 11, 2), computePaydayDate(YearMonth.of(2026, 10), 0, 0, "after"))
        assertEquals(LocalDate.of(2026, 11, 20), computePaydayDate(YearMonth.of(2026, 10), 1, 23, "before"))
        assertEquals(LocalDate.of(2026, 11, 24), computePaydayDate(YearMonth.of(2026, 10), 1, 23, "after"))
    }

    @Test
    fun dailyPayCustomNightWindowJpHolidaysHolidayNightAndAdjustments() {
        val dailyWp =
            Workplace(
                id = "wp-daily",
                name = "イベント",
                payType = "daily",
                dailyYen = 12000,
                transportMode = "monthly",
                transportYen = 4000,
            )
        val dailyStart = LocalDate.of(2026, 11, 14).atTime(14, 0)
        val dailyPay = computeShiftPayPreview(dailyStart, dailyStart.plusHours(11), 60, null, dailyWp)
        assertEquals("daily", dailyPay.payType)
        assertEquals(0, dailyPay.overtimeMinutes)
        assertEquals(0, dailyPay.nightBonusYen)
        assertEquals(0, dailyPay.transportYen)
        assertEquals(12000, dailyPay.totalYen)

        val advWp =
            Workplace(
                id = "wp-adv",
                name = "塾チューター",
                hourlyYen = 1500,
                transportYen = 800,
                holidayDays = listOf(2), // Wednesday
                holidayIncludeJpHolidays = true,
                weekendBonusYen = 200,
                nightStartMinute = 23 * 60,
                nightEndMinute = 6 * 60,
                nightBonusMode = "yen",
                nightBonusYen = 400,
                holidayNightEnabled = true,
                holidayNightBonusMode = "yen",
                holidayNightBonusYen = 600,
                overtimeThresholdMinutes = 360,
                overtimeBonusMode = "yen",
                overtimeBonusYen = 300,
            )
        val holStart = LocalDate.of(2026, 11, 23).atTime(18, 0) // 勤労感謝の日 (Mon)
        val holPay =
            computeShiftPayPreview(
                startDt = holStart,
                endDt = holStart.plusHours(6),
                breakMinutes = 0,
                hourlyYen = null,
                workplace = advWp,
                adjustments = listOf(ShiftAdjustment("食事補助", 1000), ShiftAdjustment("源泉", -300)),
            )
        assertEquals(60, holPay.nightMinutes)
        assertEquals(600, holPay.nightBonusYen)
        assertEquals(1200, holPay.weekendBonusYen)
        assertEquals(700, holPay.adjustmentsYen)
        assertEquals(11500, holPay.wageOnlyYen) // 9000 + 600 + 1200 + 700
        assertEquals(12300, holPay.totalYen)
    }

    @Test
    fun oneOffValidationAllowsBlankTitleAndComputesDirectAllowances() {
        val valid =
            validateCalendarInput(
                id = null,
                kind = "shift",
                title = "",
                startDate = "2026-11-12",
                startTime = "20:00",
                endDate = "2026-11-13",
                endTime = "05:00",
                breakText = "0",
                hourlyYenText = "1400",
                isOneOff = true,
                payTypeOverride = "hourly",
                paydayDateText = "2026-11-20",
                colorKey = "warning",
                nightBonusModeOverride = "percent",
                nightMultiplierOverride = 1.25,
                overtimeBonusModeOverride = "percent",
                overtimeMultiplierOverride = 1.25,
                overtimeThresholdMinutesOverride = 480,
                adjustments = listOf(ShiftAdjustment("遠方手当", 500)),
            ) as EntryValidation.Valid
        assertEquals("単発バイト", valid.request.title)
        assertTrue(valid.request.isOneOff)
        assertEquals("2026-11-20", valid.request.paydayDate)
        assertEquals("warning", valid.request.colorKey)
        assertEquals(15900, valid.estimatedYen) // 12600 + 2450 + 350 + 500
    }

    @Test
    fun workplaceRequestWirePayloadSerializesNewFieldsWhileKeepingOmissionContract() {
        val json = kotlinx.serialization.json.Json { encodeDefaults = false }
        val req =
            WorkplaceRequest(
                name = "テスト先",
                payType = "daily",
                dailyYen = 10000,
                transportMode = "monthly",
                transportYen = 5000,
                paydayMonthOffset = 2,
                paydayDay = 15,
                paydayHolidayShift = "before",
                holidayDays = listOf(0, 6),
                holidayIncludeJpHolidays = true,
            )
        val wire = req.wirePayload(json)
        assertFalse("wage_rates" in wire)
        assertFalse("break_rules" in wire)
        assertEquals("\"daily\"", wire["pay_type"].toString())
        assertEquals("10000", wire["daily_yen"].toString())
        assertEquals("\"monthly\"", wire["transport_mode"].toString())
        assertEquals("true", wire["holiday_include_jp_holidays"].toString())
    }
}
