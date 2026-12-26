package com.habitbeads.app.data.candidate

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.backup.*
import com.habitbeads.app.data.HabitEntryEntity
import com.habitbeads.app.defaultHabits
import androidx.compose.ui.graphics.toArgb
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

// Synthetic only. Never opens the app tracker, imports legacy preferences or seeds defaults.
class GenerationProofTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val sandbox = args.getString("sandbox")?.let { UUID.fromString(it) }
    private val prefix = "proof-" + (sandbox ?: UUID.randomUUID())
    private val phase = args.getString("phase")
    private fun barrier(point: String) {
        if (sandbox == null || args.getString("mode") != "pause" || phase != point) return
        java.io.File(context.filesDir, prefix).writeText("$point ${android.os.Process.myPid()}")
        Thread.sleep(90000)
        error("host did not terminate process")
    }
    private val prefs = context.getSharedPreferences(prefix, 0)
    private val paid get() = prefs.getBoolean("premium_unlocked", false)
    private val shade = defaultHabits().first().color.toArgb()
    private val files = listOf("original", "stage", "edited", "catalog", "limited")
    private fun name(slot: String): String {
        require(slot in files)
        return "$prefix-$slot.db"
    }

    private fun room(slot: String) =
        Room.databaseBuilder(context, CandidateDatabase::class.java, name(slot)).build()

    private suspend fun capture(slot: String): ByteArray {
        check(context.getDatabasePath(name(slot)).isFile)
        val db = room(slot)
        try {
            val copy = db.withTransaction { db.openHelper.readableDatabase.captureSafety() }
            return SafetyCodec.encode(copy, paid)
        } finally { db.close() }
    }

    private suspend fun stage(slot: String, image: SafetyCopy, budget: Long = Long.MAX_VALUE,
                              interrupt: Boolean = false): ByteArray {
        val expected = SafetyCodec.encode(image, paid)
        check(budget >= expected.size * 4L)
        val copy = SafetyCodec.decode(expected, paid)
        check(!context.getDatabasePath(name(slot)).exists())
        val db = room(slot)
        try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                for (h in copy.habits) sql.execSQL("INSERT INTO habits VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(h.id,h.name,h.subtitle,h.colorArgb,h.target,h.displayOrder,
                        if (h.isArchived) 1 else 0,h.createdAt,h.updatedAt,h.weeklyGoal))
                for (e in copy.entries) {
                    sql.execSQL("INSERT INTO habit_entries VALUES(?,?,?,?)",
                    arrayOf<Any>(e.habitId,e.dateKey,e.count,e.updatedAt))
                }
                if (slot == "stage") barrier("stage_tx")
                if (interrupt) error("injected staging failure")
                val s = copy.settings
                sql.execSQL("INSERT INTO tracker_settings VALUES(?,?,?,?,?,?)",
                    arrayOf<Any>(s.id,s.theme,if (s.showBeadNumbers) 1 else 0,
                        if (s.initialized) 1 else 0,if (s.legacyImported) 1 else 0,s.revision))
                sql.execSQL("DELETE FROM sqlite_sequence WHERE name='habits'")
                copy.sequence?.let { sql.execSQL("INSERT INTO sqlite_sequence VALUES('habits',?)", arrayOf<Any>(it)) }
            }
        } finally { db.close() }
        if (slot == "stage") barrier("stage_closed")
        check(expected.contentEquals(capture(slot)))
        if (slot == "stage") barrier("verified")
        return expected
    }

    private fun incoming(size: Int): SafetyCopy {
        val rows = (1..size).map {
            BackupHabit(it * 17, "Twin", "Note $it", "#%08X".format(shade), 1, 3)
        }
        val history = rows.reversed().map { BackupEntry(it.ref, "2024-02-29", 5) }
        val bytes = BackupCodec.encode(BackupV1("2026-01-01T00:00:00Z",rows,history,
            BackupPreferences("Grape",true)))
        val source = BackupCodec.decode(bytes.inputStream())
        val ids = source.habits.mapIndexed { i,h -> h.ref to (i+1) }.toMap()
        val habits = source.habits.mapIndexed { i,h ->
            CandidateHabit(ids.getValue(h.ref),h.name,h.subtitle,h.colorArgb.drop(1).toLong(16).toInt(),
                h.target,i,false,500,500,h.weeklyGoal)
        }
        val entries = source.entries.map {
            HabitEntryEntity(ids.getValue(it.habitRef),it.date,it.count,500)
        }.sortedWith(compareBy({ it.habitId }, { it.dateKey }))
        val copy = SafetyCopy(TrackerSettings(1,source.preferences.theme,
            source.preferences.showBeadNumbers,true,true,1),size,habits,entries)
        val exported = CandidateState(habits,entries,copy.settings).toBackup()
        check(BackupCodec.encode(exported.copy(exportedAt=source.exportedAt)).contentEquals(bytes))
        return copy
    }

    private data class Head(val slot: String, val epoch: Long)
    private fun catalog() = SQLiteDatabase.openDatabase(context.getDatabasePath(name("catalog")).path,
        null, SQLiteDatabase.OPEN_READWRITE)

    private fun head(): Head = catalog().use { db ->
        db.rawQuery("SELECT slot,epoch FROM head WHERE id=1",null).use {
            check(it.moveToFirst())
            check(it.count == 1)
            Head(it.getString(0),it.getLong(1))
        }
    }

    private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    private fun register(slot: String, bytes: ByteArray) {
        catalog().use { db ->
            db.beginTransaction()
            try {
                db.execSQL("INSERT INTO images VALUES(?,?)",arrayOf<Any>(slot,digest(bytes)))
                if (slot == "stage") barrier("seal_tx")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        if (slot == "stage") barrier("sealed")
    }

    private suspend fun verified(slot: String): ByteArray {
        val bytes = capture(slot)
        catalog().use { db ->
            db.rawQuery("SELECT hash FROM images WHERE slot=?",arrayOf(slot)).use {
                check(it.moveToFirst() && it.getBlob(0).contentEquals(digest(bytes)))
            }
        }
        return bytes
    }

    private class Review(val slot: String, val epoch: Long, val revision: Long, val access: Boolean)
    private suspend fun review(): Review {
        val h = head()
        return Review(h.slot,h.epoch,SafetyCodec.decode(verified(h.slot),paid).settings.revision,paid)
    }

    // Single test writer. All image reads and closes finish before the catalog transaction.
    private suspend fun activate(r: Review, target: String, confirm: Boolean, fail: Boolean = false) {
        check(confirm && r.slot != target && r.access == paid && r.epoch < Long.MAX_VALUE)
        check(SafetyCodec.decode(verified(r.slot),paid).settings.revision == r.revision)
        verified(target)
        catalog().use { db ->
            db.beginTransaction()
            try {
                check(r.access == paid)
                db.compileStatement("UPDATE head SET slot=?,epoch=epoch+1 WHERE id=1 AND slot=? AND epoch=?").use {
                    it.bindString(1,target)
                    it.bindString(2,r.slot)
                    it.bindLong(3,r.epoch)
                    check(it.executeUpdateDelete() == 1)
                }
                db.execSQL("INSERT INTO events SELECT epoch,slot FROM head")
                barrier(target + "_switch")
                if (fail) error("injected before commit")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    private fun fixture(pro: Boolean, archived: Boolean, empty: Boolean = false,
                        block: suspend (ByteArray) -> Unit) = runBlocking {
        try {
            prefs.edit().putBoolean("premium_unlocked",pro).putString("other","sentinel").commit()
            val flags = prefs.all.toMap()
            val rows = if (empty) emptyList() else listOf(
                CandidateHabit(7,"Same","B",shade,1,1,archived,11,12,5),
                CandidateHabit(41,"Same","A",if (pro) -1234567 else shade,1,0,true,13,14,null))
            val entries = if (empty) emptyList() else listOf(
                HabitEntryEntity(7,"2022-01-01",0,15),HabitEntryEntity(41,"2023-01-01",8,16))
            val original = stage("original", SafetyCopy(
                TrackerSettings(1,"Warm",false,true,true,72),103,rows,entries))
            context.openOrCreateDatabase(name("catalog"),0,null).use {
                it.execSQL("CREATE TABLE images(slot TEXT PRIMARY KEY,hash BLOB NOT NULL)")
                it.execSQL("CREATE TABLE head(id INTEGER PRIMARY KEY,slot TEXT NOT NULL,epoch INTEGER NOT NULL)")
                it.execSQL("INSERT INTO head VALUES(1,'original',1)")
                it.execSQL("CREATE TABLE events(epoch INTEGER PRIMARY KEY,slot TEXT NOT NULL)")
                it.execSQL("INSERT INTO events SELECT epoch,slot FROM head")
                for (table in listOf("images","events")) {
                    for (op in listOf("UPDATE","DELETE")) {
                        it.execSQL("CREATE TRIGGER protect_${table}_$op BEFORE $op ON $table BEGIN SELECT RAISE(ABORT,'sealed'); END")
                    }
                }
            }
            register("original",original)
            block(original)
            assertArrayEquals(original,verified("original"))
            assertEquals(flags,prefs.all)
        } finally {
            // Dispose only this test's UUID sandbox after all retention assertions.
            files.forEach { context.deleteDatabase(name(it)) }
            context.deleteSharedPreferences(prefix)
        }
    }

    private suspend fun exercise(original: ByteArray, size: Int) {
        val first = review()
        val staged = stage("stage",incoming(size))
        register("stage",staged)
        assertArrayEquals(original,verified(head().slot))
        assertTrue(runCatching { activate(first,"stage",false) }.isFailure)
        assertTrue(runCatching { activate(first,"stage",true,true) }.isFailure)
        assertEquals(Head("original",1),head())
        activate(first,"stage",true)
        assertEquals(Head("stage",2),head())
        assertArrayEquals(staged,verified(head().slot))
        assertArrayEquals(original,verified("original"))
        val undo = review()
        assertTrue(runCatching { activate(undo,"original",true,true) }.isFailure)
        assertEquals(Head("stage",2),head())
        activate(undo,"original",true)
        assertEquals(Head("original",3),head())
        assertTrue(runCatching { activate(first,"stage",true) }.isFailure)
        assertArrayEquals(original,verified(head().slot))
        assertArrayEquals(staged,verified("stage"))
    }

    @Test fun freeToEmpty() = fixture(false,false) { exercise(it,0) }
    @Test fun emptyToFree() = fixture(false,false,true) { exercise(it,5) }
    @Test fun archivedToPremium() = fixture(true,true) { exercise(it,6) }
    @Test fun blockedStage() = fixture(false,false) {
        assertTrue(runCatching { stage("stage",incoming(6)) }.isFailure)
        assertTrue(runCatching { stage("stage",incoming(2),0) }.isFailure)
        assertTrue(runCatching { stage("stage",incoming(2),interrupt=true) }.isFailure)
        assertTrue(runCatching { activate(review(),"stage",true) }.isFailure)
        assertEquals(Head("original",1),head())
    }
    @Test fun staleAccessAndRevision() = fixture(true,false) {
        val old = review()
        register("stage",stage("stage",incoming(6)))
        prefs.edit().putBoolean("premium_unlocked",false).commit()
        assertTrue(runCatching { activate(old,"stage",true) }.isFailure)
        prefs.edit().putBoolean("premium_unlocked",true).commit()
        assertTrue(runCatching { activate(Review(old.slot,old.epoch,71,true),"stage",true) }.isFailure)
        val db = room("stage")
        try {
            db.withTransaction { db.openHelper.writableDatabase.execSQL("UPDATE tracker_settings SET revision=3") }
        } finally { db.close() }
        assertTrue(runCatching { activate(old,"stage",true) }.isFailure)
        assertEquals(Head("original",1),head())
    }

    private fun edited(): SafetyCopy {
        val source = incoming(6)
        return SafetyCopy(source.settings.copy(revision=2),source.sequence,
            source.habits.map { if (it.id == 1) it.copy(subtitle="Retained",updatedAt=701) else it },
            source.entries.map { if (it.habitId == 1) it.copy(count=8,updatedAt=702) else it })
    }

    private fun journal() = catalog().use { db ->
        db.rawQuery("PRAGMA integrity_check",null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
        db.rawQuery("SELECT slot,epoch FROM events ORDER BY epoch",null).use { c ->
            val list = mutableListOf<Head>()
            while (c.moveToNext()) list.add(Head(c.getString(0),c.getLong(1)))
            list
        }
    }

    @Test fun retainedEditsAndSealProtection() = fixture(true,true) {
        val token = review()
        register("stage",stage("stage",incoming(6)))
        activate(token,"stage",true)
        val changed = stage("edited",edited())
        register("edited",changed)
        activate(review(),"edited",true)
        activate(review(),"original",true)
        assertTrue(runCatching { activate(token,"stage",true) }.isFailure)
        assertTrue(runCatching { stage("original",incoming(1)) }.isFailure)
        catalog().use { db ->
            assertTrue(runCatching { db.execSQL("DELETE FROM images") }.isFailure)
            assertTrue(runCatching { db.execSQL("UPDATE events SET epoch=30") }.isFailure)
        }
        assertEquals(4,journal().size)
        assertArrayEquals(changed,verified("edited"))
        assertArrayEquals(it,verified("original"))
    }

    @Test fun boundedSqliteFull() = fixture(false,false) {
        val old = head()
        context.openOrCreateDatabase(name("limited"),0,null).use { db ->
            db.execSQL("CREATE TABLE scratch(data BLOB)")
            val pages = db.rawQuery("PRAGMA page_count",null).use { c -> c.moveToFirst(); c.getLong(0) }
            check(db.setMaximumSize(pages * db.pageSize) == pages * db.pageSize)
            val failure = runCatching {
                db.execSQL("INSERT INTO scratch VALUES(zeroblob(65536))")
            }.exceptionOrNull()
            assertTrue(failure is android.database.sqlite.SQLiteFullException)
        }
        assertEquals(listOf(old),journal())
        assertEquals(old,head())
        assertArrayEquals(it,verified(old.slot))
    }

    // A separate adb instrumentation invocation opens the same UUID fixture after death.
    @Test fun processProbe() = runBlocking {
        if (sandbox == null) return@runBlocking
        val empty = phase == "empty_selected"
        val size = if (empty) 0 else 6
        if (args.getString("mode") == "pause") {
            fixture(!empty,true) {
                val first = review()
                barrier("before_stage")
                register("stage",stage("stage",incoming(size)))
                activate(first,"stage",true)
                barrier(if (empty) "empty_selected" else "selected")
                verified(head().slot)
                barrier("reopened")
                register("edited",stage("edited",edited()))
                activate(review(),"edited",true)
                barrier("edited_selected")
                activate(review(),"original",true)
                barrier("undone")
                error("unknown pause")
            }
        } else {
            check(args.getString("mode") == "inspect")
            val epoch = when (phase) {
                "before_stage","stage_tx","stage_closed","verified","seal_tx","sealed","stage_switch" -> 1
                "selected","empty_selected","reopened","edited_switch" -> 2
                "edited_selected","original_switch" -> 3
                "undone" -> 4
                else -> error("unknown phase")
            }
            val expected = listOf("original","stage","edited","original").take(epoch)
                .mapIndexed { i,slot -> Head(slot,i+1L) }
            assertEquals(expected,journal())
            assertEquals(expected.last(),head())
            assertEquals(mapOf("premium_unlocked" to !empty,"other" to "sentinel"),prefs.all)
            val original = SafetyCodec.decode(verified("original"),paid)
            assertEquals(103,original.sequence)
            assertEquals(72L,original.settings.revision)
            assertEquals(listOf(7,41),original.habits.map { it.id })
            assertTrue(original.habits.all { it.isArchived })
            assertEquals(listOf(0,8),original.entries.map { it.count })
            val sealed = phase !in setOf("before_stage","stage_tx","stage_closed","verified","seal_tx")
            val slots = mutableSetOf("original")
            if (sealed) {
                slots.add("stage")
                assertArrayEquals(SafetyCodec.encode(incoming(size),paid),verified("stage"))
            }
            if (epoch >= 3 || phase == "edited_switch") {
                slots.add("edited")
                assertArrayEquals(SafetyCodec.encode(edited(),paid),verified("edited"))
            }
            catalog().use { db ->
                db.rawQuery("SELECT slot FROM images",null).use { c ->
                    val actual = mutableSetOf<String>()
                    while(c.moveToNext()) actual.add(c.getString(0))
                    assertEquals(slots,actual)
                }
            }
            verified(head().slot)
            assertEquals(expected,journal())
            InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply {
                putString("proof","$phase epoch=$epoch pid=${android.os.Process.myPid()}")
            })
        }
        Unit
    }
}
