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
import com.habitbeads.app.data.PortraitOwner
import com.habitbeads.app.data.Preview
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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

internal enum class ReviewStep { Idle, Warning, Picker, Reading, Invalid, Ready, Confirm }

internal class ReviewSession : ViewModel() {
    var step by mutableStateOf(ReviewStep.Idle)
        private set
    var result by mutableStateOf<Preview?>(null)
        private set
    private var job: Job? = null
    private var generation = 0L
    private var requested: TrackerView? = null
    private var owner: PortraitOwner? = null

    fun request(tracker: PortraitOwner, v: TrackerView, undo: Boolean) {
        if (step != ReviewStep.Idle || !v.binding.active) return
        requested = v
        owner = tracker
        if (undo) read(tracker, v, null) else step = ReviewStep.Warning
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
        result?.let { owner?.cancel(it) }
        result = null
        requested = null
        owner = null
        step = ReviewStep.Idle
    }

    override fun onCleared() = close()

    fun selected(uri: Uri?, app: Context) {
        if (step != ReviewStep.Picker) return
        if (uri == null) return close()
        read(checkNotNull(owner), checkNotNull(requested)) {
            require(uri.scheme == "content" && uri.authority in setOf(STORAGE, DOWNLOADS))
            require(DocumentsContract.isDocumentUri(app, uri))
            checkNotNull(app.contentResolver.openInputStream(uri))
        }
    }

    private fun read(tracker: PortraitOwner, v: TrackerView, source: (() -> java.io.InputStream)?) {
        val token = generation
        step = ReviewStep.Reading
        job = viewModelScope.launch {
            try {
                val preview = tracker.preview(v, source)
                if (generation == token) {
                    result = preview
                    step = ReviewStep.Ready
                } else tracker.cancel(preview)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == token) step = ReviewStep.Invalid
            }
        }
    }

    fun proceed(p: Preview) {
        if (step == ReviewStep.Ready && result === p && p.allowed) step = ReviewStep.Confirm
    }

    fun commit(p: Preview) {
        if (step != ReviewStep.Confirm || result !== p) return
        result = null
        owner?.confirm(p)
        close()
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
internal fun SafeConfirmation(title: String, message: String, label: String, cancel: () -> Unit, accept: () -> Unit) {
    val focus = remember { FocusRequester() }
    AlertDialog(onDismissRequest = cancel,
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = {
            OutlinedButton(onClick = cancel, modifier = Modifier.focusRequester(focus)) { Text("Cancel") }
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = { TextButton(onClick = accept) { Text(label) } })
}

@Composable
internal fun recoveryReview(owner: PortraitOwner, view: TrackerView): (Boolean) -> Unit {
    val state = viewModel<ReviewSession>(key = "review-" + view.binding.nonce)
    val app = LocalContext.current.applicationContext
    val picker = rememberLauncherForActivityResult(remember { LocalBackup() }) {
        state.selected(it, app)
    }
    val step = state.step
    val p = state.result
    val valid = p != null && p.view.binding === view.binding && view.binding.active &&
        p.view.revision == view.revision && p.view.premium == view.premium
    val room = view.binding.identity.epoch < (if (p?.back == null) 31L else 32L)
    if (step == ReviewStep.Confirm && p != null && valid && room) {
        val undo = p.back != null
        SafeConfirmation(if (undo) "Switch back?" else "Use this backup?",
            (if (undo) "Your previous tracker will open. Your latest edits stay on this device."
             else "This opens the reviewed copy, including its history, goals and display settings. " +
                 if (p.comparison?.incoming?.habits == 0) "It has no habits." else "") +
            " Switch back returns to the tracker you are leaving. Only the last pair is available here. " +
            "Retained data includes archived history and takes up device space. Uninstalling or clearing data removes these copies. Export separately for safekeeping. " +
            "This test version allows ${32L - view.binding.identity.epoch} more switches, including this one.",
            if (undo) "Switch back" else "Use backup", state::close, { state.commit(p) })
    } else if (step != ReviewStep.Idle && step != ReviewStep.Picker) {
        val review = p?.comparison
        AlertDialog(
            onDismissRequest = state::close,
            title = { Text(when (step) {
                ReviewStep.Warning -> "Review a backup?"
                ReviewStep.Reading -> "Checking backup…"
                ReviewStep.Ready, ReviewStep.Confirm -> "Backup comparison"
                else -> "Cannot review backup"
            }) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        step == ReviewStep.Warning -> Text("Choose a Habit Beads JSON export from local storage or Downloads. Unencrypted files may contain sensitive history. Other providers may sync files independently. You can compare before deciding.")
                        step == ReviewStep.Reading -> Text("Checking local data.")
                        p == null -> Text("Check local access, storage and file format. Select a Habit Beads export up to 8 MiB. Nothing was switched.")
                        !valid -> Text("Tracker changed. Close and review again.")
                        else -> {
                            if (!room) Text("Switch limit reached. Keep this tracker and export separately.")
                            if (!p.allowed) Text("This backup requires premium access.")
                            if (review != null) {
                                Text("Exported ${review.sourceUtc}")
                                Totals("Selected backup", review.incoming)
                                HorizontalDivider()
                                Totals("Current tracker", review.current)
                                Text("Kept locally with this tracker · ${review.archived} archived habits and ${review.excludedEntries} hidden records.")
                            }
                            p.back?.let { token ->
                                Text("Previous tracker · ${token.next.active} active, ${token.next.archived} archived, ${token.next.records} history records")
                                Text("Current tracker · ${token.current.active} active, ${token.current.archived} archived, ${token.current.records} history records")
                            }
                            Text("Switching keeps the current tracker on this device. No files will be changed.")
                        }
                    }
                }
            },
            confirmButton = {
                if (step == ReviewStep.Warning) {
                    TextButton(onClick = { state.choose { picker.launch(arrayOf("application/json")) } }) { Text("Choose file") }
                } else if (p != null && valid && room && p.allowed) {
                    TextButton(onClick = { state.proceed(p) }) { Text("Continue") }
                }
            },
            dismissButton = {
                TextButton(onClick = state::close) {
                    Text(if (step == ReviewStep.Invalid || step == ReviewStep.Ready) "Close" else "Cancel")
                }
            }
        )
    }
    return { undo -> state.request(owner, view, undo) }
}
