package com.habitbeads.app.data.candidate

import android.content.SharedPreferences
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.data.HabitBeadsDatabase
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CandidateImportTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = "import-" + UUID.randomUUID()
    private val prefs = context.getSharedPreferences(file, 0)
    @get:Rule val old = MigrationTestHelper(instrumentation, HabitBeadsDatabase::class.java)

    private class Guard(private val data: SharedPreferences) : SharedPreferences by data {
        override fun getAll(): MutableMap<String, *> = error("bulk read")
        override fun edit(): SharedPreferences.Editor = error("write")
        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            check(key == "show_bead_numbers")
            return data.getBoolean(key, defValue)
        }
        override fun getString(key: String?, defValue: String?): String? {
            check(key == "theme_choice")
            return data.getString(key, defValue)
        }
        override fun getInt(key: String?, defValue: Int): Int {
            check(key in setOf("weekly_goal_41", "weekly_goal_7", "weekly_goal_9", "weekly_goal_10"))
            return data.getInt(key, defValue)
        }
    }

    @Test fun emptyV1() = exercise("empty")
    @Test fun archivedOnlyV1() = exercise("archive")
    @Test fun newDatabase() = exercise("fresh")
    @Test fun activeAndInvalidGoals() = exercise("active")
    @Test fun rollbackRetryAndConcurrentOpen() = exercise("failure")

    private fun exercise(mode: String) = runBlocking {
        val active = mode == "active" || mode == "failure"
        val fresh = mode == "fresh"
        try {
            if (!fresh) old.createDatabase(file, 1).use { sql ->
                if (mode != "empty") sql.execSQL("INSERT INTO habits VALUES (81,'Old','',-1,1,4,1,3,4)")
                if (active) {
                    sql.execSQL("""INSERT INTO habits VALUES
                        (7,'Same','Second',-1,1,1,0,1,2),(41,'Same','First',-2,1,0,0,3,4),
                        (9,'Third','',-1,1,2,0,1,2),(10,'Fourth','',-1,1,3,0,1,2)""")
                    sql.execSQL("""INSERT INTO habit_entries VALUES
                        (41,'2024-02-29',9,5),(41,'2024-03-01',2,6),(7,'2024-02-29',3,7)""")
                }
            }
            val edit = prefs.edit().putInt("weekly_goal_41", 2).putInt("weekly_goal_7", 7)
                .putInt("weekly_goal_81", 4).putInt("weekly_goal_999", 5)
                .putString("weekly_goal_9", "4").putInt("weekly_goal_10", 8)
                .putString("theme_choice", if (fresh) "invalid" else "Grape")
                .putBoolean("premium_unlocked", active).putString("unrelated", "sentinel")
            if (fresh) edit.putInt("show_bead_numbers", 1) else edit.putBoolean("show_bead_numbers", true)
            assertTrue(edit.commit())
            val original = prefs.all.toMap()
            val guarded = Guard(prefs)
            if (mode == "failure") {
                val db = Room.databaseBuilder(context, CandidateDatabase::class.java, file)
                    .addMigrations(migration1To2).build()
                try {
                    val failure = runCatching { db.importOnce(guarded) { error("before commit") } }
                    assertEquals("before commit", failure.exceptionOrNull()?.message)
                    assertEquals(TrackerSettings(1, "Warm", false, true, false, 0L),
                        db.initializationDao().settings())
                    db.openHelper.readableDatabase.query("SELECT id FROM habits WHERE weeklyGoal IS NOT NULL")
                        .use { assertEquals(0, it.count) }
                } finally { db.close() }

                val retry = Room.databaseBuilder(context, CandidateDatabase::class.java, file).build()
                try {
                    val results = coroutineScope {
                        List(4) { async { retry.importOnce(guarded) } }.awaitAll()
                    }
                    assertEquals(1, results.count { it })
                } finally { retry.close() } // Commit completed before any consumer saw the handle.
            }
            repeat(2) { pass ->
                val db = openCandidate(context, file, guarded)
                try {
                    val dao = db.initializationDao()
                    assertEquals(TrackerSettings(1, if (fresh) "Warm" else "Grape",
                        !fresh, !fresh, true, 1L), dao.settings())
                    assertEquals(if (active) listOf(41, 7, 9, 10) else emptyList(), dao.activeIds())
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT id,weeklyGoal FROM habits ORDER BY displayOrder").use { cursor ->
                        val actual = buildList<Pair<Int, Int?>> {
                            while (cursor.moveToNext()) add(cursor.getInt(0) to
                                if (cursor.isNull(1)) null else cursor.getInt(1))
                        }
                        val expected = buildList<Pair<Int, Int?>> {
                            if (active) addAll(listOf(41 to 2, 7 to 7, 9 to null, 10 to null))
                            if (active || mode == "archive") add(81 to null)
                        }
                        assertEquals(expected, actual)
                    }
                    sql.query("SELECT habitId,dateKey,count FROM habit_entries ORDER BY habitId,dateKey").use {
                        val actual = buildList<String> {
                            while (it.moveToNext()) add("${it.getInt(0)}/${it.getString(1)}/${it.getInt(2)}")
                        }
                        assertEquals(if (active) listOf("7/2024-02-29/3", "41/2024-02-29/9",
                            "41/2024-03-01/2") else emptyList(), actual)
                    }
                    assertTrue(runCatching {
                        sql.execSQL("INSERT INTO tracker_settings VALUES(2,'Warm',0,0,0,0)")
                    }.isFailure)
                    assertFalse(db.importOnce(guarded))
                    if (pass == 0) assertEquals(original, prefs.all)
                } finally { db.close() }
                if (pass == 0) {
                    // Simulate stale legacy changes after the marker has committed.
                    assertTrue(prefs.edit().putInt("weekly_goal_41", 6).putString("theme_choice", "Ocean").commit())
                }
            }
            assertEquals(original + mapOf("weekly_goal_41" to 6, "theme_choice" to "Ocean"), prefs.all)
        } finally {
            context.deleteDatabase(file)
            context.deleteSharedPreferences(file)
        }
    }
}
