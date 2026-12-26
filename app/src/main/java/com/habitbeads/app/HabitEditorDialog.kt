package com.habitbeads.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.ViewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.habitbeads.app.data.candidate.WorkingSession

// Activity memory only. Never put editor contents in saved instance state.
internal class HabitDraft(val binding: WorkingSession, val original: Habit?, initialColor: Color) {
    fun belongsTo(current: WorkingSession) = binding === current && current.active
    var habitName by mutableStateOf(original?.name.orEmpty())
    var habitSubtitle by mutableStateOf(original?.subtitle.orEmpty())
    var selectedColor by mutableStateOf(original?.color ?: initialColor)
}

internal class HabitEditorState : ViewModel() {
    var draft by mutableStateOf<HabitDraft?>(null)
        private set

    fun begin(binding: WorkingSession, habit: Habit?, color: Color) {
        if (binding.active) draft = HabitDraft(binding, habit, color)
    }

    fun consume(expected: HabitDraft): Boolean {
        if (draft !== expected) return false
        draft = null
        return expected.binding.active
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HabitEditorDialog(
    title: String,
    draft: HabitDraft,
    colorOptions: List<Color> = habitColors,
    premiumUnlocked: Boolean,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Color) -> Unit,
    onPremiumRequested: () -> Unit,
    onRequestDelete: (() -> Unit)?
) {
    var red by remember { mutableStateOf(android.graphics.Color.red(draft.selectedColor.toArgb()).toFloat()) }
    var green by remember { mutableStateOf(android.graphics.Color.green(draft.selectedColor.toArgb()).toFloat()) }
    var blue by remember { mutableStateOf(android.graphics.Color.blue(draft.selectedColor.toArgb()).toFloat()) }

    fun setCustomColor() {
        draft.selectedColor = Color(red / 255f, green / 255f, blue / 255f)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = draft.habitName,
                    onValueChange = { draft.habitName = it.take(60) },
                    singleLine = true,
                    label = { Text("Habit title") }
                )
                OutlinedTextField(
                    value = draft.habitSubtitle,
                    onValueChange = { draft.habitSubtitle = it.take(70) },
                    singleLine = true,
                    label = { Text("Subtitle, optional") }
                )
                Text("Color", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    colorOptions.forEachIndexed { index, color ->
                        val selected = color.toArgb() == draft.selectedColor.toArgb()
                        val borderColor = if (selected) MaterialTheme.colorScheme.onSurface else color
                        Box(
                            modifier = Modifier
                                .size(if (selected) 30.dp else 26.dp)
                                .clip(CircleShape)
                                .background(borderColor)
                                .padding(3.dp)
                                .clip(CircleShape)
                                .background(color)
                                .semantics { contentDescription = "Select habit color ${index + 1}" }
                                .combinedClickable(onClick = {
                                    draft.selectedColor = color
                                    red = android.graphics.Color.red(color.toArgb()).toFloat()
                                    green = android.graphics.Color.green(color.toArgb()).toFloat()
                                    blue = android.graphics.Color.blue(color.toArgb()).toFloat()
                                })
                        )
                    }
                }
                if (premiumUnlocked) {
                    Text("Custom color", style = MaterialTheme.typography.bodyMedium)
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(draft.selectedColor)
                    )
                    ColorSlider(label = "Red", value = red, onValueChange = { red = it; setCustomColor() })
                    ColorSlider(label = "Green", value = green, onValueChange = { green = it; setCustomColor() })
                    ColorSlider(label = "Blue", value = blue, onValueChange = { blue = it; setCustomColor() })
                } else {
                    OutlinedButton(onClick = onPremiumRequested) { Text("Custom color requires premium") }
                }
                if (onRequestDelete != null) {
                    TextButton(onClick = onRequestDelete) { Text("Delete habit") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(draft.habitName, draft.habitSubtitle, draft.selectedColor) }) { Text(confirmText) } },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ColorSlider(label: String, value: Float, onValueChange: (Float) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("$label ${value.roundToInt()}", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..255f,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
