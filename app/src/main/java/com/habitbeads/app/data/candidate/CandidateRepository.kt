package com.habitbeads.app.data.candidate

import com.habitbeads.app.backup.BackupCodec
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.ui.graphics.toArgb
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import com.habitbeads.app.AppThemeChoice
import com.habitbeads.app.Habit
import com.habitbeads.app.data.HabitEntryEntity
import com.habitbeads.app.defaultHabits
import com.habitbeads.app.habitColorsForTheme
import com.habitbeads.app.loadPremiumUnlocked
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Dao
interface CandidateDao {
    @Query("SELECT COUNT(*) FROM habits WHERE isArchived != 0")
    suspend fun archivedCount(): Long

    @Query("SELECT COUNT(*) FROM habit_entries")
    suspend fun historyCount(): Long

    @Query("SELECT * FROM habits WHERE isArchived=0 ORDER BY displayOrder,id")
    suspend fun active(): List<CandidateHabit>

    @Query("SELECT * FROM habits WHERE isArchived=0 ORDER BY displayOrder,id LIMIT :limit")
    suspend fun exportRows(limit: Int): List<CandidateHabit>

    @Query("""SELECT e.* FROM habit_entries e JOIN habits h ON h.id=e.habitId
        WHERE h.isArchived=0 AND e.count>0 ORDER BY h.displayOrder,h.id,e.dateKey LIMIT :limit""")
    suspend fun exportHistory(limit: Int): List<HabitEntryEntity>

    @Query("SELECT * FROM habits WHERE id=:id AND isArchived=0")
    suspend fun activeById(id: Int): CandidateHabit?

    @Insert suspend fun insert(habit: CandidateHabit): Long
    @Update suspend fun update(habit: CandidateHabit): Int
    @Update suspend fun updateSettings(settings: TrackerSettings): Int

    @Query("DELETE FROM habits")
    suspend fun deleteAll()

    @Query("""SELECT e.* FROM habit_entries e JOIN habits h ON h.id=e.habitId
        WHERE h.isArchived=0 AND e.count>0 ORDER BY e.habitId,e.dateKey""")
    suspend fun history(): List<HabitEntryEntity>
}

internal data class CandidateState(
    val habits: List<CandidateHabit>,
    val entries: List<HabitEntryEntity>,
    val settings: TrackerSettings
)

// Own one handle per file. Never publish the database or accept caller-supplied rows.
internal class CandidateRepository private constructor(
    private val db: CandidateDatabase,
    private val context: Context,
    private val lease: WorkingLease
) {
    val binding get() = lease.binding
    private val gate = Mutex()
    private var closed = false
    private val habits = db.candidateDao()
    private val entries = db.entries()

    companion object {
        suspend fun editedClone(context: Context, lease: WorkingLease, image: ByteArray,
                                paid: Boolean, command: TrackerEdit): ByteArray? {
            val clone = com.habitbeads.app.backup.reconstruct(context,image,paid)
            try {
                val repo = CandidateRepository(clone,context,lease)
                val changed = when (command) {
                    is TrackerEdit.Add -> {
                        repo.add(command.name,command.subtitle,command.color)
                        true
                    }
                    is TrackerEdit.Rename -> repo.edit(command.id,command.name,command.subtitle,command.color)
                    is TrackerEdit.Goal -> repo.setGoal(command.id,command.days)
                    is TrackerEdit.Reorder -> repo.reorder(command.snapshot())
                    is TrackerEdit.Theme -> repo.theme(command.choice)
                    is TrackerEdit.Numbers -> repo.numbers(command.visible)
                    is TrackerEdit.ArchiveConfirmed -> repo.archive(command.id)
                    TrackerEdit.ResetConfirmed -> repo.resetToDefaults()
                }
                return if (changed) repo.safetyBytes() else null
            } finally { clone.close() }
        }

        // A private scratch handle borrows the lock and cannot outlive this call.
        suspend fun adjustedClone(context: Context, lease: WorkingLease, image: ByteArray,
                                  paid: Boolean, id: Int, date: String, delta: Int): ByteArray? {
            val clone = com.habitbeads.app.backup.reconstruct(context, image, paid)
            try {
                val scratch = CandidateRepository(clone, context, lease)
                return if (scratch.adjust(id, date, delta)) scratch.safetyBytes() else null
            } finally { clone.close() }
        }

        suspend fun open(context: Context, name: String, legacy: SharedPreferences): CandidateRepository {
            val lease = WorkingLease.acquire(context, name)
            val db = try {
                ActivationLedger.requireUnmanaged(context)
                openCandidate(context, name, legacy)
            } catch (failure: Throwable) {
                lease.release()
                throw failure
            }
            try {
                val repo = CandidateRepository(db, context, lease)
                repo.mutate { settings ->
                    if (settings.initialized) null else {
                        check(repo.habits.active().isEmpty())
                        repo.seed()
                        settings.copy(initialized = true)
                    }
                }
                return repo
            } catch (failure: Throwable) {
                try { db.close() } finally { lease.release() }
                throw failure
            }
        }
    }

    // Explicit internal handoff only. Once authority creation starts, even an
    // uncertain outcome requires a fresh open. Never release to a stale writer.
    suspend fun adopt(expected: WorkingSession, image: ByteArray, paid: Boolean) = gate.withLock {
        check(!closed && binding === expected && paid == loadPremiumUnlocked(context))
        lease.checkHeld()
        val copy = db.withTransaction { db.openHelper.readableDatabase.captureSafety() }
        val actual = com.habitbeads.app.backup.SafetyCodec.encode(copy, paid)
        check(actual.contentEquals(image))
        com.habitbeads.app.backup.reconstruct(context, actual, paid).close()
        val job = kotlinx.coroutines.currentCoroutineContext()
        try {
            ActivationLedger(context, lease).commit(null, Generation(binding.identity, actual, paid), paid) {
                job.ensureActive()
            }
        } finally {
            closed = true
            try { db.close() } finally { lease.release() }
        }
    }

    // Wait for the current transaction and reject any later work on this handle.
    suspend fun close() = gate.withLock {
        if (!closed) {
            closed = true
            try { db.close() } finally { lease.release() }
        }
    }

    private suspend fun <T> transaction(block: suspend (TrackerSettings) -> T): T = gate.withLock {
        check(!closed)
        lease.checkHeld()
        db.withTransaction {
            val settings = db.initializationDao().settings()
            check(settings.legacyImported)
            block(settings)
        }
    }

    // null means no change. Any exception rolls back both data and revision.
    private suspend fun mutate(change: suspend (TrackerSettings) -> TrackerSettings?): Boolean =
        transaction { current ->
            val next = change(current) ?: return@transaction false
            check(current.revision < Long.MAX_VALUE)
            check(habits.updateSettings(next.copy(revision = current.revision + 1)) == 1)
            true
        }

    // Keep even direct repository writers and close() out until catalog readback.
    suspend fun sealCurrent(expected: com.habitbeads.app.backup.Checkpoint?, revision: Long) = gate.withLock {
        check(!closed)
        lease.checkHeld()
        val paid = loadPremiumUnlocked(context)
        val copy = db.withTransaction { db.openHelper.readableDatabase.captureSafety() }
        check(copy.settings.revision == revision)
        val bytes = com.habitbeads.app.backup.SafetyCodec.encode(copy, paid)
        com.habitbeads.app.backup.RecoveryCatalog(context).append(expected, revision, bytes, paid)
    }

    suspend fun safetyBytes(): ByteArray {
        val copy = transaction { db.openHelper.readableDatabase.captureSafety() }
        return com.habitbeads.app.backup.SafetyCodec.encode(copy, loadPremiumUnlocked(context))
    }

    suspend fun exportState() = transaction { boundedState(it) }

    suspend fun reviewState() = transaction { settings ->
        val active = boundedState(settings)
        ReviewState(binding, active, habits.archivedCount(), habits.historyCount() - active.entries.size)
    }

    private suspend fun boundedState(settings: TrackerSettings): CandidateState {
        val rows = habits.exportRows(BackupCodec.MAX_HABITS + 1)
        require(rows.size <= BackupCodec.MAX_HABITS)
        val history = habits.exportHistory(BackupCodec.MAX_ENTRIES + 1)
        require(history.size <= BackupCodec.MAX_ENTRIES)
        return CandidateState(rows, history, settings)
    }

    suspend fun state() = transaction { CandidateState(habits.active(), habits.history(), it) }

    private suspend fun insert(name: String, subtitle: String, color: Int, order: Int): Int {
        val now = System.currentTimeMillis()
        val id = habits.insert(CandidateHabit(0, name, subtitle, color, 1, order, false, now, now, null))
        check(id in 1L..Int.MAX_VALUE.toLong())
        return id.toInt()
    }

    private suspend fun seed() {
        defaultHabits().forEachIndexed { order, habit ->
            insert(habit.name, habit.subtitle, habit.color.toArgb(), order)
        }
    }

    private suspend fun active(id: Int) = requireNotNull(habits.activeById(id)) { "Inactive habit" }

    private suspend fun update(row: CandidateHabit) {
        check(habits.update(row.copy(updatedAt = System.currentTimeMillis())) == 1)
    }

    private fun validate(name: String, subtitle: String, color: Int, settings: TrackerSettings,
                         previous: Int? = null) {
        require(name.isNotBlank() && name.length <= 60 && subtitle.length <= 70)
        if (color != previous && !loadPremiumUnlocked(context)) {
            val palette = habitColorsForTheme(AppThemeChoice.valueOf(settings.theme))
            require(palette.any { it.toArgb() == color }) { "Custom color requires premium" }
        }
    }

    suspend fun add(name: String, subtitle: String, color: Int): Int {
        var created = 0
        mutate { settings ->
            val rows = habits.active()
            require(rows.size < 5 || loadPremiumUnlocked(context)) { "Free habit limit" }
            validate(name.trim(), subtitle.trim(), color, settings)
            normalizeOrder(rows)
            created = insert(name.trim(), subtitle.trim(), color, rows.size)
            settings
        }
        return created
    }

    private suspend fun editorRow(id: Int, expected: Habit?): CandidateHabit {
        val row = active(id)
        require(expected == null || (expected.id == id && expected.name == row.name &&
            expected.subtitle == row.subtitle && expected.color.toArgb() == row.colorArgb &&
            expected.target == row.target))
        return row
    }

    suspend fun edit(id: Int, name: String, subtitle: String, color: Int, expected: Habit? = null) = mutate { settings ->
        val row = editorRow(id, expected)
        validate(name.trim(), subtitle.trim(), color, settings, row.colorArgb)
        val next = row.copy(name = name.trim(), subtitle = subtitle.trim(), colorArgb = color)
        if (row == next) return@mutate null
        update(next)
        settings
    }

    private suspend fun normalizeOrder(rows: List<CandidateHabit>) {
        rows.forEachIndexed { index, row ->
            if (row.displayOrder != index) update(row.copy(displayOrder = index))
        }
    }

    suspend fun reorder(ids: List<Int>): Boolean {
        val order = ids.toList()
        return mutate { settings ->
            val rows = habits.active().associateBy { it.id }
            require(order.size == rows.size && order.toSet() == rows.keys)
            if (order == rows.keys.toList()) return@mutate null
            normalizeOrder(order.map(rows::getValue))
            settings
        }
    }

    suspend fun archive(id: Int, expected: Habit? = null) = mutate { settings ->
        update(editorRow(id, expected).copy(isArchived = true, weeklyGoal = null))
        entries.clearEntriesForHabit(id)
        normalizeOrder(habits.active())
        settings
    }

    suspend fun setGoal(id: Int, days: Int?) = mutate { settings ->
        require(days == null || days in 1..7)
        val row = active(id)
        if (row.weeklyGoal == days) return@mutate null
        update(row.copy(weeklyGoal = days))
        settings
    }

    suspend fun theme(choice: AppThemeChoice) = mutate {
        if (it.theme == choice.name) null else it.copy(theme = choice.name)
    }

    suspend fun numbers(show: Boolean) = mutate {
        if (it.showBeadNumbers == show) null else it.copy(showBeadNumbers = show)
    }

    suspend fun adjust(id: Int, date: String, delta: Int) = mutate { settings ->
        require(delta == 1 || delta == -1)
        require(date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
        GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            gregorianChange = java.util.Date(Long.MIN_VALUE)
            isLenient = false
            clear()
            set(date.take(4).toInt(), date.substring(5, 7).toInt() - 1, date.takeLast(2).toInt())
            get(Calendar.DAY_OF_YEAR)
        }
        active(id)
        val count = entries.getEntry(id, date)?.count ?: 0
        val next = (count + delta).coerceIn(0, 9)
        if (next == count) return@mutate null
        if (next == 0) entries.clearEntry(id, date)
        else entries.upsertEntry(HabitEntryEntity(id, date, next, System.currentTimeMillis()))
        settings
    }

    // Explicit destructive command only. Never called by open or state.
    suspend fun resetToDefaults() = mutate { settings ->
        entries.clearEntries()
        habits.deleteAll()
        seed()
        settings
    }
}

internal class ReviewState(val binding: WorkingSession, val active: CandidateState, val archived: Long, val excludedEntries: Long)
