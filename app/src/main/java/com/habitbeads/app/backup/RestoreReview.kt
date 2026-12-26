package com.habitbeads.app.backup

import androidx.compose.ui.graphics.toArgb
import com.habitbeads.app.AppThemeChoice
import com.habitbeads.app.data.candidate.ReviewState
import com.habitbeads.app.defaultHabits
import com.habitbeads.app.habitColorsForTheme
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class ReviewTotals(
    val habits: Int,
    val habitDates: Int,
    val beads: Long,
    val goals: Int,
    val firstDate: String?,
    val lastDate: String?,
    val display: BackupPreferences,
    val overFreeLimit: Boolean,
    val customColors: Boolean
)

// Deliberately no apply token, mutable rows, file handle, entitlement or replacement path.
internal class RestoreReview(
    val binding: com.habitbeads.app.data.candidate.WorkingSession,
    val sourceUtc: String,
    val incoming: ReviewTotals,
    val current: ReviewTotals,
    val revision: Long,
    val archived: Long,
    val excludedEntries: Long
) {
    val replacementAllowed = false
    val warning = buildString {
        append("Review only. Replacement would overwrite habits, history, goals and display settings.")
        if (incoming.habits == 0) append(" This backup contains no habits.")
        if (archived != 0L || excludedEntries != 0L)
            append(" An active-only backup cannot recover all local records.")
        if (listOf(current, incoming).any { it.overFreeLimit || it.customColors })
            append(" Check access for larger trackers or custom colors in both directions.")
        append(" A verified recoverable safety copy is required.")
    }
}

internal val standardColors by lazy {
    AppThemeChoice.values().flatMap { habitColorsForTheme(it) }.map { it.toArgb() }.toSet() +
        defaultHabits().map { it.color.toArgb() }
}

private fun BackupV1.totals() = ReviewTotals(
    habits.size, entries.size, entries.sumOf { it.count.toLong() },
    habits.count { it.weeklyGoal != null },
    entries.minOfOrNull { it.date }, entries.maxOfOrNull { it.date }, preferences,
    habits.size > 5, habits.any { it.colorArgb.drop(1).toLong(16).toInt() !in standardColors }
)

internal suspend fun reviewSelected(
    openSelected: () -> InputStream,
    capture: suspend () -> ReviewState
): RestoreReview = withContext(Dispatchers.IO) {
    val incoming = openSelected().use { BackupCodec.decode(it) }
    ensureActive()
    val local = capture()
    ensureActive()
    val current = local.active.toBackup()
    // Check actual encoded size and representability, even for legacy data.
    BackupCodec.encode(current)
    RestoreReview(local.binding, incoming.exportedAt, incoming.totals(), current.totals(),
        local.active.settings.revision, local.archived, local.excludedEntries)
}
