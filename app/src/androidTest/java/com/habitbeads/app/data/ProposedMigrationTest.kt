package com.habitbeads.app.data

import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProposedMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = "isolated-" + UUID.randomUUID()
    private val destination = ProposedV2Database::class.java
    @get:Rule val old = MigrationTestHelper(instrumentation, HabitBeadsDatabase::class.java)
    @get:Rule val proposed = MigrationTestHelper(instrumentation, destination)

    private fun SupportSQLiteDatabase.rows(sql: String) = query(sql).use { cursor ->
        buildList<List<String?>> {
            while (cursor.moveToNext()) add((0 until cursor.columnCount).map { cursor.getString(it) })
        }
    }

    private fun snapshot(db: SupportSQLiteDatabase) = listOf(
        db.rows("""SELECT rowid,id,name,subtitle,colorArgb,target,displayOrder,isArchived,createdAt,updatedAt
                   FROM habits ORDER BY displayOrder,id"""),
        db.rows("SELECT rowid,* FROM habit_entries ORDER BY habitId,dateKey"),
        db.rows("SELECT seq FROM sqlite_sequence WHERE name='habits'")
    )

    private fun identity(db: SupportSQLiteDatabase, type: Class<*>, version: Int) {
        val schema = instrumentation.context.assets.open("${type.name}/$version.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(version, db.version)
        assertEquals(schema.getString("identityHash"),
            db.rows("SELECT identity_hash FROM room_master_table WHERE id=42").single().single())
        assertEquals("ok", db.rows("PRAGMA integrity_check").single().single())
    }

    private fun builder() = Room.databaseBuilder(context, destination, file).addCallback(freshV2)

    private fun checkV2(initialized: Boolean, compare: (SupportSQLiteDatabase) -> Unit) {
        repeat(2) {
            val room = builder().build()
            try {
                val db = room.openHelper.writableDatabase
                identity(db, destination, 2)
                assertEquals(ProposedSettings(1, "Warm", false, initialized, false, 0L),
                    room.proposedDao().settings())
                assertEquals(1, db.rows("SELECT * FROM tracker_settings").size)
                assertEquals(listOf("id", "theme", "showBeadNumbers", "initialized",
                    "legacyImported", "revision"), db.rows("PRAGMA table_info(tracker_settings)").map { it[1] })
                assertTrue(db.rows("SELECT id FROM habits WHERE weeklyGoal IS NOT NULL").isEmpty())
                compare(db)
            } finally {
                room.close()
            }
        }
    }

    @Test fun freshStartsUninitialized() {
        try {
            checkV2(false) { db -> assertTrue(snapshot(db).flatten().isEmpty()) }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test fun activeDuplicatesAndArchive() = exercise(active = true, archive = true)
    @Test fun allArchived() = exercise(active = false, archive = true)
    @Test fun intentionalEmpty() = exercise(active = false, archive = false)
    @Test fun failedUpgradeRollsBackThenRetries() = exercise(true, true, failFirst = true)

    private fun exercise(active: Boolean, archive: Boolean, failFirst: Boolean = false) {
        try {
            val before = old.createDatabase(file, 1).use { db ->
                identity(db, HabitBeadsDatabase::class.java, 1)
                if (active) {
                    db.execSQL("""INSERT INTO habits VALUES
                        (7,'Repeat','Second',-1,1,1,0,1,2),(41,'Repeat','First',-2,1,0,0,3,4)""")
                    db.execSQL("""INSERT INTO habit_entries VALUES
                        (41,'2024-02-29',9,5),(41,'2024-03-01',2,6),(7,'2024-02-29',3,7)""")
                }
                if (archive) db.execSQL("INSERT INTO habits VALUES (81,'Old','',-3,1,2,1,8,9)")
                snapshot(db)
            }
            if (failFirst) {
                val broken = object : Migration(1, 2) {
                    override fun migrate(db: SupportSQLiteDatabase) {
                        proposedMigration.migrate(db)
                        error("injected after settings insert")
                    }
                }
                val attempt = builder().addMigrations(broken).build()
                try {
                    val failure = runCatching { attempt.openHelper.writableDatabase }.exceptionOrNull()
                    assertTrue(generateSequence(failure) { it.cause }.any {
                        it.message == "injected after settings insert"
                    })
                } finally {
                    attempt.close()
                }
                val prior = Room.databaseBuilder(context, HabitBeadsDatabase::class.java, file).build()
                try {
                    val db = prior.openHelper.writableDatabase
                    identity(db, HabitBeadsDatabase::class.java, 1)
                    assertEquals(before, snapshot(db))
                    assertTrue(db.rows("PRAGMA table_info(tracker_settings)").isEmpty())
                    assertFalse(db.rows("PRAGMA table_info(habits)").any { it[1] == "weeklyGoal" })
                } finally {
                    prior.close()
                }
            }
            proposed.runMigrationsAndValidate(file, 2, true, proposedMigration).close()
            checkV2(true) { db ->
                assertEquals(before, snapshot(db))
                val ordered = db.rows("SELECT id FROM habits WHERE isArchived=0 ORDER BY displayOrder,id")
                assertEquals(if (active) listOf("41", "7") else emptyList(), ordered.map { it.single() })
            }
        } finally {
            context.deleteDatabase(file)
        }
    }
}
