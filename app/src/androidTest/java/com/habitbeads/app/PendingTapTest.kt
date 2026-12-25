package com.habitbeads.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.habitbeads.app.data.DatabaseProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Only the guarded disposable AVD driver passes this argument and seeds this fixture.
class PendingTapTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val automation by lazy { inst.uiAutomation }

    private fun locate(node: AccessibilityNodeInfo, prefix: String): Rect? {
        if (node.contentDescription?.startsWith(prefix) == true && node.isVisibleToUser) {
            return Rect().also { node.getBoundsInScreen(it) }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            locate(child, prefix)?.let { return it }
        }
        return null
    }

    private suspend fun bounds(prefix: String): Rect {
        repeat(60) {
            automation.rootInActiveWindow?.let { root ->
                locate(root, prefix)?.let { return it }
            }
            delay(200)
        }
        error("Missing $prefix")
    }

    private fun tap(rect: Rect) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                rect.exactCenterX(), rect.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
            SystemClock.sleep(25)
        }
    }

    private suspend fun rotate(from: MainActivity, portrait: Boolean): MainActivity {
        inst.runOnMainSync {
            from.requestedOrientation = if (portrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        val target = if (portrait) Configuration.ORIENTATION_PORTRAIT else Configuration.ORIENTATION_LANDSCAPE
        repeat(80) {
            delay(150)
            var current: MainActivity? = null
            inst.runOnMainSync {
                current = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>()
                    .firstOrNull { it !== from && it.resources.configuration.orientation == target }
            }
            current?.let { return it }
        }
        error("Activity did not recreate")
    }

    @Test fun queuedTapsAcrossRecreation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "disposable-20k")
        val start = SystemClock.elapsedRealtime()
        val activity = inst.startActivitySync(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).setClass(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val owner = DatabaseProvider.tracker(app)
        runBlocking {
            withTimeout(120_000L) {
                val day = recentDays().last()
                val a = "SmokeHabit on ${day.dayLabel} ${day.dateLabel}: "
                val b = "Read on ${day.dayLabel} ${day.dateLabel}: "
                bounds(a + "0 beads")
                val ready = SystemClock.elapsedRealtime() - start
                delay(600)
                val first = bounds(a + "0 beads")
                val second = bounds(b + "0 beads")
                val initial = owner.snapshot()
                check(initial.counts.size == 20_000)
                check(initial.habits.map { it.id } == listOf(1, 2, 3, 4))
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                owner.submit { entered.complete(Unit); release.await() }
                entered.await()
                val t = SystemClock.elapsedRealtime()
                var elapsed: Long
                try {
                    repeat(3) { tap(first); tap(second); tap(first) }
                    elapsed = SystemClock.elapsedRealtime() - t
                    inst.waitForIdleSync()
                    val landscape = rotate(activity, false)
                    rotate(landscape, true)
                    assertSame(owner, DatabaseProvider.tracker(app))
                    assertEquals(initial.counts, owner.snapshot().counts)
                } finally {
                    release.complete(Unit)
                }
                val drain = SystemClock.elapsedRealtime()
                owner.submit {}.join()
                val drained = SystemClock.elapsedRealtime() - drain
                val state = owner.snapshot()
                assertEquals(6, state.counts["4:${day.dateKey}"])
                assertEquals(3, state.counts["3:${day.dateKey}"])
                assertNull(owner.error.value)
                val again = bounds(a + "6 beads")
                val burst = SystemClock.elapsedRealtime()
                repeat(6) { tap(again) }
                inst.waitForIdleSync()
                owner.submit {}.join()
                val capped = SystemClock.elapsedRealtime() - burst
                bounds(a + "9 beads")
                assertNull(owner.error.value)
                val result = "20k entries launcherToCellMs=$ready nineTapsMs=$elapsed " +
                    "drainWithFenceMs=$drained sixCapTapsWithFenceMs=$capped"
                android.util.Log.i("PendingTapTest", result)
                app.openFileOutput("pending-timing.txt", 0).bufferedWriter().use { it.write(result) }
            }
        }
    }
}
