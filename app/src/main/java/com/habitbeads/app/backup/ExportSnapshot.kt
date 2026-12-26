package com.habitbeads.app.backup

import com.habitbeads.app.data.candidate.CandidateState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// The export query orders history by active row position, then local date.
internal fun CandidateState.toBackup(): BackupV1 {
    val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val refs = habits.mapIndexed { index, row -> row.id to index + 1 }.toMap()
    return BackupV1(
        utc.format(Date()),
        habits.map { row ->
            BackupHabit(refs.getValue(row.id), row.name, row.subtitle,
                String.format(Locale.ROOT, "#%08X", row.colorArgb), row.target, row.weeklyGoal)
        },
        entries.map { BackupEntry(refs.getValue(it.habitId), it.dateKey, it.count) },
        BackupPreferences(settings.theme, settings.showBeadNumbers)
    )
}
