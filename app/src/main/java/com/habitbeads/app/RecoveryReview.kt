package com.habitbeads.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.habitbeads.app.backup.RestoreReview
import com.habitbeads.app.backup.ReviewTotals
import com.habitbeads.app.data.TrackerOwner
import com.habitbeads.app.data.TrackerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val STORAGE = "com.android.externalstorage.documents"
private const val DOWNLOADS = "com.android.providers.downloads.documents"

private class LocalBackup : OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).apply {
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            if (Build.VERSION.SDK_INT >= 26) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildDocumentUri(STORAGE, "primary:Download"))
            }
        }
}

internal enum class ReviewStep { Idle, Warning, Picker, Reading, Invalid, Ready }

internal class ReviewSession : ViewModel() {
    var step by mutableStateOf(ReviewStep.Idle)
        private set
    var result by mutableStateOf<RestoreReview?>(null)
        private set
    private var job: Job? = null
    private var generation = 0L

    fun request() {
        if (step == ReviewStep.Idle) step = ReviewStep.Warning
    }

    fun choose(open: () -> Unit) {
        if (step != ReviewStep.Warning) return
        step = ReviewStep.Picker
        try { open() } catch (_: Exception) { step = ReviewStep.Invalid }
    }

    fun close() {
        generation++
        job?.cancel()
        job = null
        result = null
        step = ReviewStep.Idle
    }

    fun selected(uri: Uri?, app: Context, owner: TrackerOwner) {
        // A newly created process has no pending session, even for a redelivered result.
        if (step != ReviewStep.Picker) return
        if (uri == null) return close()
        val token = generation
        step = ReviewStep.Reading
        job = viewModelScope.launch {
            try {
                val review = owner.reviewBackup {
                    require(uri.scheme == "content" && uri.authority in setOf(STORAGE, DOWNLOADS))
                    require(DocumentsContract.isDocumentUri(app, uri))
                    checkNotNull(app.contentResolver.openInputStream(uri))
                }
                if (generation == token) {
                    result = review
                    step = ReviewStep.Ready
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == token) step = ReviewStep.Invalid
            }
        }
    }
}

@Composable
private fun Totals(label: String, totals: ReviewTotals) {
    Text(label, style = MaterialTheme.typography.titleMedium)
    fun count(n: Long, word: String) = "$n $word" + if (n == 1L) "" else "s"
    Text(listOf(count(totals.habits.toLong(), "habit"), count(totals.beads, "bead"),
        count(totals.goals.toLong(), "weekly goal")).joinToString(" · "))
    Text(if (totals.firstDate == null) "No recorded days" else
        count(totals.habitDates.toLong(), "habit-day record") + " · ${totals.firstDate} to ${totals.lastDate}")
    val theme = when (totals.display.theme) {
        "Warm" -> "Linen"
        "Ocean" -> "Mist"
        "Forest" -> "Sage"
        else -> "Dusk"
    }
    Text("$theme · Bead numbers " + if (totals.display.showBeadNumbers) "on" else "off")
    if (totals.overFreeLimit || totals.customColors) Text("Access check needed for recovery.")
}

internal fun RestoreReview.matches(view: TrackerView) = binding === view.binding && binding.active && revision == view.revision

@Composable
internal fun recoveryReview(owner: TrackerOwner, view: TrackerView): () -> Unit {
    val state = viewModel<ReviewSession>(key = "review-" + view.binding.nonce)
    val app = LocalContext.current.applicationContext
    val picker = rememberLauncherForActivityResult(remember { LocalBackup() }) {
        state.selected(it, app, owner)
    }
    val step = state.step
    if (step != ReviewStep.Idle && step != ReviewStep.Picker) {
        val review = state.result
        AlertDialog(
            onDismissRequest = state::close,
            title = { Text(when (step) {
                ReviewStep.Warning -> "Review a backup?"
                ReviewStep.Reading -> "Checking backup…"
                ReviewStep.Ready -> "Backup comparison"
                else -> "Cannot review backup"
            }) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        step == ReviewStep.Warning -> Text("Choose a Habit Beads JSON file from local storage or Downloads. This only compares totals. Nothing will be replaced. Backups are unencrypted and may contain sensitive history. Other providers may sync files independently.")
                        step == ReviewStep.Reading -> Text("Reading local data only.")
                        review == null -> Text("Choose an accessible local Habit Beads JSON export up to 8 MiB. The file or current tracker could not be verified. Nothing was changed.")
                        !review.matches(view) -> Text("Tracker changed. Close and select the file again.")
                        else -> {
                            Text("Read only · No changes made")
                            Text("Exported ${review.sourceUtc}")
                            Totals("Selected backup", review.incoming)
                            HorizontalDivider()
                            Totals("Current tracker", review.current)
                            Text("Excluded locally: ${review.archived} archived habits and ${review.excludedEntries} history records.")
                            Text(review.warning)
                            Text("Recovery is disabled. A full safety file would also contain private archived and hidden history.")
                        }
                    }
                }
            },
            confirmButton = {
                if (step == ReviewStep.Warning) {
                    TextButton(onClick = {
                        state.choose { picker.launch(arrayOf("application/json")) }
                    }) { Text("Choose file") }
                } else {
                    TextButton(onClick = state::close) {
                        Text(if (step == ReviewStep.Reading) "Cancel" else "Close")
                    }
                }
            },
            dismissButton = {
                if (step == ReviewStep.Warning) TextButton(onClick = state::close) { Text("Cancel") }
            }
        )
    }
    return state::request
}
