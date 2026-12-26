package com.habitbeads.app.data.candidate

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.security.MessageDigest
import java.util.UUID

// The only supported workspace is the existing tracker. Its initial epoch is independent
// of checkpoint count and Room revision. A future activation must use a new binding.
internal data class WorkingIdentity(val generation: UUID, val epoch: Long)

// Reference identity is intentional. Reopening even the same generation retires all callbacks.
internal class WorkingSession(val identity: WorkingIdentity) {
    val nonce = UUID.randomUUID()
    @Volatile var active = true
        private set
    private val retire = mutableListOf<() -> Unit>()

    @Synchronized fun observeClose(action: () -> Unit) {
        if (active) retire.add(action) else action()
    }

    @Synchronized fun publish(action: () -> Unit) {
        if (active) action()
    }

    @Synchronized fun invalidate() {
        active = false
        retire.forEach { it() }
        retire.clear()
    }
}

internal class OwnerBusy : IllegalStateException("Tracker already open")

internal class WorkingLease private constructor(
    private val file: File,
    private val handle: RandomAccessFile,
    private val lock: FileLock,
    val binding: WorkingSession
) {
    fun checkHeld() {
        check(binding.active && lock.isValid)
        val fd = Os.fstat(handle.fd)
        val path = Os.lstat(file.path)
        check(OsConstants.S_ISREG(path.st_mode) && fd.st_nlink == 1L &&
            path.st_dev == fd.st_dev && path.st_ino == fd.st_ino)
    }

    fun release() = synchronized(held) {
        try {
            binding.invalidate()
        } finally {
            handle.close()
            held.remove(file)
        }
        Unit
    }

    companion object {
        // POSIX locks can be dropped when another descriptor for that inode closes
        // in the same process. Reject local contention before opening a second descriptor.
        private val held = mutableSetOf<File>()

        fun acquire(context: Context, name: String): WorkingLease = synchronized(held) {
            val root = context.noBackupFilesDir.canonicalFile
            val file = File(root, "working-owner.lock")
            if (!held.add(file)) throw OwnerBusy()
            try {
                check(file.canonicalFile == file)
                val handle = RandomAccessFile(file, "rw")
                try {
                    val lock = handle.channel.tryLock() ?: throw OwnerBusy()
                    val session = WorkingSession(identity(root, name))
                    WorkingLease(file, handle, lock, session).also { it.checkHeld() }
                } catch (failure: Throwable) {
                    handle.close()
                    throw failure
                }
            } catch (failure: Throwable) {
                held.remove(file)
                throw failure
            }
        }

        private fun identity(root: File, name: String): WorkingIdentity {
            require(name.matches(Regex("[a-zA-Z0-9._-]{1,128}")))
            val file = File(root, "working-identity-v1")
            check(file.canonicalFile == file)
            val record = AtomicFile(file)
            if (!file.exists() && !File(root, file.name + ".bak").exists()) {
                val body = "1|$name|${UUID.randomUUID()}|1".toByteArray()
                val out = record.startWrite()
                try {
                    out.write(body)
                    out.write(MessageDigest.getInstance("SHA-256").digest(body))
                    out.fd.sync()
                    record.finishWrite(out)
                } catch (failure: Throwable) {
                    record.failWrite(out)
                    throw failure
                }
            }
            val data = record.openRead().use {
                check(it.channel.size() in 70L..256L)
                it.readBytes()
            }
            val body = data.copyOf(data.size - 32)
            check(MessageDigest.getInstance("SHA-256").digest(body)
                .contentEquals(data.copyOfRange(body.size, data.size)))
            val parts = body.toString(Charsets.UTF_8).split('|')
            check(parts.size == 4 && parts[0] == "1" && parts[1] == name && parts[3] == "1")
            return WorkingIdentity(UUID.fromString(parts[2]), 1)
        }
    }
}
