package com.habitbeads.app.data

import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.backup.toBackup
import android.content.Context
import androidx.compose.ui.graphics.Color
import com.habitbeads.app.AppThemeChoice
import com.habitbeads.app.Habit
import com.habitbeads.app.data.candidate.CandidateRepository
import com.habitbeads.app.data.candidate.CandidateState
import com.habitbeads.app.data.candidate.WorkingSession
import com.habitbeads.app.loadPremiumUnlocked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class TrackerView(data: CandidateState, val premium: Boolean, val binding: WorkingSession) {
    val revision = data.settings.revision
    val habits = data.habits.map { Habit(it.id, it.name, it.subtitle, Color(it.colorArgb), it.target) }
    val goals = data.habits.associate { it.id to it.weeklyGoal }
    val counts = data.entries.associate { "${it.habitId}:${it.dateKey}" to it.count }
    val theme = AppThemeChoice.valueOf(data.settings.theme)
    val numbers = data.settings.showBeadNumbers
}

// One process-lifetime owner. Activity recreation must not cancel accepted writes.
internal object DatabaseProvider {
    @Volatile private var owner: PortraitOwner? = null

    fun tracker(context: Context): PortraitOwner = owner ?: synchronized(this) {
        owner ?: PortraitOwner(context.applicationContext).also { owner = it }
    }
}

internal class TrackerOwner(
    private val app: Context,
    open: suspend () -> CandidateRepository = {
        CandidateRepository.open(app, "habit_beads.db",
            app.getSharedPreferences("habit_beads_preferences", Context.MODE_PRIVATE))
    }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = Mutex()
    private val current = MutableStateFlow<TrackerView?>(null)
    val view = current.asStateFlow()
    private val problem = MutableStateFlow<String?>(null)
    val error = problem.asStateFlow()
    // Never retarget this deferred. Every closure is bound to exactly one handle.
    private val repository = scope.async(Dispatchers.IO) {
        open().also { repo ->
            repo.binding.observeClose { current.value = null }
        }
    }

    // Internal candidate handoff. Queue behind already accepted commands, retire
    // this owner, then require an explicit open of the committed selection.
    suspend fun adopt(expected: WorkingSession, image: ByteArray, paid: Boolean) {
        val frozen = image.copyOf()
        withContext(Dispatchers.Main.immediate) {
            queue.withLock {
                withContext(Dispatchers.IO) { repository.await().adopt(expected, frozen, paid) }
            }
        }
    }

    // Join the same FIFO mutex on Main as submit.
    // Explicit internal checkpoint command only. No startup or UI caller.
    suspend fun sealCurrent(expected: com.habitbeads.app.backup.Checkpoint?, revision: Long) =
        withContext(Dispatchers.Main.immediate) {
            queue.withLock {
                withContext(Dispatchers.IO) { repository.await().sealCurrent(expected, revision) }
            }
        }

    suspend fun safetyBytes(): ByteArray = withContext(Dispatchers.Main.immediate) {
        queue.withLock {
            withContext(Dispatchers.IO) { repository.await().safetyBytes() }
        }
    }

    suspend fun exportBytes(): ByteArray {
        val data = withContext(Dispatchers.Main.immediate) {
            queue.withLock {
                withContext(Dispatchers.IO) { repository.await().exportState() }
            }
        }
        return withContext(Dispatchers.Default) { BackupCodec.encode(data.toBackup()) }
    }

    // Only an already-open tracker can be reviewed. No picker or persisted URI.
    suspend fun reviewBackup(openSelected: () -> java.io.InputStream) =
        com.habitbeads.app.backup.reviewSelected(openSelected) {
            withContext(Dispatchers.Main.immediate) {
                queue.withLock {
                    withContext(Dispatchers.IO) { repository.await().reviewState() }
                }
            }
        }

    suspend fun prepareSafety(openSelected: () -> java.io.InputStream):
        com.habitbeads.app.backup.SafetyAttempt = withContext(Dispatchers.IO) {
        val paid = loadPremiumUnlocked(app)
        val review = reviewBackup(openSelected)
        com.habitbeads.app.backup.SafetyAttempt(review) { name ->
            withContext(Dispatchers.IO) {
                check(paid == loadPremiumUnlocked(app))
                check(paid || (!review.incoming.overFreeLimit && !review.incoming.customColors))
                val bytes = safetyBytes()
                val image = com.habitbeads.app.backup.SafetyCodec.decode(bytes, paid)
                check(image.settings.revision == review.revision)
                check(paid == loadPremiumUnlocked(app))
                com.habitbeads.app.backup.verifyLocalImage(app, name, bytes, paid)
                // Rejoin the tracker queue after scratch reconstruction. No lock spans file IO.
                check(bytes.contentEquals(safetyBytes()))
                check(paid == loadPremiumUnlocked(app))
            }
        }
    }

    init { submit {} }

    fun dismissError() { problem.value = null }

    suspend fun snapshot(): TrackerView = withContext(Dispatchers.IO) {
        val repo = repository.await()
        TrackerView(repo.state(), loadPremiumUnlocked(app), repo.binding).also { check(it.binding.active) }
    }

    fun submit(expected: WorkingSession? = null, command: suspend CandidateRepository.() -> Unit) = scope.launch {
        queue.withLock {
            try {
                val repo = repository.await()
                val session = repo.binding
                if (!session.active || (expected != null && expected !== session)) return@withLock
                withContext(Dispatchers.IO) {
                    check(session.active)
                    repo.command()
                }
                val next = snapshot()
                session.publish { current.value = next }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                problem.value = if (current.value == null) "Unable to open habits. Reopen the app."
                    else "Could not complete the change. Check your tracker."
            }
        }
    }
}
