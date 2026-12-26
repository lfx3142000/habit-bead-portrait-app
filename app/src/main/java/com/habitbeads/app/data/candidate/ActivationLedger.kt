package com.habitbeads.app.data.candidate

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.loadPremiumUnlocked
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

// Each identity owns a complete image. Only the tip can change. Advancing head
// seals the former tip and binds its exact revision and digest to the new row.
internal class Generation private constructor(
    val id: WorkingIdentity, val bytes: ByteArray, val revision: Long, private val digest: String
) {
    constructor(id: WorkingIdentity, bytes: ByteArray, paid: Boolean) :
        this(id, bytes, SafetyCodec.decode(bytes, paid).settings.revision, hash(bytes))

    val key = "${id.epoch}|${id.generation}|$revision|$digest"

    // Scoped to one leased ledger. Only memoize the deterministic HBSF validation
    // result. Always reread and hash every byte, never trust a stored stamp.
    class Verifier {
        private class Proof(val id: WorkingIdentity, val digest: String, val paid: Boolean, val revision: Long)
        private val proofs = mutableMapOf<Long, Proof>()

        fun read(id: WorkingIdentity, bytes: ByteArray, paid: Boolean): Generation {
            check(id.epoch in 1L..32L)
            val digest = hash(bytes)
            val previous = proofs[id.epoch]
            val revision = if (previous != null && previous.id == id &&
                previous.digest == digest && previous.paid == paid) {
                previous.revision
            } else {
                SafetyCodec.decode(bytes, paid).settings.revision.also {
                    proofs[id.epoch] = Proof(id, digest, paid, it)
                }
            }
            return Generation(id, bytes, revision, digest)
        }
    }

    companion object {
        private fun hash(bytes: ByteArray) =
            java.math.BigInteger(1, MessageDigest.getInstance("SHA-256").digest(bytes)).toString(16)
    }
}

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

    private fun open(first: Boolean): SQLiteDatabase {
        if (first) {
            check(!folder.exists() && marker.createNewFile())
            sync(root)
            check(folder.mkdir())
            sync(root)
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
                for (table in listOf("generations","parts")) {
                    for (op in listOf("UPDATE","DELETE")) {
                        db.execSQL("""CREATE TRIGGER protect_${table}_$op BEFORE $op ON $table
                            WHEN OLD.epoch != (SELECT epoch FROM head)
                            BEGIN SELECT RAISE(ABORT,'protected'); END""")
                    }
                }
                db.version = 1
                sync(folder)
            }
            check(db.version == 1)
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
        db.rawQuery("SELECT epoch,uuid,prior,stamp FROM generations ORDER BY epoch", null).use { rows ->
            check(rows.count.toLong() == epoch)
            while (rows.moveToNext()) {
                val id = WorkingIdentity(UUID.fromString(rows.getString(1)), rows.getLong(0))
                check(id.epoch == rows.position + 1L && (id.epoch != 1L || id == lease.binding.identity))
                check(rows.getString(2) == (tip?.key ?: "initial"))
                val out = ByteArrayOutputStream()
                db.rawQuery("SELECT n,data FROM parts WHERE epoch=? ORDER BY n", arrayOf(id.epoch.toString())).use { parts ->
                    while (parts.moveToNext()) {
                        check(parts.getLong(0) == parts.position.toLong())
                        val part = parts.getBlob(1)
                        check(part.size in 1..65536 && out.size() <= BackupCodec.MAX_BYTES - part.size)
                        out.write(part)
                        total++
                    }
                }
                rollback = tip
                tip = verifier.read(id, out.toByteArray(), paid).also { check(it.key == rows.getString(3)) }
            }
        }
        db.rawQuery("SELECT count(*) FROM parts", null).use { check(it.moveToFirst() && it.getLong(0) == total.toLong()) }
        return Selection(checkNotNull(tip).also { check(it.key == stamp) }, rollback)
    }

    fun selected(paid: Boolean): Selection {
        guard(paid)
        return open(false).use { read(it, paid) }.also { guard(paid) }
    }

    fun commit(expected: Generation?, next: Generation, paid: Boolean, checkActive: () -> Unit) {
        guard(paid)
        check(root.usableSpace >= 32L * 1024 * 1024 + 4L * next.bytes.size)
        check(next.id.epoch in 1L..32L)
        checkActive()
        open(expected == null).use { db ->
            db.beginTransaction()
            try {
                if (expected == null) check(next.id == lease.binding.identity)
                else check(read(db, paid).current.key == expected.key)
                val epoch = next.id.epoch
                if (expected != null && next.id == expected.id) {
                    check(next.revision == expected.revision + 1)
                    db.execSQL("DELETE FROM parts WHERE epoch=?", arrayOf<Any>(epoch))
                    db.execSQL("UPDATE generations SET stamp=? WHERE epoch=?", arrayOf<Any>(next.key, epoch))
                } else {
                    check(epoch == (expected?.id?.epoch ?: 0L) + 1)
                    db.execSQL("INSERT INTO generations VALUES(?,?,?,?)",
                        arrayOf<Any>(epoch, next.id.generation.toString(), expected?.key ?: "initial", next.key))
                }
                for (offset in next.bytes.indices step 65536) {
                    val part = next.bytes.copyOfRange(offset, minOf(offset + 65536, next.bytes.size))
                    db.execSQL("INSERT INTO parts VALUES(?,?,?)", arrayOf<Any>(epoch, offset / 65536, part))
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
    }

    companion object {
        fun requireUnmanaged(context: Context) {
            val names = checkNotNull(context.noBackupFilesDir.list())
            check("activation-v1" !in names && "activation-required" !in names)
        }
    }
}
