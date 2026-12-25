package com.habitbeads.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// androidTest only. No registration on DatabaseProvider or HabitBeadsDatabase.
@Entity(tableName = "habits")
data class ProposedHabit(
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
data class ProposedSettings(
    @PrimaryKey val id: Int,
    val theme: String,
    val showBeadNumbers: Boolean,
    val initialized: Boolean,
    val legacyImported: Boolean,
    val revision: Long
)

@Dao
interface ProposedDao {
    @Query("SELECT * FROM tracker_settings WHERE id = 1")
    fun settings(): ProposedSettings
}

@Database(
    entities = [ProposedHabit::class, HabitEntryEntity::class, ProposedSettings::class],
    version = 2,
    exportSchema = true
)
abstract class ProposedV2Database : RoomDatabase() {
    abstract fun proposedDao(): ProposedDao
}

private fun seedSettings(db: SupportSQLiteDatabase, initialized: Boolean) {
    db.execSQL("""INSERT INTO tracker_settings
        (id,theme,showBeadNumbers,initialized,legacyImported,revision)
        VALUES (1,'Warm',0,?,0,0)""", arrayOf(if (initialized) 1 else 0))
}

internal val freshV2 = object : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) = seedSettings(db, false)
}

internal val proposedMigration = object : Migration(1, 2) {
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
