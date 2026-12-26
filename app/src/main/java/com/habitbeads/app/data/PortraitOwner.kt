package com.habitbeads.app.data

import android.content.Context
import com.habitbeads.app.backup.*
import com.habitbeads.app.data.candidate.*
import com.habitbeads.app.loadPremiumUnlocked
import java.io.InputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// A preview is a one-use capability. Neither the file nor its URI survives process death.
internal class Preview(val view: TrackerView, val comparison: RestoreReview?,
                       val back: RecoveryOwner.Confirmation?, val allowed: Boolean)

// One process queue owns both sides of the handoff. Nothing in the UI receives a writer.
internal class PortraitOwner(private val app: Context) {
    private val name = "habit_beads.db"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = Mutex()
    private var original: CandidateRepository? = null
    private var managed: RecoveryOwner? = null
    private val current = MutableStateFlow<TrackerView?>(null)
    val view = current.asStateFlow()
    private val problem = MutableStateFlow<String?>(null)
    val error = problem.asStateFlow()
    private val setup = MutableStateFlow<RecoveryEntry.Offer?>(null)
    val offer = setup.asStateFlow()
    private class Pending(val token: Preview, val source: ByteArray, val input: ByteArray?)
    private var pending: Pending? = null

    private suspend fun <T> ordered(work: suspend () -> T): T =
        withContext(Dispatchers.Main.immediate) {
            queue.withLock { withContext(Dispatchers.IO) { work() } }
        }

    private fun paid() = loadPremiumUnlocked(app)
    private fun binding() = original?.binding ?: checkNotNull(managed).binding
    private fun requireCurrent(v: TrackerView, exact: Boolean = true) {
        check(v.binding.active && v.binding === binding() && v.premium == paid())
        if (exact) check(v.revision == current.value?.revision)
    }

    private suspend fun image() = original?.safetyBytes() ?: checkNotNull(managed).image(binding())

    private fun active(copy: SafetyCopy): CandidateState {
        val rows = copy.habits.filterNot { it.isArchived }.sortedWith(compareBy({ it.displayOrder }, { it.id }))
        val ids = rows.mapTo(hashSetOf()) { it.id }
        return CandidateState(rows, copy.entries.filter { it.habitId in ids && it.count > 0 }, copy.settings)
    }

    private suspend fun state() = original?.state() ?: active(SafetyCodec.decode(image(), paid()))

    private suspend fun publish() {
        val session = binding()
        val access = paid()
        val next = TrackerView(state(), access, session)
        check(session.active && access == paid())
        if (current.value?.binding !== session) session.observeClose {
            if (current.value?.binding === session) current.value = null
        }
        session.publish { current.value = next }
    }

    private suspend fun stop(message: String) {
        pending = null
        current.value = null
        problem.value = message
        managed?.close()
        managed = null
        original?.close()
        original = null
    }

    private suspend fun start() {
        problem.value = null
        val names = checkNotNull(app.noBackupFilesDir.list())
        if ("activation-required" in names || "activation-v1" in names) {
            when (val entry = RecoveryEntry.review(app, name)) {
                is RecoveryEntry.Blocked -> { problem.value = entry.reason.message; return }
                is RecoveryEntry.Offer -> { setup.value = entry; return }
                is RecoveryEntry.Ready -> managed = entry.owner
            }
        } else {
            original = CandidateRepository.open(app, name,
                app.getSharedPreferences("habit_beads_preferences", Context.MODE_PRIVATE))
        }
        publish()
    }

    private suspend fun guardedOpen(action: suspend () -> Unit) {
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (_: RecoveryAccessRequired) { stop(RecoveryEntry.Reason.ACCESS.message) }
        catch (_: Exception) { stop("Unable to verify the tracker. Keep the app installed and check storage and access. Reopen to check the saved selection.") }
    }

    init { retry() }

    fun retry() = scope.launch {
        ordered { if (current.value == null && setup.value == null) guardedOpen { start() } }
    }

    fun finishSetup(expected: RecoveryEntry.Offer, accept: Boolean) = scope.launch {
        ordered {
            if (setup.value !== expected) return@ordered
            setup.value = null
            if (accept) guardedOpen { expected.confirm(); start() }
            else {
                expected.cancel()
                problem.value = "Setup paused. The original is still on this device."
            }
        }
    }

    fun resume() = scope.launch {
        ordered {
            val shown = current.value ?: return@ordered
            if (shown.premium != paid()) guardedOpen {
                stop("Access changed. Check the saved tracker.")
                start()
            }
        }
    }

    fun dismissError() { if (current.value != null) problem.value = null }

    private fun change(v: TrackerView, exact: Boolean, action: suspend () -> Unit) = scope.launch {
        ordered {
            if (current.value?.binding !== v.binding || !v.binding.active) return@ordered
            try {
                requireCurrent(v, exact)
                discard()
                action()
                publish()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (!v.binding.active || paid() != v.premium) {
                    stop("The change could not be verified. Check access and reopen the saved tracker before editing.")
                } else {
                    problem.value = "Could not save this change. Check your tracker, access and storage space."
                }
            }
        }
    }

    fun edit(v: TrackerView, edit: TrackerEdit) = change(v, true) {
        original?.applyEdit(edit) ?: checkNotNull(managed).edit(v.binding, v.revision, edit)
    }

    fun adjust(v: TrackerView, id: Int, date: String, delta: Int) = change(v, false) {
        original?.adjust(id, date, delta) ?: checkNotNull(managed).adjust(v.binding, id, date, delta)
    }

    // Hold the same queue through verification so no switch can retarget an export.
    suspend fun export(session: WorkingSession, write: suspend (ByteArray) -> Unit) = ordered {
        val v = checkNotNull(current.value)
        check(session === v.binding)
        requireCurrent(v)
        val bytes = BackupCodec.encode((original?.exportState() ?: state()).toBackup())
        requireCurrent(v)
        write(bytes)
        requireCurrent(v)
    }

    suspend fun safetyBytes(session: WorkingSession) = ordered {
        check(session === binding() && session.active)
        image()
    }

    suspend fun sealCurrent(session: WorkingSession, revision: Long) = ordered {
        check(session === binding() && session.active)
        checkNotNull(original).sealCurrent(null, revision)
    }

    private suspend fun discard() {
        pending?.token?.back?.let { managed?.cancel(it) }
        pending = null
    }

    fun cancel(p: Preview) = scope.launch {
        ordered { if (pending?.token === p) discard() }
    }

    suspend fun preview(v: TrackerView, source: (() -> InputStream)?): Preview {
        val bytes = withContext(Dispatchers.IO) {
            source?.invoke()?.use { BackupCodec.encode(BackupCodec.decode(it)) }
        }
        return ordered {
            requireCurrent(v)
            discard()
            val before = image()
            val local = SafetyCodec.decode(before, v.premium)
            check(local.settings.revision == v.revision)
            val review = bytes?.let {
                reviewSelected({ bytes.inputStream() }) {
                    val rows = active(local)
                    ReviewState(v.binding, rows, (local.habits.size - rows.habits.size).toLong(),
                        (local.entries.size - rows.entries.size).toLong())
                }
            }
            val back = if (bytes == null) checkNotNull(managed).prepareUndo(v.binding) else null
            val allowed = v.premium || review == null ||
                (!review.incoming.overFreeLimit && !review.incoming.customColors)
            requireCurrent(v)
            currentCoroutineContext().ensureActive()
            Preview(v, review, back, allowed).also {
                if (allowed) pending = Pending(it, before, bytes)
            }
        }
    }

    fun confirm(p: Preview) = scope.launch {
        ordered {
            val request = pending ?: return@ordered
            if (request.token !== p || !p.allowed) return@ordered
            pending = null
            val v = p.view
            guardedOpen {
                requireCurrent(v)
                check(image().contentEquals(request.source))
                original?.let { legacy ->
                    check(request.input != null)
                    legacy.adopt(v.binding, request.source, v.premium)
                    original = null
                    managed = RecoveryOwner.open(app, name)
                    check(binding().identity == v.binding.identity && image().contentEquals(request.source))
                }
                val owner = checkNotNull(managed)
                val session = owner.binding
                check(session.identity == v.binding.identity && paid() == v.premium)
                val token = p.back ?: owner.prepareImport(session) { checkNotNull(request.input).inputStream() }
                check(paid() == v.premium)
                owner.confirm(session, token)
                publish()
            }
        }
    }
}
