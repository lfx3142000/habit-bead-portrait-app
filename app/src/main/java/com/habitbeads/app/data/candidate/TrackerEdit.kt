package com.habitbeads.app.data.candidate

import com.habitbeads.app.AppThemeChoice

// No arbitrary transaction or repository handle escapes the scratch database.
// A caller must submit the displayed session and revision with each command.
internal sealed class TrackerEdit {
    class Add(val name: String, val subtitle: String, val color: Int) : TrackerEdit()
    class Rename(val id: Int, val name: String, val subtitle: String, val color: Int) : TrackerEdit()
    class Goal(val id: Int, val days: Int?) : TrackerEdit()
    class Reorder(ids: List<Int>) : TrackerEdit() {
        private val order = ids.toList()
        fun snapshot() = order.toList()
    }
    class Theme(val choice: AppThemeChoice) : TrackerEdit()
    class Numbers(val visible: Boolean) : TrackerEdit()
    class ArchiveConfirmed(val id: Int) : TrackerEdit()
    object ResetConfirmed : TrackerEdit()
}
