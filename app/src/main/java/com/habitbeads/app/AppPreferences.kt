package com.habitbeads.app

import android.content.Context

private const val PreferencesName = "habit_beads_preferences"
private const val ThemeChoiceKey = "theme_choice"
private const val ShowBeadNumbersKey = "show_bead_numbers"
private const val PremiumUnlockedKey = "premium_unlocked"

fun loadSavedThemeName(context: Context): String {
    return context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .getString(ThemeChoiceKey, "Warm") ?: "Warm"
}

fun saveThemeName(context: Context, themeName: String) {
    context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .edit()
        .putString(ThemeChoiceKey, themeName)
        .apply()
}

fun loadShowBeadNumbers(context: Context): Boolean {
    return context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .getBoolean(ShowBeadNumbersKey, false)
}

fun saveShowBeadNumbers(context: Context, showNumbers: Boolean) {
    context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(ShowBeadNumbersKey, showNumbers)
        .apply()
}

fun loadPremiumUnlocked(context: Context): Boolean {
    return context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .getBoolean(PremiumUnlockedKey, false)
}

fun savePremiumUnlocked(context: Context, unlocked: Boolean) {
    context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(PremiumUnlockedKey, unlocked)
        .apply()
}

private const val WeeklyGoalPrefix = "weekly_goal_"
internal val weeklyGoalRange = 1..7

internal fun weeklyGoalKey(habitId: Int) = "$WeeklyGoalPrefix$habitId"

internal fun validWeeklyGoal(days: Int): Int? = days.takeIf { it in weeklyGoalRange }

internal fun loadWeeklyGoal(context: Context, habitId: Int): Int? {
    val prefs = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
    return validWeeklyGoal(prefs.getInt(weeklyGoalKey(habitId), 0))
}

internal fun saveWeeklyGoal(context: Context, habitId: Int, days: Int?) {
    val editor = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE).edit()
    val key = weeklyGoalKey(habitId)
    if (days == null) {
        editor.remove(key)
    } else {
        require(days in weeklyGoalRange)
        editor.putInt(key, days)
    }
    editor.apply()
}

internal fun clearWeeklyGoals(context: Context) {
    val prefs = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
    val editor = prefs.edit()
    prefs.all.keys.filter { it.startsWith(WeeklyGoalPrefix) }.forEach { editor.remove(it) }
    editor.apply()
}
