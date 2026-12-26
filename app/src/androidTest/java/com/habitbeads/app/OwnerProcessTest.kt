package com.habitbeads.app

import android.content.*
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.backup.RecoveryCatalog
import com.habitbeads.app.data.DatabaseProvider
import com.habitbeads.app.data.candidate.CandidateRepository
import com.habitbeads.app.data.candidate.OwnerBusy
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class OwnerProcessTest {
    @Test fun fixture() {
        val mode = InstrumentationRegistry.getArguments().getString("leaseFixture") ?: return
        check(mode == "pause" || mode == "restart")
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val mark = File(app.filesDir,"owner-pause")
        val snapshot = File(app.filesDir,"owner-before")
        val identity = File(app.filesDir,"owner-id")
        val legacy = File(app.applicationInfo.dataDir,"shared_prefs/habit_beads_preferences.xml")
        val expectedPrefs = File(app.filesDir,"owner-prefs")
        inst.startActivitySync(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val owner = DatabaseProvider.tracker(app)
        runBlocking {
            withTimeout(45000L) {
                val view = owner.view.filterNotNull().first()
                val id = view.habits.first().id
                val token = view.binding
                val day = "2024-02-29"
                if (mode == "pause") {
                    check(!mark.exists() && !snapshot.exists())
                    expectedPrefs.writeBytes(legacy.readBytes())
                    owner.edit(view, com.habitbeads.app.data.candidate.TrackerEdit.Goal(id,4)).join()
                    repeat(2) { owner.adjust(view,id,day,1).join() }
                    val before = checkNotNull(owner.view.value)
                    assertEquals(2,before.counts["$id:$day"])
                    owner.sealCurrent(token,before.revision)
                    snapshot.writeBytes(owner.safetyBytes(token))
                    identity.writeText(token.identity.toString() + "\n" + token.nonce)
                    // The rejected in-process contender must not disturb the OS lock.
                    val denied = runCatching {
                        CandidateRepository.open(app,"habit_beads.db",
                            app.getSharedPreferences("habit_beads_preferences",0))
                    }
                    check(denied.exceptionOrNull() is OwnerBusy)
                    val bound = CountDownLatch(1)
                    val connection = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, service: IBinder) {
                            bound.countDown()
                        }
                        override fun onServiceDisconnected(name: ComponentName) = Unit
                    }
                    val intent = Intent().setClassName(app,"com.habitbeads.app.OwnerContender")
                    check(app.bindService(intent,connection,Context.BIND_AUTO_CREATE))
                    try {
                        check(bound.await(15,TimeUnit.SECONDS))
                        val response = File(app.filesDir,"owner-denied").readText()
                        check(response.toInt() != android.os.Process.myPid())
                        assertArrayEquals(snapshot.readBytes(),owner.safetyBytes(token))
                        assertArrayEquals(expectedPrefs.readBytes(),legacy.readBytes())
                        mark.writeText("${android.os.Process.myPid()} $response")
                        kotlinx.coroutines.delay(60000L)
                        error("missing termination")
                    } finally { app.unbindService(connection) }
                } else {
                    val ids = identity.readLines()
                    assertEquals(ids.first(),token.identity.toString())
                    assertNotEquals(ids.last(),token.nonce.toString())
                    assertArrayEquals(snapshot.readBytes(),owner.safetyBytes(token))
                    val seal = RecoveryCatalog(app).latest()
                    assertEquals(view.revision,seal.revision)
                    assertEquals(4,view.goals[id])
                    assertEquals(2,view.counts["$id:$day"])
                    owner.adjust(view,id,day,1).join()
                    assertEquals(3,checkNotNull(owner.view.value).counts["$id:$day"])
                    assertEquals(seal,RecoveryCatalog(app).latest())
                    assertArrayEquals(expectedPrefs.readBytes(),legacy.readBytes())
                    inst.sendStatus(2,android.os.Bundle().apply {
                        putString("proof","reopened pid=${android.os.Process.myPid()}")
                    })
                }
            }
        }
    }
}
