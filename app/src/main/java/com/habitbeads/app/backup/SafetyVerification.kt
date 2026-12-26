package com.habitbeads.app.backup

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.room.withTransaction
import com.habitbeads.app.data.candidate.CandidateDatabase
import com.habitbeads.app.data.candidate.captureSafety
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Single-use capability. Never saved or converted to a replacement authorization.
internal class SafetyAttempt(
    val review: RestoreReview,
    private val action: suspend (String) -> Unit
) {
    private val consumed = AtomicBoolean()
    private val cancelled = AtomicBoolean()
    fun cancel() {
        cancelled.set(true)
        consumed.set(true)
    }
    suspend fun saveNew(name: String) {
        check(consumed.compareAndSet(false, true))
        action(name)
        check(!cancelled.get())
    }
}

// Only direct children of the private no-backup directory. No provider or path from a URI.
internal suspend fun verifyLocalImage(context: Context, name: String, bytes: ByteArray, paid: Boolean) {
    require(name.matches(Regex("[a-zA-Z0-9_-]{1,64}\\.hbsf")))
    val path = File(context.noBackupFilesDir, name).absolutePath
    val flags = OsConstants.O_NOFOLLOW or
        (if (android.os.Build.VERSION.SDK_INT >= 27) OsConstants.O_CLOEXEC else 0)
    var identity: android.system.StructStat? = null
    val checked = writeAndCheck(bytes, {
        val fd = Os.open(path, flags or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY, 384)
        try {
            identity = Os.fstat(fd)
            object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    check(Os.write(fd, b, off, len) == len)
                }
                override fun close() {
                    try { Os.fsync(fd) } finally { Os.close(fd) }
                }
            }
        } catch (e: Exception) {
            Os.close(fd)
            throw e
        }
    }, {
        val fd = Os.open(path, flags or OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0)
        try {
            val actual = Os.fstat(fd)
            val expected = checkNotNull(identity)
            check(actual.st_dev == expected.st_dev && actual.st_ino == expected.st_ino &&
                actual.st_nlink == 1L && actual.st_size == bytes.size.toLong() &&
                OsConstants.S_ISREG(actual.st_mode))
            object : InputStream() {
                override fun read(): Int {
                    val b = ByteArray(1)
                    return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    if (len == 0) 0 else Os.read(fd, b, off, len).let { if (it == 0) -1 else it }
                override fun close() = Os.close(fd)
            }
        } catch (e: Exception) {
            Os.close(fd)
            throw e
        }
    })
    reconstruct(context, checked, paid).close()
    currentCoroutineContext().ensureActive()
}

internal suspend fun writeAndCheck(
    expected: ByteArray, create: () -> OutputStream, reopen: () -> InputStream
): ByteArray = withContext(Dispatchers.IO) {
    require(expected.size in 1..BackupCodec.MAX_BYTES)
    ensureActive()
    create().use { out ->
        var offset = 0
        while (offset < expected.size) {
            ensureActive()
            val count = minOf(32768, expected.size - offset)
            out.write(expected, offset, count)
            offset += count
        }
    }
    ensureActive()
    val actual = ByteArray(expected.size)
    reopen().use { input ->
        var offset = 0
        while (offset < actual.size) {
            ensureActive()
            val count = input.read(actual, offset, minOf(32768, actual.size - offset))
            check(count > 0)
            offset += count
        }
        check(input.read() == -1 && expected.contentEquals(actual))
    }
    actual
}

// This function cannot accept an existing DB handle or file name.
internal suspend fun reconstruct(context: Context, bytes: ByteArray, paid: Boolean): CandidateDatabase {
    val copy = SafetyCodec.decode(bytes, paid)
    val scratch = androidx.room.Room.inMemoryDatabaseBuilder(context, CandidateDatabase::class.java).build()
    try {
        scratch.withTransaction {
            val sql = scratch.openHelper.writableDatabase
            for (h in copy.habits) sql.execSQL("INSERT INTO habits VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(h.id,h.name,h.subtitle,h.colorArgb,h.target,h.displayOrder,
                    if (h.isArchived) 1 else 0,h.createdAt,h.updatedAt,h.weeklyGoal))
            sql.compileStatement("INSERT INTO habit_entries VALUES(?,?,?,?)").use { insert ->
                val job = currentCoroutineContext()
                for (e in copy.entries) {
                    job.ensureActive()
                    insert.bindLong(1,e.habitId.toLong())
                    insert.bindString(2,e.dateKey)
                    insert.bindLong(3,e.count.toLong())
                    insert.bindLong(4,e.updatedAt)
                    insert.executeInsert()
                }
            }
            val s = copy.settings
            sql.execSQL("INSERT INTO tracker_settings VALUES(?,?,?,?,?,?)",
                arrayOf<Any>(s.id,s.theme,if (s.showBeadNumbers) 1 else 0,
                    if (s.initialized) 1 else 0,if (s.legacyImported) 1 else 0,s.revision))
            sql.execSQL("DELETE FROM sqlite_sequence WHERE name='habits'")
            copy.sequence?.let { sql.execSQL("INSERT INTO sqlite_sequence VALUES('habits',?)", arrayOf<Any>(it)) }
        }
        val recaptured = scratch.withTransaction { scratch.openHelper.readableDatabase.captureSafety() }
        check(bytes.contentEquals(SafetyCodec.encode(recaptured, paid)))
        return scratch
    } catch (failure: Throwable) {
        scratch.close()
        throw failure
    }
}
