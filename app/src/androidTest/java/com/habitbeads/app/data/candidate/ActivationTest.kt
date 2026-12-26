package com.habitbeads.app.data.candidate

import android.content.ContextWrapper
import androidx.compose.ui.graphics.toArgb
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
        sql("DROP TRIGGER protect_parts_UPDATE")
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
        sql("DROP TRIGGER protect_parts_UPDATE")
        sql("UPDATE parts SET data=zeroblob(length(data)) WHERE epoch=2")
        check(runCatching { owner.image(session) }.isFailure)
        check(runCatching { owner.adjust(session,1,date,1) }.isFailure)
        owner.close()
    }

    @Test fun differentialBeadsAndRetainedHistory() = fixture {
        bootstrap()
        val owner = open()
        val session = owner.binding
        val reference = object : ContextWrapper(isolated) {
            override fun getNoBackupFilesDir() = File(root,"reference").apply { mkdirs() }
        }
        val lease = WorkingLease.acquire(reference,name)
        var image = original.readBytes()
        var writes = 0
        try {
            suspend fun step(id: Int, day: String, delta: Int) {
                val repo = runCatching { CandidateRepository.adjustedClone(reference,lease,image,false,id,day,delta) }
                val start = System.currentTimeMillis()
                val managed = runCatching { owner.adjust(session,id,day,delta) }
                val end = System.currentTimeMillis()
                check(repo.isSuccess == managed.isSuccess)
                val fresh = owner.image(session)
                if (repo.isFailure || repo.getOrNull() == null) {
                    check(managed.getOrNull() != true)
                    assertArrayEquals(image,fresh)
                    return
                }
                check(managed.getOrThrow())
                val expected = SafetyCodec.decode(checkNotNull(repo.getOrThrow()),false)
                val actual = SafetyCodec.decode(fresh,false)
                val entries = expected.entries.map { entry ->
                    if (entry.habitId == id && entry.dateKey == day) {
                        val updated = actual.entries.single { it.habitId == id && it.dateKey == day }
                        check(updated.updatedAt in start..end)
                        entry.copy(updatedAt=updated.updatedAt)
                    } else entry
                }
                assertArrayEquals(SafetyCodec.encode(SafetyCopy(expected.settings,expected.sequence,
                    expected.habits,entries),false), fresh)
                image = fresh
                writes++
            }
            step(1,"2023-01-02",-1) // persisted zero remains present
            step(1,"2023-01-02",1)
            step(1,"2023-01-02",-1)
            step(1,date,-1)
            step(1,date,-1)
            repeat(10) { step(1,date,1) }
            step(1,"2000-02-29",1)
            step(1,"1900-02-29",1)
            step(7,date,1)
            step(999,date,1)
            step(1,date,2)
            check(writes == 13)
        } finally { lease.release() }
        owner.close()
        val again = open()
        assertArrayEquals(image,again.image(again.binding))
        again.close()
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT data FROM parts",null).use {
                check(it.count == 1 && it.moveToFirst())
                assertArrayEquals(original.readBytes(),it.getBlob(0))
            }
            db.rawQuery("SELECT count(*) FROM bead_changes",null).use {
                check(it.moveToFirst() && it.getInt(0) == writes)
            }
        }
    }

    @Test fun rejectsDamagedLogAndStaleHead() = fixture {
        bootstrap()
        val owner = open()
        val session = owner.binding
        val stale = owner.prepareImport(session) { input() }
        repeat(3) { check(owner.adjust(session,1,date,1)) }
        check(runCatching { owner.confirm(session,stale) }.isFailure)
        val expected = owner.image(session)
        owner.close()
        check(runCatching { sql("DELETE FROM bead_changes") }.isFailure)
        check(runCatching { sql("UPDATE bead_changes SET was=1") }.isFailure)
        check(runCatching { sql("INSERT INTO bead_changes SELECT * FROM bead_changes") }.isFailure)
        val pristine = file.readBytes()
        for (statement in listOf(
            "DELETE FROM bead_changes WHERE revision=22",
            "DELETE FROM bead_changes WHERE revision=23",
            "UPDATE bead_changes SET revision=99 WHERE revision=23",
            "UPDATE bead_changes SET uuid='foreign' WHERE revision=21",
            "UPDATE bead_changes SET epoch=3 WHERE revision=21",
            "UPDATE bead_changes SET prior='stale' WHERE revision=22",
            "UPDATE bead_changes SET was=0 WHERE revision=21",
            "UPDATE bead_changes SET habit=7 WHERE revision=23",
            "UPDATE bead_changes SET day='2025-02-29' WHERE revision=21",
            "UPDATE bead_changes SET changedAt=changedAt+1 WHERE revision=22",
            "UPDATE bead_changes SET afterCount=9 WHERE revision=22",
            "UPDATE bead_changes SET stamp='other' WHERE revision=23",
            "UPDATE head SET stamp=(SELECT stamp FROM generations)"
        )) {
            // Bypass SQL protections only in a closed throwaway fixture.
            sql("DROP TRIGGER protect_bead_changes_UPDATE")
            sql("DROP TRIGGER protect_bead_changes_DELETE")
            sql(statement)
            val result = runCatching { open() }
            result.getOrNull()?.close()
            check(result.isFailure) { statement }
            file.writeBytes(pristine)
        }
        val restored = open()
        assertArrayEquals(expected,restored.image(restored.binding))
        restored.close()
    }

    @Test fun ambiguousCommitRetiresWithoutReplay() = fixture {
        bootstrap()
        val owner = open()
        val session = owner.binding
        sql("CREATE TRIGGER abort_bead AFTER UPDATE ON head BEGIN SELECT RAISE(ABORT,'stop'); END")
        check(runCatching { owner.adjust(session,1,date,1) }.isFailure)
        check(!session.active)
        sql("DROP TRIGGER abort_bead")
        val reopened = open()
        assertArrayEquals(original.readBytes(),reopened.image(reopened.binding))
        check(runCatching { reopened.adjust(session,1,date,1) }.isFailure)
        check(reopened.adjust(reopened.binding,1,date,1))
        val saved = reopened.image(reopened.binding)
        reopened.close()
        val again = open()
        assertArrayEquals(saved,again.image(again.binding))
        again.close()
    }

    @Test fun headCompareRejectsReplayedAndCancelledAppend() = fixture {
        bootstrap()
        val lease = WorkingLease.acquire(isolated,name)
        try {
            val ledger = ActivationLedger(isolated,lease)
            val old = ledger.selected(false).current
            val next = checkNotNull(old.adjust(1,date,1))
            var checks = 0
            check(runCatching {
                ledger.commit(old,next,false) {
                    if (++checks == 2) throw CancellationException("cancel before commit")
                }
            }.isFailure)
            check(checks == 2)
            assertArrayEquals(original.readBytes(),ledger.selected(false).current.bytes)
            ledger.commit(old,next,false) {}
            check(runCatching { ledger.commit(old,next,false) {} }.isFailure)
            check(runCatching { ledger.commit(next,next,false) {} }.isFailure)
            assertArrayEquals(next.bytes,ledger.selected(false).current.bytes)
        } finally { lease.release() }
    }

    @Test fun missingCommittedSelectionNeverOffersOriginal() = fixture {
        bootstrap()
        val owner = open()
        check((RecoveryEntry.review(isolated,name) as RecoveryEntry.Blocked).reason == RecoveryEntry.Reason.BUSY)
        check(owner.adjust(owner.binding,1,date,1))
        val saved = owner.image(owner.binding)
        owner.close()
        val held = File(root,"preserved")
        check(file.renameTo(held))
        check((RecoveryEntry.review(isolated,name) as RecoveryEntry.Blocked).reason == RecoveryEntry.Reason.UNKNOWN)
        check(!file.exists() && held.isFile)
        check(held.renameTo(file))
        val ready = RecoveryEntry.review(isolated,name) as RecoveryEntry.Ready
        assertArrayEquals(saved,ready.owner.image(ready.owner.binding))
        ready.owner.close()
    }

    @Test fun pendingReviewRejectsChangedOriginalAndAccess() = fixture {
        val repo = legacy()
        val key = Generation(repo.binding.identity,repo.safetyBytes(),false).key
        repo.close()
        val marker = File(root,"activation-required")
        check(marker.createNewFile())
        marker.appendText(key)
        val offer = RecoveryEntry.review(isolated,name) as RecoveryEntry.Offer
        check(prefs.edit().putBoolean("premium_unlocked",true).commit())
        check(runCatching { offer.confirm() }.isFailure)
        check(prefs.edit().putBoolean("premium_unlocked",false).commit())
        check(runCatching { offer.confirm() }.isFailure)
        val other = RecoveryEntry.review(isolated,name) as RecoveryEntry.Offer
        SQLiteDatabase.openDatabase(app.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE habits SET subtitle='changed' WHERE id=1")
        }
        check(runCatching { other.confirm() }.isFailure)
        check((RecoveryEntry.review(isolated,name) as RecoveryEntry.Blocked).reason == RecoveryEntry.Reason.UNKNOWN)
        check(!file.exists() && marker.readText() == key)
    }

    @Test fun cancelFirstDialogAndSwitchBack() = fixture {
        bootstrap()
        val owner = open()
        val first = owner.binding
        val scenario = androidx.test.core.app.ActivityScenario.launch(com.habitbeads.app.MainActivity::class.java)
        try {
            suspend fun choose(token: RecoveryOwner.Confirmation, action: String): Boolean {
                val controller = RecoveryDialog(owner,owner.binding,token)
                scenario.onActivity { activity ->
                    val dialog = controller.show(activity)
                    val cancel = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)
                    check(cancel.hasFocus() && cancel.text.toString() == "Cancel")
                    when (action) {
                        "cancel" -> cancel.performClick()
                        "back" -> dialog.cancel()
                        "accept" -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                        "recreate" -> Unit
                    }
                }
                if (action == "recreate") scenario.recreate()
                return withTimeout(10000) { controller.finish() }
            }
            for (action in listOf("cancel","back","recreate")) {
                val proposal = owner.prepareImport(first) { input() }
                check(proposal.current.active == 1 && proposal.current.archived == 1L)
                check(proposal.next.active == 2 && proposal.next.records == 1L)
                check(!choose(proposal,action))
                assertArrayEquals(original.readBytes(),owner.image(first))
                check(runCatching { owner.confirm(first,proposal) }.isFailure)
            }
            check(choose(owner.prepareImport(first) { input() },"accept"))
            val second = owner.binding
            check(!first.active && second.identity.epoch == 2L)
            check(owner.adjust(second,1,date,1))
            val edited = owner.image(second)
            check(!choose(owner.prepareUndo(second),"cancel"))
            assertArrayEquals(edited,owner.image(second))
            check(choose(owner.prepareUndo(second),"accept"))
            assertArrayEquals(original.readBytes(),owner.image(owner.binding))
            check(choose(owner.prepareUndo(owner.binding),"accept"))
            owner.close()
            val reopened = open()
            assertArrayEquals(edited,reopened.image(reopened.binding))
            reopened.close()
        } finally {
            owner.close()
            scenario.close()
        }
    }

    @Test fun editorCommandsKeepIdentityHistoryAndUndo() = fixture {
        bootstrap()
        val owner = open()
        val first = owner.binding
        val originalPrefs = prefs.all
        var revision = 20L
        suspend fun apply(command: TrackerEdit) {
            check(owner.edit(first,revision,command))
            revision++
            check(owner.binding === first)
            check(SafetyCodec.decode(owner.image(first),false).settings.revision == revision)
        }
        check(!owner.edit(first,revision,TrackerEdit.Goal(1,5)))
        check(runCatching { owner.edit(first,revision,TrackerEdit.Rename(1,"Old","",0xff123456.toInt())) }.isFailure)
        val forest = com.habitbeads.app.habitColorsForTheme(com.habitbeads.app.AppThemeChoice.Forest).first().toArgb()
        apply(TrackerEdit.Add("Old","new",forest))
        apply(TrackerEdit.Reorder(listOf(106,1)))
        apply(TrackerEdit.Rename(106,"Second","updated",forest))
        apply(TrackerEdit.Goal(106,7))
        check(owner.adjust(first,106,date,1))
        revision++
        check(runCatching { owner.edit(first,revision-1,TrackerEdit.ArchiveConfirmed(106)) }.isFailure)
        apply(TrackerEdit.Theme(com.habitbeads.app.AppThemeChoice.Ocean))
        apply(TrackerEdit.Numbers(true))
        check(owner.adjust(first,106,date,1))
        revision++
        val edited = owner.image(first)
        val copy = SafetyCodec.decode(edited,false)
        val row = copy.habits.single { it.id == 106 }
        check(row.name == "Second" && row.subtitle == "updated" && row.weeklyGoal == 7 && row.displayOrder == 0)
        check(copy.sequence == 106 && copy.entries.single { it.habitId == 106 }.count == 2)
        check(copy.entries.single { it.habitId == 7 }.count == 8 && copy.entries.any { it.count == 0 })
        check(copy.settings.theme == "Ocean" && copy.settings.showBeadNumbers)
        owner.close()
        val ready = open()
        val session = ready.binding
        assertArrayEquals(edited,ready.image(session))
        check(runCatching { ready.edit(first,revision,TrackerEdit.ResetConfirmed) }.isFailure)
        ready.confirm(session,ready.prepareImport(session) { input() })
        val other = ready.binding
        check(ready.edit(other,1,TrackerEdit.ArchiveConfirmed(1)))
        val archived = SafetyCodec.decode(ready.image(other),false)
        check(archived.habits.first().isArchived && archived.entries.isEmpty())
        check(ready.edit(other,2,TrackerEdit.ResetConfirmed))
        val reset = ready.image(other)
        check(SafetyCodec.decode(reset,false).habits.all { it.id > 2 })
        ready.confirm(other,ready.prepareUndo(other))
        assertArrayEquals(edited,ready.image(ready.binding))
        ready.confirm(ready.binding,ready.prepareUndo(ready.binding))
        assertArrayEquals(reset,ready.image(ready.binding))
        ready.close()
        check(originalPrefs == prefs.all)
        check(runCatching { sql("DELETE FROM editor_parts") }.isFailure)
        sql("DROP TRIGGER protect_editor_UPDATE")
        sql("UPDATE editor_parts SET data=zeroblob(length(data)) WHERE epoch=1 AND revision=21")
        check(runCatching { open() }.isFailure)
    }

    @Test fun editorLimitAndRollback() = fixture {
        bootstrap()
        val owner = open()
        owner.confirm(owner.binding,owner.prepareImport(owner.binding) { input(5) })
        val session = owner.binding
        val before = owner.image(session)
        check(runCatching { owner.edit(session,1,TrackerEdit.Add("Over","",color)) }.isFailure)
        assertArrayEquals(before,owner.image(session))
        sql("CREATE TRIGGER stop_editor AFTER UPDATE ON head BEGIN SELECT RAISE(ABORT,'stop'); END")
        check(runCatching { owner.edit(session,1,TrackerEdit.Goal(1,6)) }.isFailure && !session.active)
        sql("DROP TRIGGER stop_editor")
        val ready = open()
        assertArrayEquals(before,ready.image(ready.binding))
        ready.close()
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
            if (phase.startsWith("metadata_")) check(owner.edit(owner.binding,2,TrackerEdit.Goal(1,6)))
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
            check(copy.entries.single().count == if (phase.startsWith("metadata_") || phase in listOf("edit_done","edit_verified","undo_tx")) 4 else 3)
            val change = phase == "metadata_done" || phase == "metadata_verified"
            check(copy.habits.map { it.weeklyGoal } == listOf(if (change) 6 else 1,2))
            if (phase.startsWith("metadata_")) check(copy.settings.revision == if (change) 3L else 2L)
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
                    check(SafetyCodec.decode(it.getBlob(1),false).entries.single().count == 3)
                }
            }
            val edited = phase.startsWith("metadata_") || phase in listOf("edit_done","edit_verified","undo_tx","undo_done")
            db.rawQuery("SELECT epoch,revision,was,afterCount,habit,day FROM bead_changes", null).use {
                check(it.count == if (edited) 1 else 0)
                if (edited) check(it.moveToFirst() && it.getLong(0)==2L && it.getLong(1)==2L &&
                    it.getInt(2)==3 && it.getInt(3)==4 && it.getInt(4)==1 && it.getString(5)==date)
            }
        }
        inst.sendStatus(2,android.os.Bundle().apply {
            putString("proof","$phase epoch=$epoch pid=${android.os.Process.myPid()}")
        })
    }
}
