package com.m57.hermescontrol.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class CalendarModelsTest {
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
}
