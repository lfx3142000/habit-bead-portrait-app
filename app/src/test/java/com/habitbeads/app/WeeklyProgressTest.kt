package com.habitbeads.app

import java.util.Calendar
import java.util.GregorianCalendar
import org.junit.Assert.assertEquals
import org.junit.Test

class WeeklyProgressTest {
    private val today = GregorianCalendar(2026, Calendar.JANUARY, 3, 0, 0)
    private val days = recentDays(today)

    @Test fun countsDistinctDatesForOneHabitWithoutChangingRepeats() {
        val counts = mutableMapOf("1:2026-01-03" to 9, "1:2026-01-02" to 3, "2:2026-01-01" to 1)
        assertEquals(2, activeDaysLastWeek(1, days, counts))
        assertEquals(9, counts["1:2026-01-03"]!!)
        counts["1:2026-01-03"] = 1
        assertEquals(2, activeDaysLastWeek(1, days, counts))
        counts.remove("1:2026-01-03")
        assertEquals(1, activeDaysLastWeek(1, days, counts))
    }

    @Test fun includesTodayAndSixPreviousDaysAcrossNewYear() {
        assertEquals("2026-01-03", days.last().dateKey)
        assertEquals(7, activeDaysLastWeek(1, days, days.associate { "1:${it.dateKey}" to 2 }))
        val counts = mapOf("1:2025-12-28" to 1, "1:2026-01-03" to 1)
        assertEquals(2, activeDaysLastWeek(1, days, counts))
        assertEquals(0, activeDaysLastWeek(1, days, mapOf("1:2025-12-27" to 1, "1:2026-01-04" to 1)))
        today.add(Calendar.DAY_OF_YEAR, 1)
        assertEquals(1, activeDaysLastWeek(1, recentDays(today), counts))
    }

    @Test fun ignoresMissingAndNonpositiveCounts() {
        assertEquals(0, activeDaysLastWeek(1, days, emptyMap()))
        assertEquals(0, activeDaysLastWeek(1, days, mapOf("1:2026-01-03" to 0, "1:2026-01-02" to -1)))
    }

    @Test fun goalsAreOptionalAndScopedToOneHabit() {
        val saved = mutableMapOf(weeklyGoalKey(1) to 3, weeklyGoalKey(11) to 7)
        saved.remove(weeklyGoalKey(1))
        assertEquals(null, validWeeklyGoal(saved.getOrDefault(weeklyGoalKey(1), 0)))
        assertEquals(7, saved.getValue(weeklyGoalKey(11)))
        for (days in 1..7) assertEquals(days, validWeeklyGoal(days))
        assertEquals(null, validWeeklyGoal(-1))
        assertEquals(null, validWeeklyGoal(8))
    }

    @Test fun goalsUseActiveDatesAndNeverCapProgress() {
        val active = activeDaysLastWeek(1, days, mapOf("1:2026-01-03" to 9))
        assertEquals("1 day", weeklyProgressLabel(active, 2))
        assertEquals("1 day · Goal met", weeklyProgressLabel(active, 1))
        assertEquals("7 days · Goal met", weeklyProgressLabel(7, 3))
        assertEquals("7 days", weeklyProgressLabel(7, null))
        assertEquals("0 days", weeklyProgressLabel(0, 7))
    }
}
