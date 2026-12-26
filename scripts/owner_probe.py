"""Only add a contender to the throwaway archive. Never alter the checkout."""
import os
from pathlib import Path

root = Path(os.environ["RUNNER_TEMP"])/"owner-probe"/"app/src/debug"
root.mkdir(parents=True,exist_ok=True)
(root/"AndroidManifest.xml").write_text("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">
<application><service android:name=".OwnerContender" android:exported="false"
 android:process=":leasecheck" /></application></manifest>""")
src = root/"java/com/habitbeads/app"
src.mkdir(parents=True,exist_ok=True)
(src/"OwnerContender.kt").write_text("""package com.habitbeads.app
import com.habitbeads.app.data.candidate.CandidateRepository
import com.habitbeads.app.data.candidate.OwnerBusy
class OwnerContender : android.app.Service() {
    override fun onBind(intent: android.content.Intent): android.os.IBinder {
        val result = kotlinx.coroutines.runBlocking {
            runCatching {
                CandidateRepository.open(applicationContext, "habit_beads.db",
                    getSharedPreferences("habit_beads_preferences",0))
            }
        }
        check(result.exceptionOrNull() is OwnerBusy)
        java.io.File(filesDir,"owner-denied").writeText(android.os.Process.myPid().toString())
        return android.os.Binder()
    }
}
""")
