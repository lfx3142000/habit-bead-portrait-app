package com.habitbeads.app.data.candidate

import android.content.Context
import androidx.room.withTransaction
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.BackupV1
import com.habitbeads.app.backup.SafetyCodec
import com.habitbeads.app.backup.SafetyCopy
import com.habitbeads.app.backup.reconstruct
import com.habitbeads.app.backup.toBackup
import com.habitbeads.app.data.HabitEntryEntity
import com.habitbeads.app.loadPremiumUnlocked
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Internal protocol only. No URI, picker, automatic adoption or launcher caller.
internal class RecoveryOwner private constructor(
    private val context: Context,
    private val lease: WorkingLease,
    private val ledger: ActivationLedger,
    initial: Generation
) {
    class Summary(val active: Int, val archived: Long, val records: Long)
    class Confirmation internal constructor(val target: WorkingIdentity, val undo: Boolean,
                                            val current: Summary, val next: Summary)
    private suspend fun summary(db: CandidateDatabase): Summary {
        val dao = db.candidateDao()
        return Summary(dao.active().size,dao.archivedCount(),dao.historyCount())
    }
    private class Pending(
        val token: Confirmation, val source: String, val target: Generation,
        val paid: Boolean, val rollback: String?
    )

    private val queue = Mutex()
    private var pending: Pending? = null
    private var key = initial.key
    private var closed = false
    @Volatile var binding = WorkingSession(initial.id)
        private set

    companion object {
        suspend fun open(context: Context, name: String): RecoveryOwner {
            var acquired: WorkingLease? = null
            return try {
                withContext(Dispatchers.IO) {
                    val lease = WorkingLease.acquire(context, name).also { acquired = it }
                    val ledger = ActivationLedger(context, lease)
                    val paid = loadPremiumUnlocked(context)
                    val selected = ledger.selected(paid)
                    reconstruct(context, selected.current.bytes, paid).close()
                    selected.rollback?.let { reconstruct(context, it.bytes, paid).close() }
                    ensureActive()
                    check(loadPremiumUnlocked(context) == paid)
                    RecoveryOwner(context, lease, ledger, selected.current)
                }
            } catch (failure: Throwable) {
                acquired?.release()
                throw failure
            }
        }
    }

    private suspend fun <T> serialized(expected: WorkingSession, block: suspend (Boolean) -> T) =
        queue.withLock {
            check(!closed && expected === binding && expected.active)
            withContext(Dispatchers.IO) { block(loadPremiumUnlocked(context)) }
        }

    private fun selected(paid: Boolean) = ledger.selected(paid).also {
        check(it.current.id == binding.identity && it.current.key == key)
    }

    suspend fun image(expected: WorkingSession) = serialized(expected) { selected(it).current.bytes }

    suspend fun prepareImport(expected: WorkingSession, source: () -> InputStream) = serialized(expected) { paid ->
        pending = null
        val before = selected(paid)
        val portable = source().use { BackupCodec.decode(it) }
        val canonical = BackupCodec.encode(portable.copy(habits = portable.habits.map {
            it.copy(colorArgb = it.colorArgb.uppercase(java.util.Locale.ROOT))
        }))
        val copy = BackupCodec.decode(canonical.inputStream()).toImage()
        prepare(before, SafetyCodec.encode(copy, paid), paid, canonical)
    }

    suspend fun prepareUndo(expected: WorkingSession) = serialized(expected) { paid ->
        pending = null
        val before = selected(paid)
        prepare(before, checkNotNull(before.rollback).bytes, paid, null)
    }

    private suspend fun prepare(before: Selection, bytes: ByteArray, paid: Boolean, portable: ByteArray?): Confirmation {
        val epoch = before.current.id.epoch + 1
        check(epoch <= 32)
        val target = Generation(WorkingIdentity(UUID.randomUUID(), epoch), bytes, paid)
        // Rebuild separately. Check both exact internal recapture and normalized portable meaning.
        val clone = reconstruct(context, bytes, paid)
        val incoming = try {
            if (portable != null) {
                val state = clone.withTransaction {
                    CandidateState(clone.candidateDao().active(), clone.candidateDao().history(),
                        clone.initializationDao().settings())
                }
                val stamp = BackupCodec.decode(portable.inputStream()).exportedAt
                check(BackupCodec.encode(state.toBackup().copy(exportedAt = stamp)).contentEquals(portable))
            }
            summary(clone)
        } finally { clone.close() }
        val original = reconstruct(context, before.current.bytes, paid)
        val current = try { summary(original) } finally { original.close() }
        currentCoroutineContext().ensureActive()
        check(selected(paid).current.key == before.current.key)
        return Confirmation(target.id,portable == null,current,incoming).also {
            pending = Pending(it, before.current.key, target, paid, before.rollback?.key)
        }
    }

    suspend fun cancel(token: Confirmation) = queue.withLock {
        if (pending?.token === token) pending = null
    }

    suspend fun confirm(expected: WorkingSession, token: Confirmation) = serialized(expected) { paid ->
        val proposal = checkNotNull(pending)
        check(proposal.token === token)
        pending = null
        check(paid == proposal.paid)
        val before = selected(paid)
        check(before.current.key == proposal.source && before.rollback?.key == proposal.rollback)
        persist(before.current, proposal.target, paid)
    }

    // Keep normal and destructive editor commands out of the launcher until
    // all callers carry this same immutable review identity and revision.
    suspend fun edit(expected: WorkingSession, revision: Long, command: TrackerEdit): Boolean {
        val access = loadPremiumUnlocked(context)
        return serialized(expected) { paid ->
            pending = null
            check(access == paid)
            val before = selected(paid).current
            check(before.revision == revision) { "Refresh the tracker before editing" }
            val changed = CandidateRepository.editedClone(context,lease,before.bytes,paid,command)
                ?: return@serialized false
            val next = before.edited(changed,paid)
            reconstruct(context,changed,paid).close()
            persist(before,next,paid)
            true
        }
    }

    // Bind access at submission. The serialized command derives its expected
    // revision from the last acknowledged head, including earlier queued taps.
    suspend fun adjust(expected: WorkingSession, id: Int, date: String, delta: Int): Boolean {
        val access = loadPremiumUnlocked(context)
        return serialized(expected) { paid ->
            pending = null
            check(access == paid)
            val before = selected(paid).current
            val changed = before.adjust(id,date,delta)
            if (changed != null) persist(before,changed,paid)
            changed != null
        }
    }

    private suspend fun persist(before: Generation, after: Generation, paid: Boolean) {
        val job = currentCoroutineContext()
        try {
            ledger.commit(before, after, paid) { job.ensureActive() }
            key = after.key
            if (before.id != after.id) {
                binding.invalidate()
                binding = WorkingSession(after.id)
            }
        } catch (failure: Throwable) {
            // The commit outcome may be uncertain. Reopen from disk, never retry here.
            retire()
            throw failure
        }
    }

    private fun retire() {
        if (!closed) {
            closed = true
            pending = null
            try { binding.invalidate() } finally { lease.release() }
        }
    }

    suspend fun close() = withContext(NonCancellable) { queue.withLock { retire() } }
}

// Input is canonicalized first. File references become generation-local IDs in display order.
private fun BackupV1.toImage(): SafetyCopy {
    val now = System.currentTimeMillis()
    val habits = habits.mapIndexed { index, h ->
        check(h.ref == index + 1)
        CandidateHabit(h.ref, h.name, h.subtitle, h.colorArgb.drop(1).toLong(16).toInt(),
            h.target, index, false, now, now, h.weeklyGoal)
    }
    val history = entries.map { HabitEntryEntity(it.habitRef, it.date, it.count, now) }
    return SafetyCopy(TrackerSettings(1, preferences.theme, preferences.showBeadNumbers, true, true, 1),
        habits.size.takeIf { it > 0 }, habits, history)
}
