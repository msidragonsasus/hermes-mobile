package com.m57.hermescontrol.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarGridTest {
    private fun entry(
        id: String,
        title: String,
        kind: String = "event",
        source: String = "hermes",
        start: String = "2026-11-03T10:00",
    ) = CalendarEntry(id = id, kind = kind, title = title, start = start, end = start.take(11) + "23:00", source = source)

    @Test
    fun agentAndUserEntriesComeBeforeSyncedEvents() {
        val ordered =
            calendarCellOrder(
                listOf(
                    entry("g", "Google会議", source = "google", start = "2026-11-03T08:00"),
                    entry("d", "端末の予定", source = "device", start = "2026-11-03T07:00"),
                    entry("s", "コンビニ", kind = "shift", start = "2026-11-03T18:00"),
                    entry("c", "面接", source = "career", start = "2026-11-03T13:00"),
                    entry("t", "ES提出", kind = "deadline", source = "today_home", start = "2026-11-03T23:00"),
                ),
            )
        assertEquals(listOf("c", "s", "t", "d", "g"), ordered.map { it.id })
    }

    @Test
    fun cellLabelDropsSyncPrefixesAndFallsBackToWorkplace() {
        assertEquals("コンビニ", calendarCellLabel(entry("1", "[シフト] コンビニ", kind = "shift")))
        assertEquals("ES提出", calendarCellLabel(entry("2", "【締切】ES提出", kind = "deadline")))
        assertEquals(
            "塾",
            calendarCellLabel(entry("3", "[シフト]", kind = "shift").copy(workplaceName = "塾")),
        )
    }

    @Test
    fun breakRuleDraftsAreValidatedSortedAndMayBeEmpty() {
        assertEquals(
            listOf(BreakRule(361, 45), BreakRule(481, 60)),
            parseBreakRuleDrafts(listOf(BreakRuleDraft("481", "60"), BreakRuleDraft(), BreakRuleDraft("361", "45"))).getOrThrow(),
        )
        assertEquals(emptyList<BreakRule>(), parseBreakRuleDrafts(emptyList()).getOrThrow())
        assertTrue(parseBreakRuleDrafts(listOf(BreakRuleDraft("60", "90"))).isFailure)
        assertTrue(parseBreakRuleDrafts(listOf(BreakRuleDraft("360", "45"), BreakRuleDraft("360", "60"))).isFailure)
    }
}
