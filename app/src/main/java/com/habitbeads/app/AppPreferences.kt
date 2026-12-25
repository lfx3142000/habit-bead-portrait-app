package com.habitbeads.app

import android.content.Context

private const val PreferencesName = "habit_beads_preferences"
private const val PremiumUnlockedKey = "premium_unlocked"

fun loadPremiumUnlocked(context: Context): Boolean {
    return context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .getBoolean(PremiumUnlockedKey, false)
}

private const val WeeklyGoalPrefix = "weekly_goal_"
internal val weeklyGoalRange = 1..7

internal fun weeklyGoalKey(habitId: Int) = "$WeeklyGoalPrefix$habitId"

internal fun validWeeklyGoal(days: Int): Int? = days.takeIf { it in weeklyGoalRange }
