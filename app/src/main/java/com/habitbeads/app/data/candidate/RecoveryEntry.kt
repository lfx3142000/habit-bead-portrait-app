package com.habitbeads.app.data.candidate

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import com.habitbeads.app.backup.RecoveryAccessRequired
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.backup.reconstruct
import com.habitbeads.app.loadPremiumUnlocked
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Internal entry point for an already enrolled tracker. Never handles first launch.
// Keep an interrupted adoption offer in memory only. Cancel is the default.
internal sealed class RecoveryEntry {
    class Ready(val owner: RecoveryOwner) : RecoveryEntry()
    class Blocked(val reason: Reason) : RecoveryEntry()

    enum class Reason(val message: String) {
        ACCESS("A retained tracker requires access. Check access and try again. Your trackers are still on this device."),
        BUSY("This tracker is already open. Close the other session and try again."),
        UNKNOWN("This tracker could not be verified. Keep the app installed and do not clear its data. No backup was applied.")
    }

    class Offer internal constructor(val habits: Int, val archived: Int, val dates: Int,
                                     private val action: suspend () -> Unit) : RecoveryEntry() {
        val message = "Setup stopped before any tracker was selected. Finish setup with the verified original on this device?"
        private val used = AtomicBoolean()
        fun cancel() { used.set(true) }
        suspend fun confirm() {
            check(used.compareAndSet(false,true))
            action()
        }
    }

    companion object {
        private suspend fun inspect(app: Context, name: String, paid: Boolean, expected: String?): Offer =
            withContext(Dispatchers.IO) {
                check(loadPremiumUnlocked(app) == paid)
                val lease = WorkingLease.acquire(app,name)
                try {
                    val ledger = ActivationLedger(app,lease)
                    val intent = File(app.noBackupFilesDir,"activation-required")
                    check(intent.length() in 1L..256L && '\n' !in intent.readText())
                    val path = app.applicationContext.getDatabasePath(name)
                    check(path.isFile && path.length() > 0 && Os.lstat(path.path).st_nlink == 1L &&
                        android.system.OsConstants.S_ISREG(Os.lstat(path.path).st_mode))
                    val copy = SQLiteDatabase.openDatabase(path.path,null,SQLiteDatabase.OPEN_READONLY,
                        DatabaseErrorHandler { error("Original damaged") }).use { it.originalImage() }
                    val bytes = SafetyCodec.encode(copy,paid)
                    val source = Generation(lease.binding.identity,bytes,paid)
                    val key = source.key
                    ledger.requirePending(key)
                    reconstruct(app,bytes,paid).close()
                    check(loadPremiumUnlocked(app) == paid)
                    val job = currentCoroutineContext()
                    job.ensureActive()
                    if (expected != null) {
                        check(key == expected)
                        ledger.commit(null,source,paid,resume=true) { job.ensureActive() }
                    }
                    val archived = copy.habits.count { it.isArchived }
                    Offer(copy.habits.size-archived,archived,copy.entries.size) {
                        inspect(app,name,paid,key)
                    }
                } finally { lease.release() }
            }

        suspend fun review(app: Context, name: String): RecoveryEntry {
            return try {
                withContext(Dispatchers.IO) {
                    val root = app.noBackupFilesDir
                    check(File(root,"working-identity-v1").isFile && File(root,"activation-required").isFile)
                }
                try {
                    Ready(RecoveryOwner.open(app,name))
                } catch (e: Exception) {
                    when (e) {
                        is CancellationException, is OwnerBusy, is RecoveryAccessRequired -> throw e
                        else -> inspect(app,name,loadPremiumUnlocked(app),null)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryAccessRequired) {
                Blocked(Reason.ACCESS)
            } catch (_: OwnerBusy) {
                Blocked(Reason.BUSY)
            } catch (_: Exception) {
                Blocked(Reason.UNKNOWN)
            }
        }
    }
}
