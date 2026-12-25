package com.habitbeads.app.data.candidate

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.room.withTransaction
import com.habitbeads.app.data.HabitEntryEntity

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// Candidate only. DatabaseProvider remains on v1 until all readers and writers switch.
@Entity(tableName = "habits")
data class CandidateHabit(
    @PrimaryKey(autoGenerate = true) val id: Int,
    val name: String,
    val subtitle: String,
    val colorArgb: Int,
    val target: Int,
    val displayOrder: Int,
    val isArchived: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val weeklyGoal: Int?
)

@Entity(tableName = "tracker_settings")
data class TrackerSettings(
    @PrimaryKey val id: Int,
    val theme: String,
    val showBeadNumbers: Boolean,
    val initialized: Boolean,
    val legacyImported: Boolean,
    val revision: Long
)

@Dao
interface InitializationDao {
    @Query("SELECT * FROM tracker_settings WHERE id = 1")
    suspend fun settings(): TrackerSettings

    @Query("SELECT id FROM habits WHERE isArchived = 0 ORDER BY displayOrder, id")
    suspend fun activeIds(): List<Int>

    @Query("UPDATE habits SET weeklyGoal = :goal WHERE id = :id AND isArchived = 0")
    suspend fun assignGoal(id: Int, goal: Int): Int

    @Query("""UPDATE tracker_settings SET theme = :theme, showBeadNumbers = :numbers,
        legacyImported = 1, revision = revision + 1 WHERE id = 1 AND legacyImported = 0""")
    suspend fun finishImport(theme: String, numbers: Boolean): Int
}

@Database(
    entities = [CandidateHabit::class, HabitEntryEntity::class, TrackerSettings::class],
    version = 2,
    exportSchema = true
)
abstract class CandidateDatabase : RoomDatabase() {
    abstract fun candidateDao(): CandidateDao
    abstract fun entries(): com.habitbeads.app.data.HabitEntryDao
    abstract fun initializationDao(): InitializationDao
}

private fun seedSettings(db: SupportSQLiteDatabase, initialized: Boolean) {
    // Room's generated primary key alone does not restrict the singleton to ID 1.
    db.execSQL("""CREATE TRIGGER settings_insert BEFORE INSERT ON tracker_settings
        WHEN NEW.id != 1 BEGIN SELECT RAISE(ABORT, 'invalid settings id'); END""")
    db.execSQL("""CREATE TRIGGER settings_update BEFORE UPDATE OF id ON tracker_settings
        WHEN NEW.id != 1 BEGIN SELECT RAISE(ABORT, 'invalid settings id'); END""")
    db.execSQL("""INSERT INTO tracker_settings
        (id,theme,showBeadNumbers,initialized,legacyImported,revision)
        VALUES (1,'Warm',0,?,0,0)""", arrayOf(if (initialized) 1 else 0))
}

internal val freshV2 = object : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) = seedSettings(db, false)
}

internal val migration1To2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE habits ADD COLUMN weeklyGoal INTEGER")
        db.execSQL("""CREATE TABLE tracker_settings (
            id INTEGER NOT NULL PRIMARY KEY,
            theme TEXT NOT NULL,
            showBeadNumbers INTEGER NOT NULL,
            initialized INTEGER NOT NULL,
            legacyImported INTEGER NOT NULL,
            revision INTEGER NOT NULL)""")
        seedSettings(db, true)
    }
}

private inline fun <T> typedPreference(fallback: T, read: () -> T): T =
    try { read() } catch (_: ClassCastException) { fallback }

// Only these getters are allowed. Never enumerate, edit or clear the legacy file.
internal suspend fun CandidateDatabase.importOnce(
    legacy: SharedPreferences,
    beforeCommit: () -> Unit = {}
): Boolean = withTransaction {
    val dao = initializationDao()
    if (dao.settings().legacyImported) return@withTransaction false

    val theme = typedPreference<String?>(null) { legacy.getString("theme_choice", null) }
        ?.takeIf { it in setOf("Warm", "Ocean", "Forest", "Grape") } ?: "Warm"
    val numbers = typedPreference(false) { legacy.getBoolean("show_bead_numbers", false) }
    for (id in dao.activeIds()) {
        val goal = typedPreference(0) { legacy.getInt("weekly_goal_$id", 0) }
        if (goal in 1..7) check(dao.assignGoal(id, goal) == 1)
    }
    check(dao.finishImport(theme, numbers) == 1)
    beforeCommit()
    true
}

// The caller must quiesce old writers before opening. Do not publish the handle until
// import commits. CandidateRepository handles first-launch seeding before publication.
internal suspend fun openCandidate(
    context: Context,
    name: String,
    legacy: SharedPreferences
): CandidateDatabase {
    val db = Room.databaseBuilder(context.applicationContext, CandidateDatabase::class.java, name)
        .addMigrations(migration1To2)
        .addCallback(freshV2)
        .build()
    try {
        db.importOnce(legacy)
        return db
    } catch (failure: Throwable) {
        db.close()
        throw failure
    }
}
