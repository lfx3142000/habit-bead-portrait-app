package com.habitbeads.app.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomV1BaselineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dbClass = HabitBeadsDatabase::class.java

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, dbClass)

    private val first = HabitEntity(41, "Repeat", "First", -123456, 1, 0, false, 1L, 2L)
    private val second = first.copy(id = 7, subtitle = "Second", displayOrder = 1)
    private val archived = first.copy(id = 81, name = "Archived", isArchived = true)
    private val beads = listOf(
        HabitEntryEntity(41, "2024-02-29", 9, 3L),
        HabitEntryEntity(41, "2024-03-01", 2, 4L),
        HabitEntryEntity(7, "2024-02-29", 3, 5L)
    )

    @Test fun orderedActiveAndArchived() = verify(listOf(second, archived, first), beads, false)
    @Test fun deliberatelyEmpty() = verify(emptyList(), emptyList(), true)
    @Test fun archivedOnly() = verify(listOf(archived), emptyList(), false)

    private fun verify(rows: List<HabitEntity>, entries: List<HabitEntryEntity>, premium: Boolean) {
        val name = "baseline-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, 0)
        val schema = instrumentation.context.assets.open("${dbClass.name}/1.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(1, schema.getInt("version"))
        val hash = schema.getString("identityHash")
        val active = rows.filterNot { it.isArchived }.sortedBy { it.displayOrder }
        try {
            val edit = prefs.edit().putBoolean("premium_unlocked", premium)
                .putString("theme_choice", "Grape").putBoolean("show_bead_numbers", true)
                .putInt("weekly_goal_999", 6) // stale ID
            if (active.isNotEmpty()) edit.putInt("weekly_goal_41", 2).putInt("weekly_goal_7", 5)
            assertTrue(edit.commit())
            val original = prefs.all.toMap()

            // Exercise both paths against the same fixture, using independent filenames.
            for (file in listOf(name, "$name-schema")) {
                if (file != name) helper.createDatabase(file, 1).close()
                repeat(2) { pass ->
                    val room = Room.databaseBuilder(context, dbClass, file).build()
                    try {
                        val sql = room.openHelper.writableDatabase
                        assertEquals(1, sql.version)
                        sql.query("SELECT identity_hash FROM room_master_table WHERE id=42").use {
                            assertTrue(it.moveToFirst())
                            assertEquals(hash, it.getString(0))
                        }
                        sql.query("PRAGMA integrity_check").use {
                            assertTrue(it.moveToFirst())
                            assertEquals("ok", it.getString(0))
                        }
                        runBlocking {
                            val habits = room.habitDao()
                            val history = room.habitEntryDao()
                            if (pass == 0) {
                                assertTrue(habits.getActiveHabits().isEmpty())
                                rows.forEach { habits.insertHabit(it) }
                                entries.forEach { history.upsertEntry(it) }
                            }
                            assertEquals(active, habits.getActiveHabits())
                            rows.forEach { assertEquals(it, habits.getHabitById(it.id)) }
                            assertEquals(entries.toSet(), history.getAllEntries().toSet())
                        }
                        sql.query("SELECT COUNT(*) FROM habits").use {
                            assertTrue(it.moveToFirst())
                            assertEquals(rows.size, it.getInt(0))
                        }
                        assertEquals(original, prefs.all)
                        assertEquals(premium, prefs.getBoolean("premium_unlocked", !premium))
                    } finally {
                        room.close()
                    }
                }
            }
        } finally {
            context.deleteDatabase(name)
            context.deleteDatabase("$name-schema")
            context.deleteSharedPreferences(name)
        }
    }
}
