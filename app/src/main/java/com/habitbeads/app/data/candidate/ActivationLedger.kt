package com.habitbeads.app.data.candidate

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.loadPremiumUnlocked
import java.io.File
import java.util.UUID

internal class Selection(val current: Generation, val rollback: Generation?)

// Synchronous calls only. A platform SQLite transaction cannot cross coroutine threads.
internal class ActivationLedger(private val context: Context, private val lease: WorkingLease) {
    private val verifier = Generation.Verifier()
    private val root = context.noBackupFilesDir.canonicalFile
    private val folder = File(root, "activation-v1")
    private val path = File(folder, "selection.db")
    private val marker = File(root, "activation-required")

    private fun sync(dir: File) {
        val fd = Os.open(dir.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    private fun guard(paid: Boolean) {
        lease.checkHeld()
        check(loadPremiumUnlocked(context) == paid)
    }

    // The marker used to be empty. Such trackers can open normally but have
    // no evidence for resuming interrupted adoption. Never infer a repair.
    private fun intent(): String {
        check(marker.isFile && marker.canonicalFile == marker && marker.length() <= 256)
        check(Os.lstat(marker.path).st_nlink == 1L)
        return marker.readText()
    }

    private fun finishEnrollment(key: String) {
        when (intent()) {
            "", "$key\ncomplete" -> return
            key -> java.io.FileOutputStream(marker,true).use {
                it.write("\ncomplete".toByteArray())
                it.fd.sync()
            }
            else -> error("Adoption identity changed")
        }
        check(intent() == "$key\ncomplete")
    }

    private fun emptySchema(db: SQLiteDatabase) {
        for (table in listOf("head","generations","parts","bead_changes","segment_parts")) {
            db.rawQuery("SELECT 1 FROM $table LIMIT 1",null).use { check(!it.moveToFirst()) }
        }
        val tables = setOf("head","generations","parts","bead_changes","segment_parts")
        val triggers = setOf("live_changes","live_segment") + (tables-"head").flatMap {
            listOf("protect_${it}_UPDATE","protect_${it}_DELETE")
        }
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger'",null).use { rows ->
            val found = mutableSetOf<String>()
            while (rows.moveToNext()) found.add(rows.getString(0))
            check(found == triggers)
        }
    }

    fun requirePending(key: String) {
        lease.checkHeld()
        check(intent() == key)
        if (!folder.exists()) return
        check(folder.canonicalFile == folder && folder.isDirectory)
        val files = checkNotNull(folder.list()).toSet()
        if (files.isEmpty()) return
        check(path.name in files && files.all { it in setOf(path.name,path.name+"-journal",path.name+"-wal",path.name+"-shm") })
        open(false).use { emptySchema(it) }
    }

    private fun open(first: Boolean, key: String? = null, resume: Boolean = false): SQLiteDatabase {
        if (first) {
            if (!resume) {
                check(!folder.exists() && marker.createNewFile())
                java.io.FileOutputStream(marker,true).use {
                    it.write(checkNotNull(key).toByteArray())
                    it.fd.sync()
                }
                sync(root)
            } else check(intent() == key)
            if (!folder.exists()) {
                check(folder.mkdir())
                sync(root)
            }
            check(checkNotNull(folder.list()).isEmpty())
        }
        check(marker.isFile && marker.canonicalFile == marker && folder.canonicalFile == folder)
        if (!first) {
            check(path.canonicalFile == path && path.isFile && path.length() > 0)
            check(Os.lstat(path.path).st_nlink == 1L)
        }
        val flags = SQLiteDatabase.OPEN_READWRITE or (if (first) SQLiteDatabase.CREATE_IF_NECESSARY else 0)
        val db = SQLiteDatabase.openDatabase(path.path, null, flags, DatabaseErrorHandler {
            error("Selection damaged")
        })
        try {
            db.execSQL("PRAGMA synchronous=FULL")
            if (first) {
                db.execSQL("CREATE TABLE head(singleton INTEGER PRIMARY KEY CHECK(singleton=1), epoch INTEGER NOT NULL, stamp TEXT NOT NULL)")
                db.execSQL("""CREATE TABLE generations(epoch INTEGER PRIMARY KEY, uuid TEXT UNIQUE NOT NULL,
                    prior TEXT NOT NULL, stamp TEXT NOT NULL)""")
                db.execSQL("""CREATE TABLE parts(epoch INTEGER NOT NULL, n INTEGER NOT NULL,
                    data BLOB NOT NULL, PRIMARY KEY(epoch,n))""")
                db.execSQL("""CREATE TABLE bead_changes(epoch INTEGER NOT NULL, uuid TEXT NOT NULL,
                    revision INTEGER NOT NULL, prior TEXT NOT NULL, habit INTEGER NOT NULL,
                    day TEXT NOT NULL, was INTEGER NOT NULL, afterCount INTEGER NOT NULL,
                    changedAt INTEGER NOT NULL, stamp TEXT NOT NULL, PRIMARY KEY(epoch,revision))""")
                db.execSQL("""CREATE TRIGGER live_changes BEFORE INSERT ON bead_changes
                    WHEN NOT EXISTS(SELECT 1 FROM head WHERE epoch=NEW.epoch AND stamp=NEW.prior)
                    BEGIN SELECT RAISE(ABORT,'stale'); END""")
                db.execSQL("""CREATE TABLE segment_parts(epoch INTEGER NOT NULL, revision INTEGER NOT NULL,
                    prior TEXT NOT NULL, stamp TEXT NOT NULL, n INTEGER NOT NULL, data BLOB NOT NULL,
                    PRIMARY KEY(epoch,revision,n))""")
                db.execSQL("""CREATE TRIGGER live_segment BEFORE INSERT ON segment_parts
                    WHEN NOT EXISTS(SELECT 1 FROM head h JOIN bead_changes b ON b.epoch=h.epoch
                        WHERE h.epoch=NEW.epoch AND b.revision=NEW.revision AND b.prior=h.stamp AND b.stamp=NEW.prior)
                    BEGIN SELECT RAISE(ABORT,'stale segment'); END""")
                for (table in listOf("generations","parts","bead_changes","segment_parts")) {
                    for (op in listOf("UPDATE","DELETE")) {
                        db.execSQL("""CREATE TRIGGER protect_${table}_$op BEFORE $op ON $table
                            BEGIN SELECT RAISE(ABORT,'protected'); END""")
                    }
                }
                db.version = 3
                sync(folder)
            }
            check(db.version == 3)
            db.rawQuery("PRAGMA integrity_check", null).use {
                check(it.moveToFirst() && it.count == 1 && it.getString(0) == "ok")
            }
            return db
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
    }

    private fun read(db: SQLiteDatabase, paid: Boolean): Selection {
        val (epoch, stamp) = db.rawQuery("SELECT epoch,stamp FROM head WHERE singleton=1", null).use {
            check(it.count == 1 && it.moveToFirst())
            it.getLong(0) to it.getString(1)
        }
        check(epoch in 1L..32L)
        var tip: Generation? = null
        var rollback: Generation? = null
        var total = 0
        var changes = 0L
        var sealedParts = 0L
        var editorParts = 0L
        val edits = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='editor_parts'",null)
            .use { it.moveToFirst() }
        db.rawQuery("SELECT epoch,uuid,prior,stamp FROM generations ORDER BY epoch", null).use { rows ->
            check(rows.count.toLong() == epoch)
            while (rows.moveToNext()) {
                val id = WorkingIdentity(UUID.fromString(rows.getString(1)), rows.getLong(0))
                check(id.epoch == rows.position + 1L && (id.epoch != 1L || id == lease.binding.identity))
                check(rows.getString(2) == (tip?.key ?: "initial"))
                if (id.epoch == 1L) {
                    val original = rows.getString(3)
                    when (intent()) {
                        "", "$original\ncomplete" -> Unit
                        original -> check(epoch == 1L && stamp == original)
                        else -> error("Mismatched enrollment")
                    }
                }
                var image = db.readParts(id.epoch)
                total += (image.size+65535)/65536
                rollback = tip
                var baseKey = rows.getString(3)
                var previous: String? = null
                var start = 0L
                fun range(end: Long): Generation {
                    val generation = verifier.read(db,id,image,paid,baseKey,
                        id.epoch == epoch && end == Long.MAX_VALUE,start,previous,end)
                    changes += generation.changeCount
                    sealedParts += generation.sealedParts
                    return generation
                }
                if (edits) db.rawQuery("""SELECT revision,prior,stamp FROM editor_parts
                    WHERE epoch=? AND n=0 ORDER BY revision""",arrayOf(id.epoch.toString())).use { cuts ->
                    while (cuts.moveToNext()) {
                        val end = cuts.getLong(0)
                        val old = range(end)
                        check(end == old.revision+1 && cuts.getString(1) == old.key)
                        previous = old.key
                        start = end
                        baseKey = cuts.getString(2)
                        image = db.readParts(id.epoch,end,edit=true) { part ->
                            check(part.getType(3) == android.database.Cursor.FIELD_TYPE_INTEGER &&
                                part.getLong(3) == end && part.getType(4) == android.database.Cursor.FIELD_TYPE_STRING &&
                                part.getString(4) == previous && part.getType(5) == android.database.Cursor.FIELD_TYPE_STRING &&
                                part.getString(5) == baseKey)
                        }
                        editorParts += (image.size+65535)/65536
                    }
                }
                tip = range(Long.MAX_VALUE)
            }
        }
        db.rawQuery("SELECT count(*) FROM parts", null).use { check(it.moveToFirst() && it.getLong(0) == total.toLong()) }
        db.rawQuery("SELECT count(*) FROM bead_changes", null).use { check(it.moveToFirst() && it.getLong(0) == changes) }
        db.rawQuery("SELECT count(*) FROM segment_parts", null).use { check(it.moveToFirst() && it.getLong(0) == sealedParts) }
        if (edits) db.rawQuery("SELECT count(*) FROM editor_parts",null).use {
            check(it.moveToFirst() && it.getLong(0) == editorParts)
        }
        return Selection(checkNotNull(tip).also { check(it.key == stamp) }, rollback)
    }

    fun selected(paid: Boolean): Selection {
        guard(paid)
        return open(false).use { snapshot ->
            snapshot.beginTransaction()
            try {
                val verified = read(snapshot,paid)
                guard(paid)
                snapshot.setTransactionSuccessful()
                verified
            } finally { snapshot.endTransaction() }
        }
    }

    fun commit(expected: Generation?, next: Generation, paid: Boolean, resume: Boolean = false, checkActive: () -> Unit) {
        guard(paid)
        check(root.usableSpace >= 32L * 1024 * 1024 + 4L * next.baseSize) { "Insufficient private storage for safe logging" }
        check(next.id.epoch in 1L..32L)
        checkActive()
        if (resume) {
            check(expected == null)
            requirePending(next.key)
        }
        if (expected != null && expected.id.epoch == 1L && intent() == expected.key) {
            check(selected(paid).current.key == expected.key)
            finishEnrollment(expected.key)
        }
        open(expected == null && (!resume || !path.exists()), next.key, resume).use { db ->
            db.beginTransaction()
            try {
                if (expected == null) check(next.id == lease.binding.identity)
                else check(read(db, paid).current.key == expected.key)
                if (resume) emptySchema(db)
                val epoch = next.id.epoch
                if (expected != null && next.id == expected.id) {
                    next.append(db,expected,paid)
                } else {
                    check(epoch == (expected?.id?.epoch ?: 0L) + 1 && next.changeCount == 0L)
                    db.execSQL("INSERT INTO generations VALUES(?,?,?,?)",
                        arrayOf<Any>(epoch, next.id.generation.toString(), expected?.key ?: "initial", next.key))
                    val image = next.bytes
                    for (offset in image.indices step 65536) {
                        val part = image.copyOfRange(offset, minOf(offset + 65536, image.size))
                        db.execSQL("INSERT INTO parts VALUES(?,?,?)", arrayOf<Any>(epoch, offset / 65536, part))
                    }
                }
                if (expected == null) db.execSQL("INSERT INTO head VALUES(1,?,?)", arrayOf<Any>(epoch,next.key))
                else db.execSQL("UPDATE head SET epoch=?,stamp=? WHERE singleton=1 AND stamp=?",
                    arrayOf<Any>(epoch,next.key,expected.key))
                check(read(db, paid).current.key == next.key)
                guard(paid)
                checkActive()
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        sync(folder)
        check(selected(paid).current.key == next.key)
        if (expected == null) finishEnrollment(next.key)
    }

    companion object {
        fun requireUnmanaged(context: Context) {
            val names = checkNotNull(context.noBackupFilesDir.list())
            check("activation-v1" !in names && "activation-required" !in names)
        }
    }
}
