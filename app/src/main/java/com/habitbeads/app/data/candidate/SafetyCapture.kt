package com.habitbeads.app.data.candidate

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.backup.SafetyCopy
import com.habitbeads.app.data.HabitEntryEntity

// Verify SQLite storage classes before Room can coerce an invalid value.
private fun Cursor.number(i: Int): Long {
    require(getType(i) == Cursor.FIELD_TYPE_INTEGER)
    return getLong(i)
}

private fun Cursor.int(i: Int): Int {
    val value = number(i)
    require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
    return value.toInt()
}

private fun Cursor.flag(i: Int) = int(i).also { require(it in 0..1) } == 1

private fun SupportSQLiteDatabase.captureRows(
    sql: String, limit: Int, accept: (Cursor) -> Unit
) {
    query("$sql LIMIT ${limit + 1}").use { c ->
        while (c.moveToNext()) {
            require(c.position < limit)
            accept(c)
        }
    }
}

internal fun SupportSQLiteDatabase.captureSafety(): SafetyCopy {
    require(version == 2 && inTransaction())
    var sequence: Int? = null
    captureRows("SELECT seq FROM sqlite_sequence WHERE name='habits'", 1) { sequence = it.int(0) }
    val settings = mutableListOf<TrackerSettings>()
    captureRows("""SELECT id,CAST(theme AS BLOB),showBeadNumbers,initialized,legacyImported,
        revision,typeof(theme) FROM tracker_settings""", 1) { c ->
        require(c.getString(6) == "text")
        settings.add(TrackerSettings(c.int(0), SafetyCodec.strictText(c.getBlob(1)),
            c.flag(2), c.flag(3), c.flag(4), c.number(5)))
    }
    val habits = mutableListOf<CandidateHabit>()
    captureRows("""SELECT id,CAST(name AS BLOB),CAST(subtitle AS BLOB),colorArgb,target,
        displayOrder,isArchived,createdAt,updatedAt,weeklyGoal,typeof(name),typeof(subtitle)
        FROM habits ORDER BY id""", BackupCodec.MAX_HABITS) { c ->
        require(c.getString(10) == "text" && c.getString(11) == "text")
        habits.add(CandidateHabit(c.int(0), SafetyCodec.strictText(c.getBlob(1)),
            SafetyCodec.strictText(c.getBlob(2)), c.int(3), c.int(4), c.int(5), c.flag(6),
            c.number(7), c.number(8), if (c.isNull(9)) null else c.int(9)))
    }
    val history = mutableListOf<HabitEntryEntity>()
    captureRows("""SELECT habitId,CAST(dateKey AS BLOB),count,updatedAt,typeof(dateKey)
        FROM habit_entries ORDER BY habitId,dateKey""", BackupCodec.MAX_ENTRIES) { c ->
        require(c.getString(4) == "text")
        history.add(HabitEntryEntity(c.int(0), SafetyCodec.strictText(c.getBlob(1)), c.int(2), c.number(3)))
    }
    return SafetyCopy(settings.single(), sequence, habits, history)
}
