package com.habitbeads.app.data.candidate

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.os.Process
import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.backup.*
import com.habitbeads.app.data.TrackerOwner
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

// Host-driven only. No real database or preference name is accepted.
class AdoptionReliabilityTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val sandbox = args.getString("adoptionSandbox")?.let { UUID.fromString(it) }
    private val name = "adoption-" + (sandbox ?: UUID.randomUUID())
    private val prefs = app.getSharedPreferences(name, 0)
    private val root = File(app.noBackupFilesDir, name)
    private val isolated = object : ContextWrapper(app) {
        override fun getNoBackupFilesDir() = root.apply { mkdirs() }
        override fun getSharedPreferences(key: String, mode: Int) = prefs.also {
            check(key == "habit_beads_preferences")
        }
    }
    private val file = File(root, "activation-v1/selection.db")
    private val xml = File(app.applicationInfo.dataDir, "shared_prefs/$name.xml")
    private fun evidence(label: String) = File(root, "test-$label")
    private val phase get() = checkNotNull(args.getString("phase"))
    private val large get() = phase in listOf("scale","segments","daily")
    private val rows get() = if (phase == "daily") 450 else if (large) 20000 else 3000
    private val date = "2024-02-29"
    private val initial get() = evidence("old").readBytes()
    private fun allocated() = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: 0L
    private fun now() = SystemClock.elapsedRealtime()
    private fun status(message: String) {
        inst.sendStatus(2, android.os.Bundle().apply {
            putString("proof","$phase pid=${Process.myPid()} $message")
        })
    }
    private fun memory(): String {
        val info = File("/proc/self/status").readLines()
        fun kb(key: String) = info.single { it.startsWith(key) }.filter { it.isDigit() }.toLong()
        return "rssKiB=${kb("VmRSS:")} peakRssKiB=${kb("VmHWM:")}"
    }
    private suspend fun <T> timed(label: String, work: suspend () -> T): T {
        val allocatedBefore = allocated()
        val start = now()
        val result = work()
        if (large) status("$label ms=${now()-start} allocKiB=${(allocated()-allocatedBefore)/1024} ${memory()}")
        return result
    }

    private suspend fun legacy() = CandidateRepository.open(isolated, name, prefs)
    private suspend fun open() = RecoveryOwner.open(isolated, name)
    private fun arm(point: String) = File(root,"arm").writeText(point)

    private suspend fun setup() {
        check(root.mkdir())
        check(prefs.edit().putBoolean("premium_unlocked",large).putInt("weekly_goal_1",7)
            .putString("unrelated","unchanged").commit())
        evidence("xml").writeBytes(xml.readBytes())
        val color = if (large) 0xff123456.toInt() else standardColors.first()
        if (large) check(color !in standardColors)
        val db = openCandidate(isolated,name,prefs)
        try {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                sql.execSQL("UPDATE tracker_settings SET initialized=1,revision=19,theme='Forest',showBeadNumbers=1")
                sql.execSQL("INSERT INTO habits VALUES(1,'Old','kept',$color,1,1,0,1,2,5)")
                sql.execSQL("INSERT INTO habits VALUES(5,'Old','first',$color,1,0,0,3,4,2)")
                sql.execSQL("INSERT INTO habits VALUES(7,'Old','hidden',$color,1,2,1,5,6,NULL)")
                sql.execSQL("INSERT INTO habit_entries VALUES(7,'2023-01-01',8,12)")
                sql.execSQL("INSERT INTO habit_entries VALUES(1,'2023-01-02',0,13)")
                sql.execSQL("INSERT INTO habit_entries VALUES(1,'$date',1,14)")
                sql.execSQL("""WITH RECURSIVE days(n) AS
                    (SELECT 0 UNION ALL SELECT n+1 FROM days WHERE n+1 < ${rows-3})
                    INSERT INTO habit_entries SELECT 5,date('1960-01-01','+'||n||' days'),1+n%9,100+n FROM days""")
                sql.execSQL("UPDATE sqlite_sequence SET seq=105 WHERE name='habits'")
            }
        } finally { db.close() }

        val repo = legacy()
        val owner = TrackerOwner(isolated) { repo }
        val session = repo.binding
        evidence("id").writeText(session.identity.generation.toString())
        evidence("identity").writeBytes(File(root,"working-identity-v1").readBytes())
        evidence("first").writeBytes(owner.safetyBytes())
        val first = owner.sealCurrent(null,19)
        owner.submit(session) { adjust(1,date,1) }.join()
        val image = owner.safetyBytes()
        val copy = SafetyCodec.decode(image,large)
        check(copy.entries.size == rows && copy.settings.revision == 20L && copy.sequence == 105)
        check(copy.entries.single { it.habitId == 7 }.count == 8)
        check(copy.entries.single { it.dateKey == date && it.habitId == 1 }.count == 2)
        check(copy.entries.any { it.count == 0 })
        evidence("old").writeBytes(image)
        check(owner.sealCurrent(first,20) == Checkpoint(2,20))
        if (phase != "daily") check(image.size > 65536)
        if (!phase.startsWith("segment") && phase !in listOf("full_switch","full_edit","full_metadata","full_segment")) arm(phase)
        timed("adopt") { owner.adopt(session,image,large) }
        check(!session.active && owner.view.value == null)
    }

    private suspend fun verifyOriginal() {
        check(app.getDatabasePath(name).isFile)
        // Bypass the app initializer solely to inspect the abandoned fixture.
        val db = Room.databaseBuilder(app,CandidateDatabase::class.java,name).build()
        try {
            val captured = db.withTransaction { db.openHelper.readableDatabase.captureSafety() }
            assertArrayEquals(initial,SafetyCodec.encode(captured,large))
        } finally { db.close() }
        check(RecoveryCatalog(isolated).latest() == Checkpoint(2,20))
        val seals = checkNotNull(root.listFiles()).filter { it.name.startsWith("seal-") }
        check(seals.size == 2 && seals.any { it.readBytes().contentEquals(initial) })
        check(seals.any { it.readBytes().contentEquals(evidence("first").readBytes()) })
        assertArrayEquals(evidence("xml").readBytes(),xml.readBytes())
        assertArrayEquals(evidence("identity").readBytes(),File(root,"working-identity-v1").readBytes())
    }

    private fun stored(images: List<ByteArray>, ids: List<String>) {
        check(images.size == ids.toSet().size && ids.size == images.size)
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { sql ->
            sql.rawQuery("SELECT epoch FROM head",null).use {
                check(it.count == 1 && it.moveToFirst() && it.getLong(0) == images.size.toLong())
            }
            sql.rawQuery("SELECT epoch,uuid FROM generations ORDER BY epoch",null).use {
                check(it.count == images.size)
                while(it.moveToNext()) check(it.getLong(0) == it.position + 1L && it.getString(1) == ids[it.position])
            }
            images.forEachIndexed { index, expected ->
                val out = ByteArrayOutputStream()
                sql.rawQuery("SELECT n,data FROM parts WHERE epoch=? ORDER BY n",arrayOf((index+1).toString())).use {
                    check(it.count == (expected.size+65535)/65536)
                    while(it.moveToNext()) {
                        check(it.getInt(0) == it.position)
                        out.write(it.getBlob(1))
                    }
                }
                val base = out.toByteArray()
                if (large && index == 0) assertArrayEquals(initial,base)
                if (large && index == 3) assertArrayEquals(images[1],base)
                // Independent reducer for the benchmark. No production log reader.
                val copy = SafetyCodec.decode(base,large)
                val entries = copy.entries.associateBy { it.habitId to it.dateKey }.toMutableMap()
                var revision = copy.settings.revision
                sql.rawQuery("""SELECT uuid,revision,habit,day,was,afterCount,changedAt FROM bead_changes
                    WHERE epoch=? ORDER BY revision""",arrayOf((index+1).toString())).use {
                    check(it.count == if (large) listOf(1,0,0,7)[index] else 0)
                    while (it.moveToNext()) {
                        revision++
                        check(it.getString(0) == ids[index] && it.getLong(1) == revision)
                        val key = it.getInt(2) to it.getString(3)
                        val old = entries.getValue(key)
                        check(old.count == it.getInt(4))
                        entries[key] = old.copy(count=it.getInt(5),updatedAt=it.getLong(6))
                    }
                }
                val rebuilt = SafetyCopy(copy.settings.copy(revision=revision),copy.sequence,copy.habits,entries.values.toList())
                assertArrayEquals(expected,SafetyCodec.encode(rebuilt,large))
            }
        }
    }

    private suspend fun inspect() {
        arm("off")
        val id = evidence("id").readText()
        val marker = File(root,"activation-required")
        val expected = when (phase) {
            "before" -> "legacy"
            "marker","directory","schema","first_part","transaction","full_initial" -> "blocked"
            "committed","readback","first_open" -> "managed"
            else -> error("unrecognized phase")
        }
        val existed = file.exists()
        check(existed == (phase !in listOf("before","marker","directory")))
        if (expected == "legacy") {
            check(!marker.exists() && runCatching { open() }.isFailure)
            val repo = legacy()
            try { assertArrayEquals(initial,repo.safetyBytes()) } finally { repo.close() }
        } else {
            check(marker.isFile && runCatching { legacy() }.isFailure)
            if (expected == "blocked") {
                check(runCatching { open() }.isFailure)
                if (existed) SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { sql ->
                    for (table in listOf("head","generations","parts","bead_changes")) {
                        sql.rawQuery("SELECT count(*) FROM $table",null).use { check(it.moveToFirst() && it.getLong(0)==0L) }
                    }
                }
            } else {
                val owner = open()
                check(owner.binding.identity == WorkingIdentity(UUID.fromString(id),1))
                assertArrayEquals(initial,owner.image(owner.binding))
                owner.close()
                stored(listOf(initial),listOf(id))
            }
        }
        check(file.exists() == existed)
        verifyOriginal()
        status("state=$expected original+seals+prefs+identity=exact")
    }

    private fun portable(count: Int): ByteArray {
        val color = "#%08X".format(java.util.Locale.ROOT,standardColors.first())
        val entries = ArrayList<BackupEntry>()
        entries.add(BackupEntry(42,date,1))
        for (i in 1 until count) {
            val y = 1950 + i/336
            val m = (i/28%12+1).toString().padStart(2,'0')
            val d = (i%28+1).toString().padStart(2,'0')
            entries.add(BackupEntry(42,"$y-$m-$d",i%9+1))
        }
        return BackupCodec.encode(BackupV1("2026-05-01T00:00:00Z",
            listOf(BackupHabit(42,"Imported","note",color,1,3)),entries,BackupPreferences("Ocean",false)))
    }

    private fun changedOnly(before: ByteArray, after: ByteArray, count: Int, steps: Long) {
        val a = SafetyCodec.decode(before,large)
        val b = SafetyCodec.decode(after,large)
        val touch = b.entries.single { it.habitId == 1 && it.dateKey == date }
        check(touch.count == count && touch.updatedAt > 14)
        val expected = SafetyCopy(a.settings.copy(revision=a.settings.revision+steps), a.sequence, a.habits,
            a.entries.map { if (it.habitId == 1 && it.dateKey == date) touch else it })
        assertArrayEquals(SafetyCodec.encode(expected,large),after)
    }

    private suspend fun capacity() {
        if (phase == "full_initial") {
            val failure = checkNotNull(runCatching { setup() }.exceptionOrNull())
            if (!evidence("full").exists()) throw failure
            inspect()
        } else {
            setup()
            val owner = open()
            val first = owner.binding
            val small = portable(if (phase == "full_metadata") rows else 1)
            owner.confirm(first,owner.prepareImport(first) { small.inputStream() })
            val session = owner.binding
            val old = owner.image(session)
            val ids = listOf(evidence("id").readText(),session.identity.generation.toString())
            evidence("second").writeBytes(old)
            evidence("secondId").writeText(ids[1])
            val token = if (phase == "full_switch") owner.prepareUndo(session) else null
            arm(phase)
            val result = runCatching {
                if (token != null) owner.confirm(session,token)
                else if (phase == "full_metadata") check(owner.edit(session,1,TrackerEdit.Goal(1,6)))
                else check(owner.adjust(session,1,date,1))
            }
            check(result.isFailure && !session.active)
            if (!evidence("full").exists()) throw checkNotNull(result.exceptionOrNull())
            arm("off")
            stored(listOf(initial,old), ids)
            verifyCapacity()
        }
        val observed = evidence("full").readText()
        check(observed.startsWith("SQLITE_FULL "))
        status("failure=$observed")
    }

    private suspend fun verifyCapacity() {
        arm("off")
        val owner = open()
        val id = evidence("secondId").readText()
        check(owner.binding.identity == WorkingIdentity(UUID.fromString(id),2))
        val old = evidence("second").readBytes()
        assertArrayEquals(old,owner.image(owner.binding))
        owner.close()
        stored(listOf(initial,old),listOf(evidence("id").readText(),id))
        verifyOriginal()
        status("state=managed epoch=2 unchanged")
    }

    private suspend fun scale() {
        status("begin ${memory()}")
        setup()
        val owner = timed("firstOpen") { open() }
        val first = owner.binding
        check(first.identity.generation.toString() == evidence("id").readText())
        assertArrayEquals(initial,owner.image(first))
        status("imageBytes=${initial.size} chunks=${(initial.size+65535)/65536} rows=$rows")
        timed("oneGenerationRead") { owner.image(first) }
        timed("oneGenerationAdjust") { check(owner.adjust(first,1,date,1)) }
        val edited = owner.image(first)
        changedOnly(initial,edited,3,1)
        val portable = portable(rows)
        val token = timed("stage") { owner.prepareImport(first) { portable.inputStream() } }
        timed("commit") { owner.confirm(first,token) }
        val second = owner.binding
        val incoming = owner.image(second)
        val imported = SafetyCodec.decode(incoming,true)
        check(imported.entries.size == rows && imported.habits.single().weeklyGoal == 3)
        check(imported.entries.single { it.dateKey == date }.count == 1)
        timed("undo") { owner.confirm(second,owner.prepareUndo(second)) }
        val third = owner.binding
        assertArrayEquals(edited,owner.image(third))
        timed("redo") { owner.confirm(third,owner.prepareUndo(third)) }
        val fourth = owner.binding
        assertArrayEquals(incoming,owner.image(fourth))
        timed("fourGenerationRead") { owner.image(fourth) }
        val startAllocation = allocated()
        val start = now()
        val elapsed = coroutineScope {
            List(6) { async(start=CoroutineStart.UNDISPATCHED) {
                check(owner.adjust(fourth,1,date,1))
                now()-start
            } }.awaitAll()
        }
        status("burstMs=${now()-start} allocKiB=${(allocated()-startAllocation)/1024} completionMs=${elapsed.joinToString(",")} ${memory()}")
        val after = owner.image(fourth)
        changedOnly(incoming,after,7,6)
        timed("fourGenerationDecrement") { check(owner.adjust(fourth,1,date,-1)) }
        val final = owner.image(fourth)
        changedOnly(incoming,final,6,7)
        owner.close()
        val ids = listOf(first,second,third,fourth).map { it.identity.generation.toString() }
        val images = listOf(edited,incoming,edited,final)
        stored(images,ids)
        evidence("ids").writeText(ids.joinToString(","))
        images.forEachIndexed { i, image -> evidence("epoch$i").writeBytes(image) }
        verifyOriginal()
        status("retained=4 ledgerBytes=${file.length()} ${memory()}")
    }

    private suspend fun scaleInspect() {
        val ids = evidence("ids").readText().split(",")
        val images = List(4) { evidence("epoch$it").readBytes() }
        val owner = timed("fourGenerationReopen") { open() }
        check(owner.binding.identity == WorkingIdentity(UUID.fromString(ids.last()),4))
        assertArrayEquals(images.last(),owner.image(owner.binding))
        owner.close()
        stored(images,ids)
        verifyOriginal()
        // Even though epoch 4 is free-compatible, a protected Pro-only image bars access.
        check(prefs.edit().putBoolean("premium_unlocked",false).commit())
        check(runCatching { open() }.isFailure)
        val unavailable = RecoveryEntry.review(isolated,name) as RecoveryEntry.Blocked
        check(unavailable.reason == RecoveryEntry.Reason.ACCESS)
        check(runCatching { legacy() }.isFailure)
        stored(images,ids)
        check(prefs.edit().putBoolean("premium_unlocked",true).commit())
        val restored = open()
        assertArrayEquals(images.last(),restored.image(restored.binding))
        restored.close()
        check(prefs.all == mapOf("premium_unlocked" to true,"weekly_goal_1" to 7,"unrelated" to "unchanged"))
        stored(images,ids)
        status("reopened=4 accessBlockedThenRestored=exact ${memory()}")
        val startBytes = file.length()
        val edits = open()
        val before = SafetyCodec.decode(images.last(), true)
        val start = now()
        val durations = List(8) { i ->
            val t = now()
            val command = if (i % 2 == 0) TrackerEdit.Goal(1, 4+i/2)
                else TrackerEdit.Numbers(if (i%4 == 1) !before.settings.showBeadNumbers else before.settings.showBeadNumbers)
            check(edits.edit(edits.binding, before.settings.revision+i, command))
            now()-t
        }
        val total = now()-start
        val after = edits.image(edits.binding)
        val result = SafetyCodec.decode(after,true)
        check(result.entries == before.entries && result.sequence == before.sequence)
        check(result.habits.single().weeklyGoal == 7)
        check(result.settings == before.settings.copy(revision=before.settings.revision+8))
        edits.close()
        val again = timed("editedReopen") { open() }
        assertArrayEquals(after,again.image(again.binding))
        again.close()
        verifyOriginal()
        status("metadata8Ms=$total eachMs=${durations.joinToString(",")} growthBytes=${file.length()-startBytes} ${memory()}")
    }

    // Bulk synthetic setup only. The actual boundary and timed taps always go
    // through the ordinary RecoveryOwner. No benchmark time includes this helper.
    private fun prefix(from: Int, until: Int) {
        check(from % 2 == 0 && until % 2 == 0 && until > from)
        val uuid = evidence("secondId").readText()
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            var prior = db.rawQuery("SELECT stamp FROM head WHERE epoch=2",null).use {
                check(it.moveToFirst())
                it.getString(0)
            }
            db.beginTransaction()
            try {
                val insert = db.compileStatement("INSERT INTO bead_changes VALUES(2,?,?,?,1,?,?,?,?,?)")
                val advance = db.compileStatement("UPDATE head SET stamp=? WHERE stamp=?")
                try {
                    for (i in from+1..until) {
                        val was = if (i%2 == 1) 1 else 2
                        val after = 3-was
                        val time = 1700000000000L+i
                        val body = "bead-v1|$prior|1|$date|$was|$after|$time"
                        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
                        val stamp = "2|$uuid|${1+i}|" + java.math.BigInteger(1,digest).toString(16)
                        insert.bindString(1,uuid)
                        insert.bindLong(2,1L+i)
                        insert.bindString(3,prior)
                        insert.bindString(4,date)
                        insert.bindLong(5,was.toLong())
                        insert.bindLong(6,after.toLong())
                        insert.bindLong(7,time)
                        insert.bindString(8,stamp)
                        insert.execute()
                        advance.bindString(1,stamp)
                        advance.bindString(2,prior)
                        check(advance.executeUpdateDelete() == 1)
                        prior = stamp
                    }
                } finally {
                    insert.close()
                    advance.close()
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    private suspend fun nearBoundary(): RecoveryOwner {
        setup()
        val owner = open()
        val data = portable(rows)
        owner.confirm(owner.binding, owner.prepareImport(owner.binding) { data.inputStream() })
        evidence("secondId").writeText(owner.binding.identity.generation.toString())
        evidence("second").writeBytes(owner.image(owner.binding))
        owner.close()
        prefix(0,4094)
        val ready = timed("nearOpen") { open() }
        val binding = ready.binding
        check(binding.identity.epoch == 2L)
        timed("tap4095") { check(ready.adjust(binding,1,date,1)) }
        changedOnly(evidence("second").readBytes(),ready.image(binding),2,4095)
        return ready
    }

    // Check immutable bases and all retained rows independently of the app's verifier.
    private fun audit(changes: Int, current: ByteArray) {
        val second = evidence("second").readBytes()
        val uuid = evidence("secondId").readText()
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT epoch,uuid FROM generations ORDER BY epoch",null).use {
                check(it.count==2 && it.moveToFirst() && it.getString(1)==evidence("id").readText())
                check(it.moveToNext() && it.getLong(0)==2L && it.getString(1)==uuid)
            }
            fun bytes(query: String): ByteArray {
                val out = ByteArrayOutputStream()
                db.rawQuery(query,null).use { c ->
                    while (c.moveToNext()) out.write(c.getBlob(0))
                }
                return out.toByteArray()
            }
            assertArrayEquals(initial,bytes("SELECT data FROM parts WHERE epoch=1 ORDER BY n"))
            assertArrayEquals(second,bytes("SELECT data FROM parts WHERE epoch=2 ORDER BY n"))
            val base = SafetyCodec.decode(second,large)
            fun exact(steps: Int, time: Long, count: Int): ByteArray {
                val entries = base.entries.map {
                    if (it.habitId == 1 && it.dateKey == date) it.copy(updatedAt=time,count=count) else it
                }
                return SafetyCodec.encode(SafetyCopy(base.settings.copy(revision=1L+steps),
                    base.sequence,base.habits,entries),large)
            }
            var count = 1
            var time = 0L
            db.rawQuery("""SELECT epoch,uuid,revision,habit,day,was,afterCount,changedAt
                FROM bead_changes ORDER BY revision""",null).use { c ->
                check(c.count == changes)
                while (c.moveToNext()) {
                    val i = c.position+1
                    check(c.getLong(0)==2L && c.getString(1)==uuid && c.getLong(2)==1L+i)
                    check(c.getInt(3)==1 && c.getString(4)==date && c.getInt(5)==count)
                    count = 3-count
                    check(c.getInt(6)==count)
                    time = c.getLong(7)
                    if (i <= 4094 || i in 4121..8190) check(time == 1700000000000L+i)
                    if (i%4096 == 0) {
                        val image = bytes("SELECT data FROM segment_parts WHERE epoch=2 AND revision=${i+1} ORDER BY n")
                        assertArrayEquals(exact(i,time,count),image)
                    }
                }
            }
            assertArrayEquals(exact(changes,time,count),current)
            db.rawQuery("SELECT count(DISTINCT revision) FROM segment_parts",null).use {
                check(it.moveToFirst() && it.getInt(0)==changes/4096)
            }
        }
    }

    private suspend fun inspectBoundary(changes: Int) {
        arm("off")
        val owner = timed("restart$changes") { open() }
        check(owner.binding.identity == WorkingIdentity(UUID.fromString(evidence("secondId").readText()),2L))
        val image = owner.image(owner.binding)
        owner.close()
        audit(changes,image)
        verifyOriginal()
        status("changes=$changes seals=${changes/4096} exact ${memory()}")
    }

    private suspend fun segmentMeasure() {
        val owner = nearBoundary()
        val session = owner.binding
        timed("seal4096") { check(owner.adjust(session,1,date,-1)) }
        check(owner.binding === session)
        val startAllocation = allocated()
        val start = now()
        val elapsed = coroutineScope {
            List(24) { i -> async(start=CoroutineStart.UNDISPATCHED) {
                check(owner.adjust(session,1,date,if (i%2 == 0) 1 else -1))
                now()-start
            } }.awaitAll()
        }
        status("sustainedMs=${now()-start} allocKiB=${(allocated()-startAllocation)/1024} completionMs=${elapsed.joinToString(",")} ${memory()}")
        val image = owner.image(session)
        owner.close()
        audit(4120,image)
        prefix(4120,8190)
        val again = timed("nearSecondOpen") { open() }
        val second = again.binding
        check(second.identity == session.identity && second !== session)
        check(runCatching { again.adjust(session,1,date,1) }.isFailure)
        timed("tap8191") { check(again.adjust(second,1,date,1)) }
        timed("seal8192") { check(again.adjust(second,1,date,-1)) }
        timed("tap8193") { check(again.adjust(second,1,date,1)) }
        val result = again.image(second)
        again.close()
        audit(8193,result)
        verifyOriginal()
        status("changes=8193 ledgerBytes=${file.length()} ${memory()}")
    }

    private suspend fun segmentFault() {
        val ready = nearBoundary()
        val session = ready.binding
        arm(phase)
        val failed = runCatching { ready.adjust(session,1,date,-1) }
        if (phase != "full_segment") error("missing interruption: ${failed.exceptionOrNull()?.javaClass}")
        check(failed.isFailure && !session.active)
        if (!evidence("full").exists()) throw checkNotNull(failed.exceptionOrNull())
        val observed = evidence("full").readText()
        check(observed.startsWith("SQLITE_FULL "))
        status("failure=$observed")
        inspectBoundary(4095)
    }

    private suspend fun rejectDamage() {
        // Verify both warm and cold detection, using only the disposable ledger.
        fun sql(statement: String) {
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(statement) }
        }
        check(runCatching { sql("DELETE FROM segment_parts") }.isFailure)
        val saved = file.readBytes()
        for (change in listOf(
            "DELETE FROM segment_parts WHERE revision=4097 AND n=0",
            "UPDATE segment_parts SET data=zeroblob(length(data)) WHERE revision=8193 AND n=1",
            "UPDATE segment_parts SET prior='other' WHERE revision=4097",
            "UPDATE segment_parts SET stamp='stale' WHERE revision=8193",
            "UPDATE bead_changes SET changedAt=123 WHERE revision=8",
            "UPDATE head SET stamp=(SELECT stamp FROM segment_parts WHERE revision=4097 LIMIT 1)"
        )) {
            val warm = open()
            sql("DROP TRIGGER protect_segment_parts_UPDATE")
            sql("DROP TRIGGER protect_segment_parts_DELETE")
            sql("DROP TRIGGER protect_bead_changes_UPDATE")
            sql(change)
            check(runCatching { warm.image(warm.binding) }.isFailure) { change }
            warm.close()
            val attempt = runCatching { open() }
            attempt.getOrNull()?.close()
            check(attempt.isFailure) { change }
            file.writeBytes(saved)
        }
        val again = open()
        val token = again.prepareUndo(again.binding)
        again.confirm(again.binding,token)
        check(again.binding.identity.epoch == 3L)
        assertArrayEquals(initial,again.image(again.binding))
        again.confirm(again.binding,again.prepareUndo(again.binding))
        check(again.binding.identity.epoch == 4L)
        val edited = again.image(again.binding)
        again.close()
        check(SafetyCodec.decode(edited,true).settings.revision == 8194L)
        val fresh = open()
        assertArrayEquals(edited,fresh.image(fresh.binding))
        fresh.close()
        verifyOriginal()
        status("damageRejected=6 undoRedoEpoch=4 retainedRevision=8194")
    }

    private suspend fun repairTest() {
        val cancelled = RecoveryEntry.review(isolated,name) as RecoveryEntry.Offer
        check(cancelled.habits == 2 && cancelled.archived == 1 && cancelled.dates == rows)
        cancelled.cancel()
        check(runCatching { cancelled.confirm() }.isFailure)
        inspect()
        val stale = RecoveryEntry.review(isolated,name) as RecoveryEntry.Offer
        val approved = RecoveryEntry.review(isolated,name) as RecoveryEntry.Offer
        approved.confirm()
        check(runCatching { approved.confirm() }.isFailure)
        check(runCatching { stale.confirm() }.isFailure)
        repaired()
    }

    private suspend fun repaired() {
        val ready = RecoveryEntry.review(isolated,name) as RecoveryEntry.Ready
        val owner = ready.owner
        check(owner.binding.identity == WorkingIdentity(UUID.fromString(evidence("id").readText()),1))
        assertArrayEquals(initial,owner.image(owner.binding))
        owner.close()
        verifyOriginal()
        status("explicitRepair=exact")
    }

    @Test fun reliability() = runBlocking {
        if (sandbox == null) return@runBlocking
        if (phase.startsWith("segment") || phase == "full_segment") {
            when (args.getString("mode")) {
                "measure" -> segmentMeasure()
                "inspect" -> when (phase) {
                    "segments" -> { inspectBoundary(8193); rejectDamage() }
                    "segment_done","segment_verified" -> inspectBoundary(4096)
                    else -> inspectBoundary(4095)
                }
                "capacity","pause" -> segmentFault()
                else -> error("bad mode")
            }
            return@runBlocking
        }
        when (args.getString("mode")) {
            "pause" -> {
                setup()
                open().close()
                error("barrier not reached")
            }
            "repair" -> repairTest()
            "repaired" -> repaired()
            "capacity" -> capacity()
            "measure" -> scale()
            "inspect" -> when (phase) {
                "scale","daily" -> scaleInspect()
                "full_switch","full_edit","full_metadata" -> verifyCapacity()
                else -> inspect()
            }
            else -> error("invalid host argument")
        }
    }
}
