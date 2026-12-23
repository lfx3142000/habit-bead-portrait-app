package com.habitbeads.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

fun recentDays(today: Calendar = Calendar.getInstance()): List<DayInfo> {
    val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = today.timeZone }
    val dayFormat = SimpleDateFormat("EEE", Locale.US).apply { timeZone = today.timeZone }
    val dateFormat = SimpleDateFormat("d", Locale.US).apply { timeZone = today.timeZone }
    val todayKey = keyFormat.format(today.time)
    return (13 downTo 0).map { daysAgo ->
        val calendar = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -daysAgo) }
        val key = keyFormat.format(calendar.time)
        DayInfo(key, dayFormat.format(calendar.time).take(3), dateFormat.format(calendar.time), key == todayKey)
    }
}

// The tracker provides one date per day, oldest first, ending today.
internal fun activeDaysLastWeek(habitId: Int, days: List<DayInfo>, counts: Map<String, Int>): Int =
    days.takeLast(7).count { (counts["$habitId:${it.dateKey}"] ?: 0) > 0 }
