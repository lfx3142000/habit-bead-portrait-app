package com.habitbeads.app.data.candidate

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.backup.*
import com.habitbeads.app.data.TrackerOwner
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ActivationTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val sandbox = args.getString("activationSandbox")?.let { UUID.fromString(it) }
    private val name = "activation-" + (sandbox ?: UUID.randomUUID())
    private val prefs = app.getSharedPreferences(name, 0)
    private val root = File(app.noBackupFilesDir, name)
    private val isolated = object : ContextWrapper(app) {
        override fun getNoBackupFilesDir() = root.apply { mkdirs() }
        override fun getSharedPreferences(key: String, mode: Int) = prefs.also {
            check(key == "habit_beads_preferences")
        }
    }
    private val file = File(root, "activation-v1/selection.db")
    private val date = "2024-02-29"
    private val color = standardColors.first()
    private val original = File(root, "expected")
    private val paid get() = prefs.getBoolean("premium_unlocked", false)
    private fun input(count: Int = 2) = BackupCodec.encode(BackupV1(
        "2026-05-01T00:00:00Z",
        List(count) { BackupHabit(33 + it, "Same", "note $it", "#%08x".format(color), 1, it % 7 + 1) },
        if (count == 0) emptyList() else listOf(BackupEntry(33, date, 3)),
        BackupPreferences("Ocean", true))).inputStream()

    private suspend fun legacy() = CandidateRepository.open(isolated, name, prefs)
    private suspend fun open() = RecoveryOwner.open(isolated, name)
    private suspend fun bootstrap(pro: Boolean = false, archived: Boolean = false) {
        check(prefs.edit().putBoolean("premium_unlocked", pro).putInt("weekly_goal_1", 7).commit())
        val db = openCandidate(isolated, name, prefs)
        try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                sql.execSQL("UPDATE tracker_settings SET initialized=1,revision=19,theme='Forest'")
                sql.execSQL("INSERT INTO habits VALUES(1,'Old','kept',$color,1,0,0,1,2,5)")
                sql.execSQL("INSERT INTO habits VALUES(7,'Old','hidden',$color,1,1,1,3,4,NULL)")
                sql.execSQL("INSERT INTO habit_entries VALUES(7,'2023-01-01',8,12)")
                sql.execSQL("INSERT INTO habit_entries VALUES(1,'2023-01-02',0,13)")
                sql.execSQL("UPDATE sqlite_sequence SET seq=105 WHERE name='habits'")
                if (archived) sql.execSQL("UPDATE habits SET isArchived=1,weeklyGoal=NULL")
            }
        } finally { db.close() }
        val repo = legacy()
        val owner = TrackerOwner(isolated) { repo }
        val session = repo.binding
        if (!archived) {
            val old = owner.safetyBytes()
            val write = owner.submit(session) { adjust(1, date, 1) }
            write.join()
            check(runCatching { owner.adopt(session, old, pro) }.isFailure)
            check(session.active)
        }
        val image = owner.safetyBytes()
        original.writeBytes(image)
        owner.adopt(session, image, pro)
        check(!session.active && owner.view.value == null)
        owner.submit(session) { resetToDefaults() }.join()
        check(runCatching { legacy() }.isFailure)
    }

    private fun fixture(block: suspend () -> Unit) = runBlocking {
        try { block() } finally {
            root.deleteRecursively()
            app.deleteDatabase(name)
            app.deleteSharedPreferences(name)
        }
    }

    @Test fun preservedAcrossUndoAndRedo() = fixture {
        bootstrap()
        val before = prefs.all
        val owner = open()
        val initial = owner.binding
        val proposal = owner.prepareImport(initial) { input() }
        owner.confirm(initial, proposal)
        val imported = owner.binding
        assertFalse(initial.active)
        assertTrue(runCatching { owner.adjust(initial, 1, date, 1) }.isFailure)
        assertTrue(runCatching { owner.confirm(imported, proposal) }.isFailure)
        val row = SafetyCodec.decode(owner.image(imported), false)
        assertEquals(listOf(1,2), row.habits.map { it.weeklyGoal })
        assertEquals(listOf("note 0","note 1"), row.habits.map { it.subtitle })
        assertEquals(TrackerSettings(1,"Ocean",true,true,true,1), row.settings)
        coroutineScope { List(3) { async { owner.adjust(imported,1,date,1) } }.awaitAll() }
        val edited = owner.image(imported)
        assertEquals(6, SafetyCodec.decode(edited,false).entries.single().count)
        owner.confirm(imported, owner.prepareUndo(imported))
        assertArrayEquals(original.readBytes(), owner.image(owner.binding))
        assertNotEquals(initial.identity.generation, owner.binding.identity.generation)
        val last = owner.binding
        owner.close()
        val again = open()
        assertTrue(runCatching { again.image(last) }.isFailure)
        again.confirm(again.binding, again.prepareUndo(again.binding))
        assertArrayEquals(edited, again.image(again.binding))
        assertEquals(4L, again.binding.identity.epoch)
        again.close()
        assertEquals(before, prefs.all)
    }

    @Test fun noStaleSelectionOrReplayedConsent() = fixture {
        bootstrap()
        val owner = open()
        val session = owner.binding
        suspend fun stage() = owner.prepareImport(session) { input() }
        check(runCatching { owner.prepareImport(session) { input(6) } }.isFailure)
        check(runCatching { owner.prepareImport(session) { "bad".byteInputStream() } }.isFailure)
        val cancelled = stage()
        owner.cancel(cancelled)
        check(runCatching { owner.confirm(session,cancelled) }.isFailure)
        val superseded = stage()
        val token = stage()
        check(runCatching { owner.confirm(session,superseded) }.isFailure)
        check(prefs.edit().putBoolean("premium_unlocked",true).commit())
        check(runCatching { owner.confirm(session,token) }.isFailure)
        check(prefs.edit().putBoolean("premium_unlocked",false).commit())
        check(runCatching { owner.confirm(session,token) }.isFailure)
        assertArrayEquals(original.readBytes(), owner.image(session))
        val stale = stage()
        owner.adjust(session,1,date,1)
        check(runCatching { owner.confirm(session,stale) }.isFailure)
        val abandoned = stage()
        owner.close()
        val reopened = open()
        check(runCatching { reopened.confirm(reopened.binding,abandoned) }.isFailure)
        assertEquals(1L, reopened.binding.identity.epoch)
        reopened.close()
    }

    @Test fun archivedEmptyAndPro() = fixture {
        bootstrap(true,true)
        val owner = open()
        owner.confirm(owner.binding,owner.prepareImport(owner.binding) { input(0) })
        owner.close()
        val again = open()
        assertTrue(SafetyCodec.decode(again.image(again.binding), true).habits.isEmpty())
        again.confirm(again.binding,again.prepareUndo(again.binding))
        assertArrayEquals(original.readBytes(), again.image(again.binding))
        again.confirm(again.binding,again.prepareImport(again.binding) { input(6) })
        again.close()
        check(prefs.edit().putBoolean("premium_unlocked",false).commit())
        check(runCatching { open() }.isFailure)
        check(prefs.edit().putBoolean("premium_unlocked",true).commit())
        val restored = open()
        assertEquals(6,SafetyCodec.decode(restored.image(restored.binding), true).habits.size)
        restored.close()
    }

    private fun sql(statement: String) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(statement) }
    }

    @Test fun abortAndCorruptionFailClosed() = fixture {
        bootstrap()
        val owner = open()
        val token = owner.prepareImport(owner.binding) { input() }
        sql("CREATE TRIGGER refuse AFTER UPDATE ON head BEGIN SELECT RAISE(ABORT,'injected'); END")
        check(runCatching { owner.confirm(owner.binding,token) }.isFailure)
        assertFalse(owner.binding.active)
        sql("DROP TRIGGER refuse")
        val reopened = open()
        assertArrayEquals(original.readBytes(),reopened.image(reopened.binding))
        reopened.confirm(reopened.binding,reopened.prepareImport(reopened.binding) { input() })
        reopened.close()
        check(runCatching { sql("DELETE FROM parts WHERE epoch=1") }.isFailure)
        sql("UPDATE parts SET data=zeroblob(42) WHERE epoch=2")
        check(runCatching { open() }.isFailure)
        check(file.renameTo(File(root,"damaged")))
        check(runCatching { open() }.isFailure)
        check(runCatching { legacy() }.isFailure)
        check(!file.exists())
    }

    @Test fun warmLedgerRechecksAccessAndBytes() = fixture {
        bootstrap(true)
        val owner = open()
        owner.confirm(owner.binding,owner.prepareImport(owner.binding) { input(6) })
        val session = owner.binding
        val bytes = owner.image(session)
        val copy = bytes.copyOf()
        bytes.fill(0)
        assertArrayEquals(copy,owner.image(session))
        check(prefs.edit().putBoolean("premium_unlocked",false).commit())
        check(runCatching { owner.image(session) }.isFailure)
        check(prefs.edit().putBoolean("premium_unlocked",true).commit())
        assertArrayEquals(copy,owner.image(session))
        sql("UPDATE parts SET data=zeroblob(length(data)) WHERE epoch=2")
        check(runCatching { owner.image(session) }.isFailure)
        check(runCatching { owner.adjust(session,1,date,1) }.isFailure)
        owner.close()
    }

    @Test fun processProbe() = runBlocking {
        if (sandbox == null) return@runBlocking
        val phase = checkNotNull(args.getString("phase"))
        if (args.getString("mode") == "pause") {
            bootstrap()
            val owner = open()
            File(root,"arm").writeText(phase)
            val token = owner.prepareImport(owner.binding) { input() }
            owner.confirm(owner.binding,token)
            owner.adjust(owner.binding,1,date,1)
            owner.confirm(owner.binding,owner.prepareUndo(owner.binding))
            error("unreached barrier")
        }
        val owner = open()
        val epoch = owner.binding.identity.epoch
        val expected = when (phase) {
            "stage","switch_tx" -> 1L
            "undo_done" -> 3L
            else -> 2L
        }
        check(epoch == expected)
        val active = owner.image(owner.binding)
        if (epoch == 2L) {
            val copy = SafetyCodec.decode(active,false)
            check(copy.entries.single().count == if (phase in listOf("edit_done","undo_tx")) 4 else 3)
            check(copy.habits.map { it.weeklyGoal } == listOf(1,2))
        } else assertArrayEquals(original.readBytes(), active)
        check(prefs.all == mapOf("premium_unlocked" to false, "weekly_goal_1" to 7))
        owner.close()
        // Independently read durable rows, including the inactive original and edited import.
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT epoch,data FROM parts ORDER BY epoch,n",null).use {
                check(it.count.toLong() == epoch && it.moveToFirst())
                assertArrayEquals(original.readBytes(),it.getBlob(1))
                if (epoch == 3L) {
                    check(it.moveToNext())
                    check(SafetyCodec.decode(it.getBlob(1),false).entries.single().count == 4)
                }
            }
        }
        inst.sendStatus(2,android.os.Bundle().apply {
            putString("proof","$phase epoch=$epoch pid=${android.os.Process.myPid()}")
        })
    }
}
