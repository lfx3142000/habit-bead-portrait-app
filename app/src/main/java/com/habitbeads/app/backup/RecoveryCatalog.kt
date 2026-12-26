package com.habitbeads.app.backup

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import com.habitbeads.app.loadPremiumUnlocked
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// A checkpoint epoch is not an active-workspace selector. Never open a catalog on launcher startup.
internal data class Checkpoint(val epoch: Long, val revision: Long)

internal class RecoveryCatalog(private val context: Context) {
    private val root get() = context.noBackupFilesDir.canonicalFile
    private val folder get() = File(root, "recovery-v1")
    private val catalog get() = File(folder, "checkpoints.db")
    private val corruption = DatabaseErrorHandler {
        // The platform default can delete a corrupt database. Preserve all recovery evidence.
        error("Recovery catalog damaged")
    }

    private fun syncDirectory(dir: File) {
        val fd = Os.open(dir.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            check(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    private fun open(first: Boolean): SQLiteDatabase {
        if (first) {
            check(folder.mkdir())
            syncDirectory(root)
        } else {
            check(folder.canonicalFile == folder.absoluteFile && catalog.isFile &&
                catalog.canonicalFile == catalog.absoluteFile && catalog.length() > 0)
        }
        val flags = SQLiteDatabase.OPEN_READWRITE or
            (if (first) SQLiteDatabase.CREATE_IF_NECESSARY else 0)
        val db = SQLiteDatabase.openDatabase(catalog.path, null, flags, corruption)
        try {
            db.execSQL("PRAGMA synchronous=FULL")
            if (first) {
                db.execSQL("""CREATE TABLE seals(epoch INTEGER PRIMARY KEY, revision INTEGER NOT NULL,
                    image TEXT UNIQUE NOT NULL, digest BLOB NOT NULL CHECK(length(digest)=32))""")
                for (op in listOf("UPDATE","DELETE")) {
                    db.execSQL("CREATE TRIGGER immutable_$op BEFORE $op ON seals BEGIN SELECT RAISE(ABORT,'sealed'); END")
                }
                db.version = 1
                syncDirectory(folder)
            }
            check(db.version == 1)
            db.rawQuery("PRAGMA integrity_check", null).use {
                check(it.moveToFirst() && it.count == 1 && it.getString(0) == "ok")
            }
            return db
        } catch (e: Throwable) {
            db.close()
            throw e
        }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun readImage(name: String): ByteArray {
        check(Regex("seal-[a-f0-9-]{36}\\.hbsf").matches(name))
        val file = File(root, name)
        check(file.canonicalFile == file.absoluteFile && file.isFile)
        return FileInputStream(file).use {
            val stat = Os.fstat(it.fd)
            check(stat.st_nlink == 1L && stat.st_size in 1L..BackupCodec.MAX_BYTES.toLong())
            val data = ByteArray(stat.st_size.toInt())
            java.io.DataInputStream(it).readFully(data)
            check(it.read() == -1)
            data
        }
    }

    private fun inspect(db: SQLiteDatabase, paid: Boolean): Checkpoint? {
        var last: Checkpoint? = null
        db.rawQuery("SELECT epoch,revision,image,digest FROM seals ORDER BY epoch", null).use { c ->
            while (c.moveToNext()) {
                val token = Checkpoint(c.getLong(0),c.getLong(1))
                check(token.epoch == (last?.epoch ?: 0L) + 1 && token.epoch in 1L..32L)
                check(token.revision > (last?.revision ?: 0L))
                val bytes = readImage(c.getString(2))
                check(hash(bytes).contentEquals(c.getBlob(3)))
                check(SafetyCodec.decode(bytes,paid).settings.revision == token.revision)
                last = token
            }
        }
        return last
    }

    fun latest(): Checkpoint = open(false).use {
        checkNotNull(inspect(it,loadPremiumUnlocked(context)))
    }

    // Only called with the repository gate held. Null means explicit first adoption only.
    suspend fun append(expected: Checkpoint?, revision: Long, bytes: ByteArray, paid: Boolean): Checkpoint {
        check(paid == loadPremiumUnlocked(context))
        check(SafetyCodec.decode(bytes,paid).settings.revision == revision)
        check(revision > (expected?.revision ?: 0L))
        val next = Checkpoint((expected?.epoch ?: 0L) + 1, revision)
        check(next.epoch in 1L..32L)
        check(root.usableSpace >= 32L * 1024 * 1024 + 4L * bytes.size)
        if (expected != null) check(latest() == expected)
        else {
            // A missing catalog with surviving images is ambiguous, never a fresh install.
            check(!folder.exists() && checkNotNull(root.list()).none { it.startsWith("seal-") })
        }
        val image = "seal-${UUID.randomUUID()}.hbsf"
        verifyLocalImage(context,image,bytes,paid)
        syncDirectory(root)
        currentCoroutineContext().ensureActive()
        open(expected == null).use { db ->
            db.beginTransaction()
            try {
                check(inspect(db,paid) == expected)
                check(bytes.contentEquals(readImage(image)))
                db.execSQL("INSERT INTO seals VALUES(?,?,?,?)",
                    arrayOf<Any>(next.epoch,revision,image,hash(bytes)))
                check(loadPremiumUnlocked(context) == paid)
                currentCoroutineContext().ensureActive()
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        syncDirectory(folder)
        check(latest() == next)
        return next
    }
}
