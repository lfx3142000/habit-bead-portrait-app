package com.habitbeads.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import com.habitbeads.app.data.DatabaseProvider
import com.habitbeads.app.data.HabitRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val AddButtonBlue = Color(0xFF3F6DDB)
private val MinLandscapeCellSize = 54.dp
private val LandscapeHabitColumnWidth = 220.dp
private const val FreeHabitLimit = 5

@Composable
fun HabitTrackerScreen(
    themeChoice: AppThemeChoice,
    onThemeChoiceChange: (AppThemeChoice) -> Unit,
    showBeadNumbers: Boolean,
    onShowBeadNumbersChange: (Boolean) -> Unit,
    premiumUnlocked: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember(context) {
        val database = DatabaseProvider.getDatabase(context)
        HabitRepository(database.habitDao(), database.habitEntryDao())
    }
    var isLoaded by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showOptionsDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var showPremiumDialog by remember { mutableStateOf(false) }
    var habitToEdit by remember { mutableStateOf<Habit?>(null) }
    var habitToDelete by remember { mutableStateOf<Habit?>(null) }
    val habits = remember { mutableStateListOf<Habit>() }
    val counts = remember { mutableStateMapOf<String, Int>() }
    var days by remember { mutableStateOf(recentDays()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            days = recentDays()
        }
    }
    val horizontalScrollState = rememberScrollState()
    val verticalScrollState = rememberScrollState()
    val habitColorOptions = remember(themeChoice) { habitColorsForTheme(themeChoice) }

    suspend fun reloadFromRoom() {
        habits.clear()
        habits.addAll(repository.loadHabits())
        counts.clear()
        counts.putAll(repository.loadCounts())
        isLoaded = true
    }

    LaunchedEffect(repository) { reloadFromRoom() }

    fun moveHabit(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in habits.indices || toIndex !in habits.indices) return
        val habit = habits.removeAt(fromIndex)
        habits.add(toIndex, habit)
        scope.launch {
            repository.saveHabitOrder(habits.toList())
            HabitWidgetUpdater.updateAll(context)
        }
    }

    fun deleteHabit(habit: Habit) {
        habits.removeAll { it.id == habit.id }
        val prefix = "${habit.id}:"
        counts.keys.filter { it.startsWith(prefix) }.forEach { counts.remove(it) }
        scope.launch {
            repository.archiveHabit(habit.id)
            saveWeeklyGoal(context, habit.id, null)
            HabitWidgetUpdater.updateAll(context)
        }
    }

    fun resetAllData() {
        scope.launch {
            isLoaded = false
            repository.resetToDefaults()
            clearWeeklyGoals(context)
            reloadFromRoom()
            HabitWidgetUpdater.updateAll(context)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val isLandscape = maxWidth > maxHeight
        val horizontalPadding = if (isLandscape) 36.dp else 16.dp
        val topPadding = if (isLandscape) 18.dp else 72.dp
        val contentMaxWidth = maxWidth

        LaunchedEffect(isLoaded, habits.size, isLandscape) {
            if (isLoaded && habits.isNotEmpty() && !isLandscape) {
                withFrameNanos { }
                withFrameNanos { }
                horizontalScrollState.scrollTo(horizontalScrollState.maxValue)
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = contentMaxWidth)
                .fillMaxSize()
                .statusBarsPadding()
                .padding(start = horizontalPadding, end = horizontalPadding, top = topPadding, bottom = 18.dp)
        ) {
            TrackerTopBar(
                onOptions = { showOptionsDialog = true },
                onAddHabit = {
                    if (!premiumUnlocked && habits.size >= FreeHabitLimit) {
                        showPremiumDialog = true
                    } else {
                        showAddDialog = true
                    }
                }
            )

            Spacer(modifier = Modifier.height(if (isLandscape) 12.dp else 18.dp))

            when {
                !isLoaded -> LoadingHabitState()
                habits.isEmpty() -> EmptyHabitState(onAddHabit = { showAddDialog = true })
                else -> PortraitTrackerCard(
                    habits = habits,
                    days = days,
                    counts = counts,
                    isLandscape = isLandscape,
                    showBeadNumbers = showBeadNumbers,
                    horizontalScrollState = horizontalScrollState,
                    verticalScrollState = verticalScrollState,
                    onEditHabit = { habitToEdit = it },
                    onMoveHabit = ::moveHabit,
                    onIncrement = { habit, day, count ->
                        val key = "${habit.id}:${day.dateKey}"
                        val next = (count + 1).coerceAtMost(9)
                        counts[key] = next
                        scope.launch {
                            repository.saveCount(habit.id, day.dateKey, next)
                            HabitWidgetUpdater.updateAll(context)
                        }
                    },
                    onDecrement = { habit, day, count ->
                        val key = "${habit.id}:${day.dateKey}"
                        val next = (count - 1).coerceAtLeast(0)
                        if (next == 0) counts.remove(key) else counts[key] = next
                        scope.launch {
                            repository.saveCount(habit.id, day.dateKey, next)
                            HabitWidgetUpdater.updateAll(context)
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(if (isLandscape) 18.dp else 30.dp))
            Text(
                "Your data is stored locally on this device.",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF6D7079)
            )
        }
    }

    if (showAddDialog) {
        HabitEditorDialog(
            title = "Add habit",
            initialHabit = null,
            colorOptions = habitColorOptions,
            premiumUnlocked = premiumUnlocked,
            confirmText = "Add",
            onDismiss = { showAddDialog = false },
            onConfirm = { name, subtitle, color ->
                val trimmed = name.trim()
                if (trimmed.isNotEmpty()) {
                    scope.launch {
                        val added = repository.addHabit(trimmed, subtitle.trim(), color, habits.size)
                        habits.add(added)
                        HabitWidgetUpdater.updateAll(context)
                    }
                }
                showAddDialog = false
            },
            onPremiumRequested = {
                showAddDialog = false
                showPremiumDialog = true
            },
            onRequestDelete = null
        )
    }

    habitToEdit?.let { habit ->
        HabitEditorDialog(
            title = "Edit habit",
            initialHabit = habit,
            colorOptions = habitColorOptions,
            premiumUnlocked = premiumUnlocked,
            confirmText = "Save",
            onDismiss = { habitToEdit = null },
            onConfirm = { name, subtitle, color ->
                val trimmed = name.trim()
                if (trimmed.isNotEmpty()) {
                    val index = habits.indexOfFirst { it.id == habit.id }
                    if (index >= 0) {
                        val updated = habit.copy(name = trimmed, subtitle = subtitle.trim(), color = color)
                        habits[index] = updated
                        scope.launch {
                            repository.updateHabit(updated, index)
                            HabitWidgetUpdater.updateAll(context)
                        }
                    }
                }
                habitToEdit = null
            },
            onPremiumRequested = {
                habitToEdit = null
                showPremiumDialog = true
            },
            onRequestDelete = {
                habitToEdit = null
                habitToDelete = habit
            }
        )
    }

    habitToDelete?.let { habit ->
        AlertDialog(
            onDismissRequest = { habitToDelete = null },
            title = { Text("Delete habit?") },
            text = { Text("Delete ${habit.name} and its saved bead history? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteHabit(habit)
                    habitToDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { OutlinedButton(onClick = { habitToDelete = null }) { Text("Cancel") } }
        )
    }

    if (showOptionsDialog) {
        OptionsDialog(
            habits = habits,
            days = days,
            counts = counts,
            isLoaded = isLoaded,
            themeChoice = themeChoice,
            onThemeChoiceChange = onThemeChoiceChange,
            showBeadNumbers = showBeadNumbers,
            onShowBeadNumbersChange = onShowBeadNumbersChange,
            premiumUnlocked = premiumUnlocked,
            onPremiumRequested = { showPremiumDialog = true },
            onReset = {
                showOptionsDialog = false
                showResetDialog = true
            },
            onDismiss = { showOptionsDialog = false }
        )
    }

    if (showResetDialog) {
        val cancelFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Erase all habits and restore defaults?") },
            text = { Text("This permanently deletes all your habits, bead history and weekly goals, then restores the default habits. You can’t undo this.") },
            confirmButton = {
                TextButton(onClick = {
                    resetAllData()
                    showResetDialog = false
                }) {
                    Text("Erase all habits", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showResetDialog = false },
                    modifier = Modifier.focusRequester(cancelFocus)
                ) { Text("Cancel") }
                LaunchedEffect(cancelFocus) { cancelFocus.requestFocus() }
            }
        )
    }

    if (showPremiumDialog) {
        PremiumDialog(onDismiss = { showPremiumDialog = false })
    }
}

@Composable
private fun TrackerTopBar(onOptions: () -> Unit, onAddHabit: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Habit Beads",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF161820)
            )
            Text(
                "Tap to add a bead. Hold to remove one.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color(0xFF777A83),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onOptions, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(R.drawable.ic_options_24),
                    contentDescription = "Options",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Surface(
                onClick = onAddHabit,
                modifier = Modifier.size(48.dp),
                shape = RoundedCornerShape(14.dp),
                color = AddButtonBlue,
                shadowElevation = 3.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_add_24), contentDescription = "Add habit", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun PortraitTrackerCard(
    habits: List<Habit>,
    days: List<DayInfo>,
    counts: Map<String, Int>,
    isLandscape: Boolean,
    showBeadNumbers: Boolean,
    horizontalScrollState: androidx.compose.foundation.ScrollState,
    verticalScrollState: androidx.compose.foundation.ScrollState,
    onEditHabit: (Habit) -> Unit,
    onMoveHabit: (Int, Int) -> Unit,
    onIncrement: (Habit, DayInfo, Int) -> Unit,
    onDecrement: (Habit, DayInfo, Int) -> Unit
) {
    val habitColumnWidth = if (isLandscape) LandscapeHabitColumnWidth else HabitColumnWidth

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.32f), RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 2.dp
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val availableGridWidth = maxWidth - habitColumnWidth
            val fitsLandscape = isLandscape && availableGridWidth >= MinLandscapeCellSize * days.size.toFloat()
            val gridCellSize = when {
                fitsLandscape -> availableGridWidth / days.size.toFloat()
                isLandscape -> MinLandscapeCellSize
                else -> CellSize
            }
            val gridModifier = if (fitsLandscape) Modifier.width(availableGridWidth) else Modifier.horizontalScroll(horizontalScrollState)
            val bodyMaxHeight = if (isLandscape) 216.dp else 386.dp

            Column(modifier = Modifier.heightIn(max = if (isLandscape) 260.dp else 430.dp)) {
                Row {
                    Box(
                        modifier = Modifier
                            .width(habitColumnWidth)
                            .height(44.dp)
                            .background(MaterialTheme.colorScheme.surface)
                            .border(width = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
                    )
                    Row(modifier = gridModifier) {
                        days.forEach { day ->
                            Box(
                                modifier = Modifier
                                    .width(gridCellSize)
                                    .background(
                                        if (day.isToday) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        }
                                    )
                            ) {
                                DayHeader(day, cellSize = gridCellSize)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .heightIn(max = bodyMaxHeight)
                        .verticalScroll(verticalScrollState)
                ) {
                    Column(
                        modifier = Modifier
                            .width(habitColumnWidth)
                            .background(MaterialTheme.colorScheme.surface)
                            .border(width = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
                    ) {
                        habits.forEachIndexed { index, habit ->
                            HabitNameCell(
                                habit = habit,
                                canMoveUp = index > 0,
                                canMoveDown = index < habits.lastIndex,
                                rowHeight = gridCellSize,
                                onEdit = { onEditHabit(habit) },
                                onMoveUp = { onMoveHabit(index, index - 1) },
                                onMoveDown = { onMoveHabit(index, index + 1) }
                            )
                        }
                    }

                    Row(modifier = gridModifier) {
                        days.forEach { day ->
                            Column(
                                modifier = Modifier
                                    .width(gridCellSize)
                                    .background(
                                        if (day.isToday) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        }
                                    )
                            ) {
                                habits.forEach { habit ->
                                    val key = "${habit.id}:${day.dateKey}"
                                    val count = counts[key] ?: 0
                                    BeadCell(
                                        habitName = habit.name,
                                        day = day,
                                        count = count,
                                        color = habit.color,
                                        isToday = day.isToday,
                                        showNumber = showBeadNumbers,
                                        cellSize = gridCellSize,
                                        onIncrement = { onIncrement(habit, day, count) },
                                        onDecrement = { onDecrement(habit, day, count) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionsDialog(
    habits: List<Habit>,
    days: List<DayInfo>,
    counts: Map<String, Int>,
    isLoaded: Boolean,
    themeChoice: AppThemeChoice,
    onThemeChoiceChange: (AppThemeChoice) -> Unit,
    showBeadNumbers: Boolean,
    onShowBeadNumbersChange: (Boolean) -> Unit,
    premiumUnlocked: Boolean,
    onPremiumRequested: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val buildLabel = remember(context) {
        @Suppress("DEPRECATION") // The integer flags overload supports API 24–32.
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        installedBuildLabel(info.versionName, PackageInfoCompat.getLongVersionCode(info))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Options") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isLoaded && habits.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Hide last 7 days" else "Show last 7 days")
                    }
                    if (expanded) {
                        Text("Days with beads, including today", style = MaterialTheme.typography.bodySmall)
                        habits.forEach { habit ->
                            val active = activeDaysLastWeek(habit.id, days, counts)
                            WeeklyGoalRow(habit, active)
                        }
                    }
                }
                Text("Color palette", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AppThemeChoice.values().forEach { choice ->
                        if (choice == themeChoice) {
                            Button(onClick = { onThemeChoiceChange(choice) }) { Text(choice.label) }
                        } else {
                            OutlinedButton(onClick = { onThemeChoiceChange(choice) }) { Text(choice.label) }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bead numbers", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        Text("Show counts inside filled beads", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = showBeadNumbers, onCheckedChange = onShowBeadNumbersChange)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Premium", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        Text(
                            if (premiumUnlocked) "Unlimited habits and custom colors unlocked" else "Free plan includes up to $FreeHabitLimit habits",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!premiumUnlocked) {
                        OutlinedButton(onClick = onPremiumRequested) { Text("Unlock") }
                    }
                }
                OutlinedButton(onClick = onPremiumRequested, enabled = !premiumUnlocked) {
                    Text(if (premiumUnlocked) "Custom colors unlocked" else "Custom colors require premium")
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Build", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    Text(buildLabel, style = MaterialTheme.typography.bodySmall)
                    Text("Storage: local Room database", style = MaterialTheme.typography.bodySmall)
                    Text("Long press a habit row and drag to reorder.", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = onReset) { Text("Erase all habits and restore defaults…") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun PremiumDialog(
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Unlock Habit Beads") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Free includes up to $FreeHabitLimit habits.")
                Text("One-time premium unlock adds unlimited habits plus custom bead and background colors.")
                Text("No subscription. No ads. No cloud backup.")
                Text("Google Play Billing still needs the one-time product configured before this button can charge users.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

internal fun weeklyProgressLabel(active: Int, goal: Int?): String {
    val days = if (active == 1) "1 day" else "$active days"
    return if (goal == null || active < goal) days else "$days · Goal met"
}

@Composable
private fun WeeklyGoalRow(habit: Habit, active: Int) {
    val context = LocalContext.current
    var goal by remember(habit.id) { mutableStateOf(loadWeeklyGoal(context, habit.id)) }
    var open by remember(habit.id) { mutableStateOf(false) }

    fun selectGoal(days: Int?) {
        saveWeeklyGoal(context, habit.id, days)
        goal = days
        open = false
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(habit.name)
            Text(weeklyProgressLabel(active, goal), style = MaterialTheme.typography.bodySmall)
        }
        Box {
            TextButton(onClick = { open = true }) {
                Text(when (goal) {
                    null -> "Set goal"
                    1 -> "Goal 1 day"
                    else -> "Goal $goal days"
                })
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("No goal") }, onClick = { selectGoal(null) })
                weeklyGoalRange.forEach { days ->
                    DropdownMenuItem(
                        text = { Text(if (days == 1) "1 day" else "$days days") },
                        onClick = { selectGoal(days) }
                    )
                }
            }
        }
    }
}

internal fun installedBuildLabel(versionName: String?, versionCode: Long): String =
    if (versionName.isNullOrBlank()) "Build $versionCode" else "v$versionName · Build $versionCode"
