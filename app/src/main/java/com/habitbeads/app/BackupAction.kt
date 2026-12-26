package com.habitbeads.app

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.data.PortraitOwner
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun verifiedCopy(bytes: ByteArray, output: () -> OutputStream, reopen: () -> InputStream) {
    val expected = MessageDigest.getInstance("SHA-256").digest(bytes)
    output().use { it.write(bytes) }
    val digest = MessageDigest.getInstance("SHA-256")
    DigestInputStream(reopen(), digest).use {
        BackupCodec.decode(it)
        check(it.read() == -1)
    }
    check(expected.contentEquals(digest.digest()))
}

internal enum class ExportStep { Idle, Confirm, Picking, Writing, Verified, Failed }

internal class ExportState(private val saved: SavedStateHandle) : ViewModel() {
    // Only an interruption marker survives recreation of the process.
    var step by mutableStateOf(if (saved.get<Boolean>("pending") == true)
        ExportStep.Failed else ExportStep.Idle)
        private set

    fun request() {
        if (step == ExportStep.Idle) step = ExportStep.Confirm
    }

    fun dismiss() {
        if (step == ExportStep.Writing || step == ExportStep.Picking) return
        saved["pending"] = false
        step = ExportStep.Idle
    }

    fun choose(launch: () -> Unit) {
        if (step != ExportStep.Confirm) return
        saved["pending"] = true
        step = ExportStep.Picking
        try { launch() } catch (_: Exception) { step = ExportStep.Failed }
    }

    fun selected(uri: Uri?, resolver: ContentResolver, owner: PortraitOwner, session: com.habitbeads.app.data.candidate.WorkingSession) {
        if (step != ExportStep.Picking) return
        if (uri == null) {
            saved["pending"] = false
            step = ExportStep.Idle
            return
        }
        step = ExportStep.Writing
        viewModelScope.launch {
            try {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                owner.export(session) { bytes ->
                    verifiedCopy(bytes, { checkNotNull(resolver.openOutputStream(uri, "wt")) },
                        { checkNotNull(resolver.openInputStream(uri)) })
                }
                saved["pending"] = false
                step = ExportStep.Verified
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                step = ExportStep.Failed
            }
        }
    }
}

@Composable
internal fun backupAction(owner: PortraitOwner, binding: com.habitbeads.app.data.candidate.WorkingSession): () -> Unit {
    val state = viewModel<ExportState>(key = "export-" + binding.nonce)
    val resolver = LocalContext.current.applicationContext.contentResolver
    val picker = rememberLauncherForActivityResult(CreateDocument("application/json")) {
        state.selected(it, resolver, owner, binding)
    }
    val step = state.step
    if (step != ExportStep.Idle && step != ExportStep.Picking) {
        AlertDialog(
            onDismissRequest = state::dismiss,
            title = { Text(when (step) {
                ExportStep.Confirm -> "Export backup?"
                ExportStep.Verified -> "Backup verified"
                ExportStep.Writing -> "Saving and checking backup…"
                else -> "Backup unverified"
            }) },
            text = { Text(when (step) {
                ExportStep.Confirm -> "This unencrypted JSON file includes sensitive habit names, notes, history, goals and display settings. Anyone with access can read it. Choose on-device storage for privacy. Other providers may sync it to the cloud. Choose a new file."
                ExportStep.Verified -> "The saved file was reopened and matched your backup. Keep it private."
                ExportStep.Writing -> "Keep the app open until verification finishes."
                else -> "The file may be incomplete. Do not rely on it. Check storage space and access, then export to a new local file. Your tracker is unchanged."
            }) },
            confirmButton = {
                if (step == ExportStep.Confirm) {
                    TextButton(onClick = {
                        state.choose {
                            val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                            picker.launch("Habit-Beads-$date.json")
                        }
                    }) { Text("Choose location") }
                } else if (step != ExportStep.Writing) {
                    TextButton(onClick = state::dismiss) { Text("OK") }
                }
            },
            dismissButton = {
                if (step == ExportStep.Confirm) TextButton(onClick = state::dismiss) { Text("Cancel") }
            }
        )
    }
    return state::request
}
