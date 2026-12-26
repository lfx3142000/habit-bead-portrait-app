package com.habitbeads.app.data.candidate

import android.app.AlertDialog
import android.content.DialogInterface
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred

// Test APK only. The activity hosts this dialog for synthetic UI tests. Neither
// the app's DatabaseProvider nor the launcher's Options invokes this flow.
internal class RecoveryDialog(private val owner: RecoveryOwner, private val session: WorkingSession,
                              private val review: RecoveryOwner.Confirmation) {
    private val decision = CompletableDeferred<Boolean>()

    fun show(activity: ComponentActivity): AlertDialog {
        fun text(s: RecoveryOwner.Summary) =
            "${s.active} active, ${s.archived} archived, ${s.records} history records"
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (review.undo) "Switch back?" else "Use this backup?")
            .setMessage("Current tracker\n${text(review.current)}\n\nSelected tracker\n${text(review.next)}\n\n" +
                "These trackers stay separate. You can switch back on this device. " +
                "Export a backup separately before uninstalling or changing phones.")
            .setNegativeButton("Cancel") { _, _ -> decision.complete(false) }
            .setPositiveButton(if (review.undo) "Switch back" else "Use backup") { _, _ ->
                decision.complete(session.active)
            }.create()
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                decision.complete(false)
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            decision.complete(false)
            activity.lifecycle.removeObserver(observer)
        }
        activity.lifecycle.addObserver(observer)
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).apply {
            isFocusableInTouchMode = true
            requestFocus()
        }
        return dialog
    }

    suspend fun finish(): Boolean {
        val yes = decision.await()
        if (yes) owner.confirm(session,review) else owner.cancel(review)
        return yes
    }
}
