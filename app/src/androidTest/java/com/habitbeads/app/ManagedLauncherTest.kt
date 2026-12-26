package com.habitbeads.app

import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.test.platform.app.InstrumentationRegistry
import com.habitbeads.app.backup.BackupCodec
import com.habitbeads.app.data.DatabaseProvider
import com.habitbeads.app.data.candidate.TrackerEdit
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Run only after the host's clean-emulator fence and exact synthetic 20k checks.
class ManagedLauncherTest {
    @Test fun staleCommandsAndReopen() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("fixture") == "disposable-20k")
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        inst.startActivitySync(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val owner = DatabaseProvider.tracker(app)
        runBlocking {
            withTimeout(180_000L) {
                val old = owner.view.filterNotNull().first()
                check(old.habits.map { it.id } == listOf(1,2,4,3) && old.habits[2].name == "SmokeHabit" ||
                    old.binding.identity.epoch > 1 && old.habits[2].name == "SmokeHabit")
                check(old.counts.size == 20002 && !old.premium)
                if (args.getString("mode") == "inspect") {
                    check(old.binding.identity.epoch == 4L && old.habits[2].subtitle == "AfterSwitch")
                    check(old.goals[3] == 5)
                    check(old.counts["3:${recentDays().last().dateKey}"] == 9)
                    return@withTimeout
                }
                check(old.binding.identity.epoch == 1L && old.revision == 21L)
                val day = recentDays().last().dateKey
                val staleDraft = HabitDraft(old.binding,old.habits.first(),old.habits.first().color)
                lateinit var bytes: ByteArray
                owner.export(old.binding) { bytes = it }
                val stale = owner.preview(old) { bytes.inputStream() }
                owner.adjust(old,4,day,-1).join()
                owner.confirm(stale).join()
                val original = checkNotNull(owner.view.value)
                check(original.binding === old.binding && original.counts["4:$day"] == 7)
                val cancelled = owner.preview(original) { bytes.inputStream() }
                val token = owner.preview(original) { bytes.inputStream() }
                owner.confirm(cancelled).join()
                check(old.binding.active)
                val before = owner.safetyBytes(old.binding)
                val start = SystemClock.elapsedRealtime()
                val switch = owner.confirm(token)
                val late = owner.adjust(original,4,day,1)
                switch.join()
                late.join()
                val switched = SystemClock.elapsedRealtime()-start
                val next = checkNotNull(owner.view.value)
                check(next.binding.identity.epoch == 2L && !old.binding.active)
                check(!staleDraft.belongsTo(next.binding))
                owner.edit(original, TrackerEdit.ResetConfirmed).join()
                owner.confirm(token).join()
                var opened = false
                check(runCatching { owner.export(old.binding) { opened = true } }.isFailure)
                check(!opened)
                check(runCatching { owner.preview(original) { bytes.inputStream() } }.isFailure)
                owner.export(next.binding) {
                    val data = BackupCodec.decode(it.inputStream())
                    check(data.copy(exportedAt = BackupCodec.decode(bytes.inputStream()).exportedAt) ==
                        BackupCodec.decode(bytes.inputStream()))
                }
                val burst = SystemClock.elapsedRealtime()
                List(6) { owner.adjust(next,3,day,1) }.forEach { it.join() }
                val elapsed = SystemClock.elapsedRealtime()-burst
                val tapped = checkNotNull(owner.view.value)
                check(tapped.counts["3:$day"] == 9)
                val row = tapped.habits[2]
                val mark = SystemClock.elapsedRealtime()
                owner.edit(tapped,TrackerEdit.Rename(3,row.name,"AfterSwitch",
                    row.color.toArgb())).join()
                owner.edit(checkNotNull(owner.view.value),TrackerEdit.Goal(3,5)).join()
                val edit = SystemClock.elapsedRealtime()-mark
                val edited = checkNotNull(owner.view.value)
                check(edited.revision == next.revision+3)
                val image = owner.safetyBytes(edited.binding)
                val undo = owner.preview(edited,null)
                owner.confirm(undo).join()
                val back = checkNotNull(owner.view.value)
                assertArrayEquals(before,owner.safetyBytes(back.binding))
                owner.confirm(owner.preview(back,null)).join()
                val again = checkNotNull(owner.view.value)
                assertArrayEquals(image,owner.safetyBytes(again.binding))
                assertNull(owner.error.value)
                inst.sendStatus(2,android.os.Bundle().apply {
                    putString("proof","20k switchMs=$switched burstToCapMs=$elapsed renameAndGoalMs=$edit")
                })
            }
        }
    }
}
