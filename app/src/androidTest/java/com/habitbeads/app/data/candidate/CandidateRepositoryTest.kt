package com.habitbeads.app.data.candidate

import android.content.Context
import com.habitbeads.app.matches
import com.habitbeads.app.backup.*
import com.habitbeads.app.data.TrackerOwner
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.ui.graphics.toArgb
import androidx.room.withTransaction
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.AppThemeChoice
import com.habitbeads.app.data.HabitBeadsDatabase
import com.habitbeads.app.habitColorsForTheme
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
class CandidateRepositoryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val sandbox = arguments.getString("catalogSandbox")?.let { UUID.fromString(it) }
    private val file = "repository-" + (sandbox ?: UUID.randomUUID())
    private val prefs = context.getSharedPreferences(file, 0)
    private val privateRoot = java.io.File(context.noBackupFilesDir,file)
    private val isolated = object : ContextWrapper(context) {
        override fun getNoBackupFilesDir(): java.io.File = privateRoot.apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            check(name == "habit_beads_preferences")
            return prefs
        }
    }
    private val date = "2024-02-29"
    private val color = habitColorsForTheme(AppThemeChoice.Warm).first().toArgb()
    @get:Rule val helper = MigrationTestHelper(inst, HabitBeadsDatabase::class.java)

    private suspend fun session(block: suspend CandidateRepository.() -> Unit) {
        val repo = CandidateRepository.open(isolated, file, prefs)
        try { repo.block() } finally { repo.close() }
        assertTrue(runCatching { repo.state() }.exceptionOrNull() is IllegalStateException)
    }

    private fun fixture(block: suspend () -> Unit) = runBlocking {
        try { block() } finally {
            privateRoot.deleteRecursively()
            context.deleteDatabase(file)
            context.deleteSharedPreferences(file)
        }
    }

    @Test fun seedOnceAndKeepLastDeletion() = fixture {
        var ids = emptyList<Int>()
        session {
            val initial = state()
            ids = initial.habits.map { it.id }
            assertEquals(3, ids.size)
            assertEquals(TrackerSettings(1, "Warm", false, true, true, 2L), initial.settings)
        }
        session {
            assertEquals(ids, state().habits.map { it.id })
            ids.forEach { archive(it) }
        }
        session {
            assertTrue(state().habits.isEmpty())
            assertEquals(5L, state().settings.revision)
            val added = add("New", "", color)
            assertFalse(added in ids)
            assertTrue(runCatching { setGoal(ids.first(), 3) }.isFailure)
            assertEquals(6L, state().settings.revision)
        }
    }

    private suspend fun migrated(archived: Boolean) {
        helper.createDatabase(file, 1).use {
            if (archived) it.execSQL("INSERT INTO habits VALUES(71,'Old','',-1,1,0,1,1,1)")
        }
        repeat(2) {
            session {
                assertTrue(state().habits.isEmpty())
                assertEquals(TrackerSettings(1, "Warm", false, true, true, 1L), state().settings)
            }
        }
    }

    @Test fun migratedEmpty() = fixture { migrated(false) }
    @Test fun migratedArchivedOnly() = fixture { migrated(true) }

    @Test fun editReorderAndArchivePreserveOtherRows() = fixture {
        helper.createDatabase(file, 1).use {
            it.execSQL("""INSERT INTO habits VALUES
                (7,'Same','B',-1,1,1,0,1,1),(41,'Same','A',-1,1,0,0,1,1)""")
            it.execSQL("INSERT INTO habit_entries VALUES(41,'2024-02-29',8,1)")
        }
        assertTrue(prefs.edit().putInt("weekly_goal_41", 2).putInt("weekly_goal_7", 5).commit())
        val original = prefs.all.toMap()
        session {
            assertEquals(listOf(41, 7), state().habits.map { it.id })
            edit(41, " Edited ", " note ", -1)
            adjust(41, date, 1)
            adjust(7, date, 1)
            setGoal(7, 6)
            reorder(listOf(7, 41))
            theme(AppThemeChoice.Grape)
            numbers(true)
            val saved = state()
            assertEquals(8L, saved.settings.revision)
            assertEquals(listOf(6, 2), saved.habits.map { it.weeklyGoal })
            assertEquals(listOf(1, 9), saved.entries.map { it.count })
            assertFalse(reorder(listOf(7, 41)))
            assertFalse(setGoal(7, 6))
            assertFalse(edit(41, "Edited", "note", -1))
            assertFalse(theme(AppThemeChoice.Grape))
            assertFalse(numbers(true))
            assertTrue(runCatching { reorder(listOf(7, 7)) }.isFailure)
            assertTrue(runCatching { setGoal(7, 8) }.isFailure)
            assertTrue(runCatching { adjust(7, "2023-02-29", 1) }.isFailure)
            assertTrue(runCatching { adjust(999, date, 1) }.isFailure)
            assertEquals(saved, state())
        }
        session {
            assertEquals(TrackerSettings(1, "Grape", true, true, true, 8L), state().settings)
            assertEquals(listOf("Same", "Edited"), state().habits.map { it.name })
            archive(7)
            assertTrue(runCatching { adjust(7, date, 1) }.isFailure)
            assertEquals(2, state().habits.single().weeklyGoal)
            assertEquals(9, state().entries.single().count)
            setGoal(41, null)
            assertNull(state().habits.single().weeklyGoal)
            assertEquals(10L, state().settings.revision)
        }
        val db = openCandidate(context, file, prefs)
        try {
            assertNull(db.entries().getEntry(7, date))
            db.openHelper.readableDatabase.query("SELECT weeklyGoal FROM habits WHERE id=7 AND isArchived=1").use {
                assertTrue(it.moveToFirst())
                assertTrue(it.isNull(0))
            }
        } finally { db.close() }
        assertEquals(original, prefs.all)
    }

    @Test fun concurrentTapsAndDeletionAtZero() = fixture {
        session {
            val id = state().habits.first().id
            for (delta in listOf(1, -1)) {
                val changes = coroutineScope {
                    List(24) { async { adjust(id, date, delta) } }.awaitAll()
                }
                assertEquals(9, changes.count { it })
                if (delta == 1) assertEquals(9, state().entries.single().count)
            }
            assertEquals(20L, state().settings.revision)
        }
        val db = openCandidate(context, file, prefs)
        try { assertTrue(db.entries().getAllEntries().isEmpty()) } finally { db.close() }
    }

    @Test fun freeGateSerializedAndReadOnly() = fixture {
        assertTrue(prefs.edit().putBoolean("premium_unlocked", false).commit())
        session {
            assertTrue(runCatching { add("Custom", "", 123) }.isFailure)
            val results = coroutineScope {
                List(5) { async { runCatching { add("Same", "", color) } } }.awaitAll()
            }
            assertEquals(2, results.count { it.isSuccess })
            assertEquals(5, state().habits.size)
            assertEquals(4L, state().settings.revision)
        }
        assertEquals(mapOf("premium_unlocked" to false), prefs.all)
    }

    @Test fun revisionFailureRollsBackArchive() = fixture {
        lateinit var before: CandidateState
        session {
            val id = state().habits.first().id
            adjust(id, date, 1)
            setGoal(id, 4)
            before = state()
        }
        val db = openCandidate(context, file, prefs)
        try {
            db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER fail_revision
                BEFORE UPDATE OF revision ON tracker_settings
                BEGIN SELECT RAISE(ABORT, 'test revision failure'); END""")
        } finally { db.close() }
        session {
            val error = runCatching { archive(before.habits.first().id) }.exceptionOrNull()
            assertTrue(error.toString(), error?.message?.contains("test revision failure") == true)
            assertEquals(before, state())
        }
        session { assertEquals(before, state()) }
    }

    @Test fun explicitResetOnlyOnDisposableRepository() = fixture {
        var oldIds = emptySet<Int>()
        session {
            oldIds = state().habits.map { it.id }.toSet()
            val id = oldIds.first()
            setGoal(id, 3)
            adjust(id, date, 1)
            theme(AppThemeChoice.Grape)
            numbers(true)
            val before = state().settings
            resetToDefaults()
            assertEquals(before.copy(revision = before.revision + 1), state().settings)
        }
        session {
            val current = state()
            assertEquals(3, current.habits.size)
            assertTrue(current.habits.all { it.id !in oldIds && it.weeklyGoal == null })
            assertTrue(current.entries.isEmpty())
            assertTrue(runCatching { adjust(oldIds.first(), date, 1) }.isFailure)
        }
    }

    @Test fun editorRejectsChangedAndArchivedTargets() = fixture {
        session {
            val row = state().habits.first()
            val original = com.habitbeads.app.Habit(row.id, row.name, row.subtitle,
                androidx.compose.ui.graphics.Color(row.colorArgb), row.target)
            val editor = com.habitbeads.app.HabitEditorState()
            editor.begin(binding, original, original.color)
            val draft = checkNotNull(editor.draft)
            assertTrue(editor.consume(draft))
            assertTrue(!editor.consume(draft))
            edit(row.id, "New title", "", row.colorArgb, original)
            val saved = state()
            assertTrue(runCatching { edit(row.id, "Stale", "", row.colorArgb, original) }.isFailure)
            assertTrue(runCatching { archive(row.id, original) }.isFailure)
            assertEquals(saved, state())
            archive(row.id)
            val archived = state()
            assertTrue(runCatching { edit(row.id, "Stale", "", row.colorArgb, original) }.isFailure)
            assertEquals(archived, state())
        }
    }

    @Test fun queuedFreeExport() = fixture { queuedExport(false) }
    @Test fun queuedPremiumExport() = fixture { queuedExport(true) }

    private suspend fun queuedExport(paid: Boolean) {
        prefs.edit().putBoolean("premium_unlocked", paid).commit()
        helper.createDatabase(file, 1).use {
            it.execSQL("""INSERT INTO habits VALUES
                (7,'Same','B',-1,1,1,0,1,1),(41,'Same','A',-1,1,0,0,1,1),
                (99,'Archived','',-1,1,2,1,1,1)""")
            it.execSQL("""INSERT INTO habit_entries VALUES
                (7,'2023-01-01',9,1),(41,'2024-02-29',2,1),(99,'2024-01-01',3,1)""")
        }
        session {
            val repo = this
            val owner = TrackerOwner(isolated) { repo }
            val before = state()
            val legacy = prefs.all.toMap()
            owner.submit { adjust(41, date, 1) }
            owner.submit { setGoal(7, 5) }
            owner.submit { theme(AppThemeChoice.Grape) }
            owner.submit { numbers(true) }
            val bytes = owner.exportBytes()
            val result = BackupCodec.decode(bytes.inputStream())
            assertEquals(listOf(BackupHabit(1,"Same","A","#FFFFFFFF",1,null),
                BackupHabit(2,"Same","B","#FFFFFFFF",1,5)), result.habits)
            assertEquals(listOf(BackupEntry(1,date,3), BackupEntry(2,"2023-01-01",9)), result.entries)
            assertEquals(BackupPreferences("Grape",true), result.preferences)
            assertArrayEquals(bytes, BackupCodec.encode(result))
            assertFalse(bytes.toString(Charsets.UTF_8).contains("premium"))
            val saved = state()
            assertEquals(before.settings.revision + 4, saved.settings.revision)
            owner.exportBytes()
            assertEquals(saved, state())
            assertEquals(legacy, prefs.all)
            assertEquals(paid, owner.view.value!!.premium)
        }
    }

    @Test fun intentionalEmptyExport() = fixture {
        helper.createDatabase(file, 1).close()
        session {
            val before = state()
            val bytes = TrackerOwner(isolated) { this }.exportBytes()
            val decoded = BackupCodec.decode(bytes.inputStream())
            assertTrue(decoded.habits.isEmpty() && decoded.entries.isEmpty())
            assertEquals(before,state())
        }
    }

    @Test fun exportHistoryLimit() = fixture {
        helper.createDatabase(file, 1).use {
            it.execSQL("INSERT INTO habits VALUES(71,'Long','',-1,1,0,0,1,1)")
            it.execSQL("""WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM n WHERE i<99999)
                INSERT INTO habit_entries SELECT 71,date('1700-01-01','+'||i||' days'),9,1 FROM n""")
        }
        session {
            val snapshot = exportState().toBackup()
            assertEquals(100000, snapshot.entries.size)
            val bytes = BackupCodec.encode(snapshot)
            assertTrue(bytes.size <= BackupCodec.MAX_BYTES)
            assertEquals(snapshot, BackupCodec.decode(bytes.inputStream()))
            val preview = reviewSelected({ bytes.inputStream() }) { reviewState() }
            assertEquals(preview.incoming, preview.current)
            assertEquals(900000L, preview.current.beads)
            assertFalse(preview.replacementAllowed)
            adjust(71,date,1)
            val revision = state().settings.revision
            assertTrue(runCatching { exportState() }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching {
                reviewSelected({ bytes.inputStream() }) { reviewState() }
            }.isFailure)
            assertEquals(revision,state().settings.revision)
        }
    }

    @Test fun verifiedCopyRejectsProviderFailures() {
        fun sample(theme: String) = BackupCodec.encode(BackupV1("2026-01-01T00:00:00Z",
            emptyList(), emptyList(), BackupPreferences(theme, false)))
        val data = sample("Warm")
        val sink = java.io.ByteArrayOutputStream()
        fun copy(read: () -> java.io.InputStream) =
            com.habitbeads.app.verifiedCopy(data, { sink }, read)
        copy { sink.toByteArray().inputStream() }
        assertTrue(runCatching { copy { throw SecurityException() } }.isFailure)
        assertTrue(runCatching { copy { data.copyOf(10).inputStream() } }.isFailure)
        assertTrue(runCatching { copy { sample("Ocean").inputStream() } }.isFailure)
        assertTrue(runCatching { com.habitbeads.app.verifiedCopy(data,
            { throw java.io.IOException() }, { data.inputStream() }) }.isFailure)
    }

    @Test fun exportNoReplay() {
        val handle = androidx.lifecycle.SavedStateHandle()
        val state = com.habitbeads.app.ExportState(handle)
        var calls = 0
        state.request()
        state.choose { calls++ }
        state.choose { calls++ }
        val restored = com.habitbeads.app.ExportState(handle)
        restored.choose { calls++ }
        assertEquals(1, calls)
        assertEquals(com.habitbeads.app.ExportStep.Failed, restored.step)
    }

    private fun sampleReview() = BackupV1("2026-01-01T00:00:00Z",
        (1..6).map { BackupHabit(it, "Same", "", "#FF123456", 1, 4) },
        listOf(BackupEntry(1,date,9),BackupEntry(2,"2022-01-01",2)),
        BackupPreferences("Ocean",true))

    @Test fun reviewFree() = fixture { reviewFixture(false) }
    @Test fun reviewPremium() = fixture { reviewFixture(true) }

    private suspend fun reviewFixture(paid: Boolean) {
        prefs.edit().putBoolean("premium_unlocked", paid).commit()
        helper.createDatabase(file, 1).use {
            it.execSQL("INSERT INTO habits VALUES(71,'Old','',-1,1,0,1,1,1)")
            it.execSQL("INSERT INTO habit_entries VALUES(71,'2024-02-29',8,1)")
        }
        session {
            val owner = TrackerOwner(isolated) { this }
            val original = state()
            val flags = prefs.all.toMap()
            val bytes = BackupCodec.encode(sampleReview())
            var opened = 0
            val review = owner.reviewBackup { opened++; bytes.inputStream() }
            assertEquals(1,opened)
            assertEquals(ReviewTotals(6,2,11L,6,"2022-01-01",date,
                BackupPreferences("Ocean",true),true,true), review.incoming)
            assertEquals(0,review.current.habits)
            assertEquals(1L,review.archived)
            assertEquals(1L,review.excludedEntries)
            assertEquals(original.settings.revision,review.revision)
            assertFalse(review.replacementAllowed)
            val empty = BackupCodec.encode(original.toBackup())
            assertTrue(owner.reviewBackup { empty.inputStream() }.warning.contains("no habits"))
            assertEquals(original,state())
            assertEquals(flags,prefs.all)
        }
    }

    @Test fun badReviewsLeaveTrackerUntouched() = fixture {
        session {
            val original = state()
            val flags = prefs.all.toMap()
            val json = BackupCodec.encode(sampleReview()).toString(Charsets.UTF_8)
            val invalid = listOf(
                json.replace("\"version\":1","\"version\":2"),
                json.replace("\"version\":1","\"version\":1,\"version\":1"),
                json.replace("\"ref\":2","\"ref\":1"),
                json.replace("\"habitRef\":2","\"habitRef\":77"),
                json.replace("\"habitRef\":2","\"habitRef\":1").replace("2022-01-01", date),
                json.replace(date,"2023-02-29"),
                json.replace("\"weeklyGoal\":4","\"weeklyGoal\":8"),
                json.replace("\"count\":9","\"count\":10"),
                json.replace("#FF123456","#XYZ"),
                json.replace("\"theme\":","\"premium_unlocked\":true,\"theme\":")
            ).map { it.toByteArray() } + listOf(byteArrayOf(0xc3.toByte(),0x28),
                json.toByteArray() + ByteArray(BackupCodec.MAX_BYTES) { 32 })
            for (bytes in invalid) {
                var captured = false
                assertTrue(runCatching {
                    reviewSelected({ bytes.inputStream() }) { captured = true; reviewState() }
                }.isFailure)
                assertFalse(captured)
            }
            assertEquals(original,state())
            assertEquals(flags,prefs.all)
        }
    }

    // The only reconstruction path is in androidTest and always targets a fresh memory DB.
    private suspend fun reconstruct(bytes: ByteArray, paid: Boolean) {
        val copy = SafetyCodec.decode(bytes, paid)
        val scratch = androidx.room.Room.inMemoryDatabaseBuilder(context, CandidateDatabase::class.java).build()
        try {
            scratch.withTransaction {
                val sql = scratch.openHelper.writableDatabase
                for (h in copy.habits) sql.execSQL("INSERT INTO habits VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(h.id,h.name,h.subtitle,h.colorArgb,h.target,h.displayOrder,
                        if (h.isArchived) 1 else 0,h.createdAt,h.updatedAt,h.weeklyGoal))
                for (e in copy.entries) sql.execSQL("INSERT INTO habit_entries VALUES(?,?,?,?)",
                    arrayOf<Any>(e.habitId,e.dateKey,e.count,e.updatedAt))
                val s = copy.settings
                sql.execSQL("INSERT INTO tracker_settings VALUES(?,?,?,?,?,?)",
                    arrayOf<Any>(s.id,s.theme,if (s.showBeadNumbers) 1 else 0,
                        if (s.initialized) 1 else 0,if (s.legacyImported) 1 else 0,s.revision))
                sql.execSQL("DELETE FROM sqlite_sequence WHERE name='habits'")
                copy.sequence?.let { sql.execSQL("INSERT INTO sqlite_sequence VALUES('habits',?)", arrayOf<Any>(it)) }
            }
            val recaptured = scratch.withTransaction { scratch.openHelper.readableDatabase.captureSafety() }
            assertArrayEquals(bytes, SafetyCodec.encode(recaptured, paid))
        } finally { scratch.close() }
    }

    @Test fun safetyFree() = fixture { safetyFixture(false, false) }
    @Test fun safetyPaid() = fixture { safetyFixture(true, false) }
    @Test fun safetyArchivedOnly() = fixture { safetyFixture(true, true) }

    private suspend fun safetyFixture(paid: Boolean, archived: Boolean) {
        prefs.edit().putBoolean("premium_unlocked",paid).putString("other","sentinel").commit()
        val shade = if (paid) -1234567 else color
        helper.createDatabase(file,1).use {
            it.execSQL("""INSERT INTO habits VALUES
                (7,'Same','B',$shade,1,1,0,123,456),(41,'Same','A',$shade,1,0,0,234,567),
                (86,'Old','',$shade,1,1,1,345,678)""")
            it.execSQL("UPDATE sqlite_sequence SET seq=103 WHERE name='habits'")
            it.execSQL("""INSERT INTO habit_entries VALUES
                (86,'2024-02-29',8,321),(7,'2021-04-03',0,654),(41,'2020-01-01',9,987)""")
            if (archived) it.execSQL("UPDATE habits SET isArchived=1")
        }
        session {
            if (!archived) setGoal(41,6)
            theme(AppThemeChoice.Grape)
            numbers(true)
            val owner = TrackerOwner(isolated) { this }
            val before = state()
            val flags = prefs.all.toMap()
            val bytes = owner.safetyBytes()
            val copy = SafetyCodec.decode(bytes,paid)
            assertEquals(before.settings,copy.settings)
            assertEquals(103,copy.sequence)
            assertEquals(listOf(7,41,86),copy.habits.map { it.id })
            assertEquals(listOf(1,0,1),copy.habits.map { it.displayOrder })
            assertEquals(listOf(0,9,8),copy.entries.map { it.count })
            assertEquals(listOf(654L,987L,321L),copy.entries.map { it.updatedAt })
            assertEquals(if (archived) 3 else 1,copy.habits.count { it.isArchived })
            assertEquals(before.habits,copy.habits.filterNot { it.isArchived }.sortedBy { it.displayOrder })
            if (paid) assertTrue(runCatching { SafetyCodec.decode(bytes,false) }.isFailure)
            checkLocal(owner,bytes,paid)
            reconstruct(bytes,paid)
            assertArrayEquals(bytes,owner.safetyBytes())
            assertEquals(before,state())
            assertEquals(flags,prefs.all)
        }
    }

    @Test fun safetyEmptyAndMalformed() = fixture {
        helper.createDatabase(file,1).close()
        session {
            val before = state()
            val bytes = safetyBytes()
            checkLocal(TrackerOwner(isolated) { this },bytes,false)
            reconstruct(bytes,false)
            assertTrue(SafetyCodec.decode(bytes,false).habits.isEmpty())
            fun reject(input: ByteArray) {
                assertTrue(runCatching { SafetyCodec.decode(input,false) }.isFailure)
            }
            reject(bytes.copyOf(bytes.size-1))
            reject(bytes + 0.toByte())
            reject(ByteArray(BackupCodec.MAX_BYTES+1))
            reject(BackupCodec.encode(before.toBackup()))
            assertTrue(runCatching { BackupCodec.decode(bytes.inputStream()) }.isFailure)
            for (offset in listOf(0,7,11,22)) {
                val body = bytes.copyOf(bytes.size-32)
                body[offset] = -1
                reject(body + java.security.MessageDigest.getInstance("SHA-256").digest(body))
            }
            val h = CandidateHabit(1,"X","",color,1,0,false,1,1,null)
            val e = com.habitbeads.app.data.HabitEntryEntity(1,date,2,3)
            val rows = (1..101).map { h.copy(id=it) }
            fun invalid(copy: SafetyCopy, paid: Boolean = true) {
                assertTrue(runCatching { SafetyCodec.encode(copy,paid) }.isFailure)
            }
            invalid(SafetyCopy(before.settings,101,rows,emptyList()))
            invalid(SafetyCopy(before.settings,6,rows.take(6),emptyList()),false)
            invalid(SafetyCopy(before.settings,1,listOf(h,h),emptyList()))
            invalid(SafetyCopy(before.settings,0,listOf(h),emptyList()))
            invalid(SafetyCopy(before.settings,1,listOf(h),listOf(e,e)))
            invalid(SafetyCopy(before.settings,1,listOf(h),listOf(e.copy(habitId=4))))
            invalid(SafetyCopy(before.settings,1,listOf(h),List(100001) { e }))
            assertEquals(before,state())
        }
    }

    private suspend fun checkLocal(owner: TrackerOwner, bytes: ByteArray, paid: Boolean) {
        val incoming = BackupCodec.encode(sampleReview().copy(habits=emptyList(), entries=emptyList()))
        val target = java.io.File(isolated.noBackupFilesDir, "$file.hbsf")
        try {
            val request = owner.prepareSafety { incoming.inputStream() }
            assertFalse(request.review.replacementAllowed)
            request.saveNew(target.name)
            assertArrayEquals(bytes,target.readBytes())
            assertEquals(request.review.revision,SafetyCodec.decode(target.readBytes(),paid).settings.revision)
            assertTrue(runCatching { request.saveNew("again-$file.hbsf") }.isFailure)
            assertTrue(runCatching { owner.prepareSafety { target.inputStream() } }.isFailure)
        } finally { target.delete() }
    }

    @Test fun noOverwriteOrStaleSafety() = fixture {
        session {
            val owner = TrackerOwner(isolated) { this }
            val target = java.io.File(isolated.noBackupFilesDir, "$file.hbsf")
            val source = BackupCodec.encode(state().toBackup())
            target.writeBytes(source)
            try {
                val duplicate = owner.prepareSafety { target.inputStream() }
                assertTrue(runCatching { duplicate.saveNew(target.name) }.isFailure)
                assertArrayEquals(source,target.readBytes())
                assertTrue(target.delete())
                suspend fun fresh() = owner.prepareSafety { source.inputStream() }
                val cancelled = fresh()
                cancelled.cancel()
                assertTrue(runCatching { cancelled.saveNew(target.name) }.isFailure)
                val stale = fresh()
                owner.submit { numbers(true) }
                assertTrue(runCatching { stale.saveNew(target.name) }.isFailure)
                assertTrue(state().settings.showBeadNumbers)
                val access = fresh()
                prefs.edit().putBoolean("premium_unlocked",true).commit()
                assertTrue(runCatching { access.saveNew(target.name) }.isFailure)
                assertFalse(target.exists())
            } finally { target.delete() }
        }
    }

    @Test fun safetyIOFailures() = fixture {
        val data = ByteArray(70000) { 1 }
        fun bad(): Nothing = throw java.io.IOException()
        suspend fun rejects(create: () -> java.io.OutputStream = { java.io.ByteArrayOutputStream() },
                            read: () -> java.io.InputStream = { data.inputStream() }) {
            assertTrue(runCatching { writeAndCheck(data,create,read) }.isFailure)
        }
        rejects(create={ throw SecurityException() })
        rejects(create={ object: java.io.ByteArrayOutputStream() { override fun close() = bad() } })
        rejects(read={ bad() })
        rejects(read={ data.copyOf(69999).inputStream() })
        rejects(read={ (data + 0.toByte()).inputStream() })
        rejects(read={ data.clone().apply { this[4] = 0 }.inputStream() })
        rejects(read={ object: java.io.InputStream() { override fun read(): Int = bad() } })
        var reopened = false
        val sink = java.io.ByteArrayOutputStream()
        coroutineScope {
            val job = async {
                val child = coroutineContext[kotlinx.coroutines.Job]!!
                writeAndCheck(data, { object: java.io.OutputStream() {
                    override fun write(b: Int) { sink.write(b); child.cancel() }
                } }, { reopened = true; data.inputStream() })
            }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertFalse(reopened)
        assertTrue(sink.size() in 1 until data.size)
    }

    @Test fun reviewExpiresAfterAcceptedEdit() = fixture {
        session {
            val owner = TrackerOwner(isolated) { this }
            val source = owner.exportBytes()
            val review = owner.reviewBackup { source.inputStream() }
            assertTrue(review.matches(owner.snapshot()))
            owner.submit { numbers(true) }.join()
            assertFalse(review.matches(owner.snapshot()))
            assertFalse(review.replacementAllowed)
            assertTrue(state().settings.showBeadNumbers)
        }
    }

    @Test fun adoptFreeWithHistory() = fixture { adopt(false,false) }
    @Test fun adoptArchivedPremium() = fixture { adopt(true,true) }
    @Test fun adoptInitializedEmpty() = fixture { adopt(false,true,true) }

    private suspend fun adopt(pro: Boolean, archived: Boolean, empty: Boolean = false) {
        prefs.edit().putBoolean("premium_unlocked",pro).putString("other","sentinel").commit()
        helper.createDatabase(file,1).use {
            if (!empty) {
                val shade = if (pro) -1234567 else color
                it.execSQL("""INSERT INTO habits VALUES
                    (7,'Same','First',$shade,1,1,0,11,12),(42,'Same','Second',$shade,1,0,1,13,14)""")
                it.execSQL("INSERT INTO habit_entries VALUES(7,'2024-02-29',2,15),(42,'2023-01-01',8,16)")
                if (archived) it.execSQL("UPDATE habits SET isArchived=1")
                it.execSQL("UPDATE sqlite_sequence SET seq=104 WHERE name='habits'")
            }
        }
        // Close the setup handle, then adopt the already-initialized v2 tracker.
        session { if (!archived) setGoal(7,4) }
        val flags = prefs.all.toMap()
        val catalog = RecoveryCatalog(isolated)
        lateinit var old: CandidateRepository
        lateinit var initial: ByteArray
        lateinit var token: Checkpoint
        session {
            old = this
            val owner = TrackerOwner(isolated) { this }
            val before = state()
            initial = owner.safetyBytes()
            assertTrue(runCatching { owner.sealCurrent(null,before.settings.revision+1) }.isFailure)
            token = owner.sealCurrent(null,before.settings.revision)
            assertEquals(Checkpoint(1,before.settings.revision),token)
            assertEquals(token,catalog.latest())
            assertArrayEquals(initial,owner.safetyBytes())
            assertEquals(before,state())
            assertEquals(archived,before.habits.isEmpty())
            val retained = privateRoot.listFiles()!!.single { it.extension == "hbsf" }
            assertArrayEquals(initial,retained.readBytes())
            if (pro) {
                prefs.edit().putBoolean("premium_unlocked",false).commit()
                assertTrue(runCatching { catalog.latest() }.isFailure)
                prefs.edit().putBoolean("premium_unlocked",true).commit()
                assertEquals(token,catalog.latest())
            }
            if (!empty) assertEquals(104,SafetyCodec.decode(initial,pro).sequence)
            val id = if (archived) add("New","",color) else 7
            owner.submit { adjust(id,date,1) }
            assertTrue(runCatching { owner.sealCurrent(token,token.revision) }.isFailure)
            assertEquals(if (archived) 1 else 3,state().entries.single().count)
            val revision = state().settings.revision
            assertTrue(runCatching { owner.sealCurrent(null,revision) }.isFailure)
            val second = owner.sealCurrent(token,revision)
            assertEquals(Checkpoint(2,revision),second)
            assertArrayEquals(initial,retained.readBytes())
            assertTrue(runCatching { owner.sealCurrent(token,revision) }.isFailure)
            assertEquals(second,catalog.latest())
        }
        assertTrue(runCatching { old.sealCurrent(token,token.revision+1) }.isFailure)
        session {
            assertEquals(state().settings.revision,catalog.latest().revision)
            assertEquals(if (archived) 1 else 3,state().entries.single().count)
        }
        assertEquals(flags,prefs.all)
    }

    @Test fun catalogRollbackAndCorruption() = fixture {
        session {
            val token = sealCurrent(null,state().settings.revision)
            val root = isolated.noBackupFilesDir
            val original = root.listFiles()!!.single { it.extension == "hbsf" }
            val db = java.io.File(root,"recovery-v1/checkpoints.db")
            android.database.sqlite.SQLiteDatabase.openDatabase(db.path,null,0).use {
                it.execSQL("""CREATE TRIGGER fail AFTER INSERT ON seals
                    BEGIN SELECT RAISE(ABORT,'synthetic failure'); END""")
            }
            numbers(true)
            val before = safetyBytes()
            assertTrue(runCatching { sealCurrent(token,state().settings.revision) }.isFailure)
            assertEquals(token,RecoveryCatalog(isolated).latest())
            assertArrayEquals(before,safetyBytes())
            original.writeBytes(byteArrayOf(1,2,3))
            assertTrue(runCatching { RecoveryCatalog(isolated).latest() }.isFailure)
            assertTrue(runCatching { sealCurrent(token,state().settings.revision) }.isFailure)
            assertArrayEquals(before,safetyBytes())
            assertTrue(db.exists())
        }
    }

    @Test fun missingCatalogPreservesEvidence() = fixture {
        session {
            val first = sealCurrent(null,state().settings.revision)
            val kept = privateRoot.listFiles()!!.single { it.extension == "hbsf" }
            val bytes = kept.readBytes()
            val db = java.io.File(privateRoot,"recovery-v1")
            check(db.renameTo(java.io.File(privateRoot,"detached")))
            numbers(true)
            val revision = state().settings.revision
            assertTrue(runCatching { sealCurrent(null,revision) }.isFailure)
            assertTrue(runCatching { sealCurrent(first,revision) }.isFailure)
            assertFalse(db.exists())
            assertArrayEquals(bytes,kept.readBytes())
        }
    }

    @Test fun missingImageAndDamagedCatalog() = fixture {
        session {
            val first = sealCurrent(null,state().settings.revision)
            val kept = privateRoot.listFiles()!!.single { it.extension == "hbsf" }
            val bytes = kept.readBytes()
            val hidden = java.io.File(privateRoot,"detached")
            check(kept.renameTo(hidden))
            val catalog = RecoveryCatalog(isolated)
            assertTrue(runCatching { catalog.latest() }.isFailure)
            check(hidden.renameTo(kept))
            assertEquals(first,catalog.latest())
            val db = java.io.File(privateRoot,"recovery-v1/checkpoints.db")
            db.writeBytes(ByteArray(4096) { 88 })
            assertTrue(runCatching { catalog.latest() }.isFailure)
            assertTrue(db.exists())
            assertArrayEquals(bytes,kept.readBytes())
        }
    }

    @Test fun catalogProcessProbe() = runBlocking {
        if (sandbox == null) return@runBlocking
        val phase = checkNotNull(arguments.getString("phase"))
        val first = phase.startsWith("first_")
        val mode = arguments.getString("mode")
        val base = java.io.File(context.filesDir,"base-$sandbox")
        val live = java.io.File(context.filesDir,"live-$sandbox")
        val oldName = java.io.File(context.filesDir,"name-$sandbox")
        val prefsFile = java.io.File(context.applicationInfo.dataDir,"shared_prefs/$file.xml")
        val prefCopy = java.io.File(context.filesDir,"prefs-$sandbox")
        fun images() = privateRoot.listFiles()!!.filter { it.extension == "hbsf" }
        if (mode == "pause") {
            check(prefs.edit().putBoolean("premium_unlocked",true).putString("other","sentinel").commit())
            helper.createDatabase(file,1).use {
                it.execSQL("""INSERT INTO habits VALUES
                    (7,'Twin','A',-1234567,1,1,0,11,12),(41,'Twin','B',-1234567,1,0,1,13,14)""")
                it.execSQL("INSERT INTO habit_entries VALUES(7,'2024-02-29',2,15),(41,'2023-01-01',8,16)")
                it.execSQL("UPDATE sqlite_sequence SET seq=103 WHERE name='habits'")
            }
        }
        session {
            val owner = TrackerOwner(isolated) { this }
            val catalog = RecoveryCatalog(isolated)
            if (mode == "pause") {
                setGoal(7,4)
                val prior = if (first) null else {
                    base.writeBytes(owner.safetyBytes())
                    val token = owner.sealCurrent(null,state().settings.revision)
                    oldName.writeText(images().single().name)
                    token
                }
                owner.submit { adjust(7,date,1) }.join()
                live.writeBytes(owner.safetyBytes())
                prefCopy.writeBytes(prefsFile.readBytes())
                java.io.File(isolated.noBackupFilesDir,"arm").writeText(phase.substringAfter('_'))
                val attempt = runCatching { owner.sealCurrent(prior,state().settings.revision) }
                if (phase == "append_full") {
                    check((attempt.exceptionOrNull() as? android.system.ErrnoException)?.errno == android.system.OsConstants.ENOSPC)
                    check(catalog.latest() == prior)
                    assertArrayEquals(live.readBytes(),owner.safetyBytes())
                    assertArrayEquals(base.readBytes(),java.io.File(privateRoot,oldName.readText()).readBytes())
                    assertArrayEquals(prefCopy.readBytes(),prefsFile.readBytes())
                    return@session
                }
                attempt.getOrThrow()
                error("unexpected success")
            }
            check(mode == "inspect" || mode == "log")
            val bytes = owner.safetyBytes()
            assertArrayEquals(live.readBytes(),bytes)
            assertArrayEquals(prefCopy.readBytes(),prefsFile.readBytes())
            val data = SafetyCodec.decode(bytes,true)
            assertEquals(103,data.sequence)
            assertEquals(listOf(7,41),data.habits.map { it.id })
            assertEquals(listOf(3,8),data.entries.map { it.count })
            assertTrue(data.habits.last().isArchived)
            if (!first) assertArrayEquals(base.readBytes(),java.io.File(privateRoot,oldName.readText()).readBytes())
            val committed = phase.substringAfter('_') in listOf("committed","readback","returned")
            val epoch = (if (first) 0L else 1L) + if (committed) 1L else 0L
            val result = runCatching { catalog.latest() }
            if (epoch == 0L) assertTrue(result.isFailure) else {
                val revision = if (committed) data.settings.revision else SafetyCodec.decode(base.readBytes(),true).settings.revision
                assertEquals(Checkpoint(epoch,revision), result.getOrThrow())
            }
            assertEquals(if (first) 1 else 2,images().size)
            assertEquals(1,images().count { it.readBytes().contentEquals(bytes) })
            if (mode == "log") {
                owner.submit { adjust(7,date,1) }.join()
                assertEquals(4,state().entries.single().count)
                assertEquals(data.settings.revision+1,state().settings.revision)
                assertArrayEquals(prefCopy.readBytes(),prefsFile.readBytes())
                assertEquals(if (first) 1 else 2,images().size)
            }
            inst.sendStatus(2,android.os.Bundle().apply {
                putString("proof","$phase epoch=$epoch pid=${android.os.Process.myPid()}")
            })
        }
        Unit
    }

    @Test fun concurrentOpenHasExactlyOneWinner() = fixture {
        val start = kotlinx.coroutines.CompletableDeferred<Unit>()
        val attempts = coroutineScope {
            val tasks = List(8) {
                async(kotlinx.coroutines.Dispatchers.IO) {
                    start.await()
                    runCatching { CandidateRepository.open(isolated,file,prefs) }
                }
            }
            start.complete(Unit)
            tasks.awaitAll()
        }
        val winner = attempts.single { it.isSuccess }.getOrThrow()
        try {
            assertEquals(7,attempts.count { it.exceptionOrNull() is OwnerBusy })
            assertEquals(3,winner.state().habits.size)
        } finally { winner.close() }
        session { assertEquals(3,state().habits.size) }
    }

    @Test fun retiredQueueDraftAndObserverCannotCrossReopen() = fixture {
        val repo = CandidateRepository.open(isolated,file,prefs)
        val owner = TrackerOwner(isolated) { repo }
        owner.submit {}.join()
        val view = requireNotNull(owner.view.value)
        val habit = view.habits.first()
        val editor = com.habitbeads.app.HabitEditorState()
        editor.begin(view.binding,habit,habit.color)
        val draft = requireNotNull(editor.draft)
        val portable = owner.exportBytes()
        val prior = owner.reviewBackup { portable.inputStream() }
        val image = owner.safetyBytes()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val blocker = owner.submit(view.binding) { entered.complete(Unit); release.await() }
        entered.await()
        val queued = owner.submit(view.binding) { adjust(habit.id,date,1) }
        repo.close()
        assertNull(owner.view.value)
        assertFalse(view.binding.active)
        session {
            val next = TrackerOwner(isolated) { this }
            val fresh = next.snapshot()
            assertEquals(view.binding.identity,fresh.binding.identity)
            assertNotSame(view.binding,fresh.binding)
            assertFalse(draft.belongsTo(fresh.binding))
            assertFalse(editor.consume(draft))
            assertFalse(prior.matches(fresh))
            release.complete(Unit)
            blocker.join()
            queued.join()
            assertNull(owner.view.value)
            next.submit(view.binding) { adjust(habit.id,date,1) }.join()
            val foreign = WorkingSession(WorkingIdentity(UUID.randomUUID(),2))
            next.submit(foreign) { adjust(habit.id,date,1) }.join()
            assertArrayEquals(image,next.safetyBytes())
            next.submit(fresh.binding) { adjust(habit.id,date,1) }.join()
            assertEquals(1,state().entries.single().count)
            assertSame(fresh.binding,next.view.value!!.binding)
        }
    }

    @Test fun invalidIdentityDoesNotReopenOrReseed() = fixture {
        lateinit var initial: ByteArray
        session { initial = safetyBytes() }
        val record = java.io.File(privateRoot,"working-identity-v1")
        val good = record.readBytes()
        record.writeBytes(byteArrayOf(1,2,3))
        assertTrue(runCatching { CandidateRepository.open(isolated,file,prefs) }.isFailure)
        assertEquals(3L,record.length())
        record.writeBytes(good)
        session { assertArrayEquals(initial,safetyBytes()) }
    }
}
