package app.dayshift.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dayshift.BuildConfig
import app.dayshift.data.ActiveTimer
import app.dayshift.data.ActivityCategory
import app.dayshift.data.CounterEntry
import app.dayshift.data.CounterItem
import app.dayshift.data.DayLogEntry
import app.dayshift.data.DayShiftJson
import app.dayshift.data.DaySnapshot
import app.dayshift.data.DayTimeSummary
import app.dayshift.data.Subtask
import app.dayshift.data.DayPart
import app.dayshift.data.TaskGroup
import app.dayshift.data.TaskDraft
import app.dayshift.data.groupTasks
import app.dayshift.data.TaskItem
import org.json.JSONObject
import java.time.ZoneId
import java.util.Locale

sealed interface QuickAction {
    data object AddTask : QuickAction
    data class AddLog(val date: String? = null) : QuickAction
    data class LogCounter(val counterId: String?) : QuickAction
}

@Composable
fun DayShiftRoot(
    vm: MainViewModel,
    initialQuickAction: QuickAction? = null,
    onQuickActionConsumed: () -> Unit = {},
) {
    var showSettings by remember { mutableStateOf(!vm.isConfigured) }
    var showGraphs by remember { mutableStateOf(false) }
    var addingTask by remember { mutableStateOf(false) }
    var newTaskPart by remember { mutableStateOf(DayPart.ANYTIME) }
    var editingTask by remember { mutableStateOf<TaskItem?>(null) }
    var timingTask by remember { mutableStateOf<TaskItem?>(null) }
    var showCreateCounter by remember { mutableStateOf(false) }
    var editingCounter by remember { mutableStateOf<CounterItem?>(null) }
    var loggingCounter by remember { mutableStateOf<CounterItem?>(null) }
    var addingLog by remember { mutableStateOf(false) }
    var addingLogDate by remember { mutableStateOf<String?>(null) }
    var editingLog by remember { mutableStateOf<DayLogEntry?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }

    LaunchedEffect(initialQuickAction, vm.snapshot) {
        if (initialQuickAction != null && vm.isConfigured) {
            showSettings = false
            showGraphs = false
            when (initialQuickAction) {
                QuickAction.AddTask -> {
                    newTaskPart = DayPart.ANYTIME
                    addingTask = true
                    onQuickActionConsumed()
                }
                is QuickAction.AddLog -> {
                    addingLogDate = initialQuickAction.date
                    addingLog = true
                    onQuickActionConsumed()
                }
                is QuickAction.LogCounter -> {
                    val counters = vm.snapshot?.counters.orEmpty()
                    val target = counters.firstOrNull { it.id == initialQuickAction.counterId }
                        ?: counters.firstOrNull()
                    if (target != null) {
                        loggingCounter = target
                        onQuickActionConsumed()
                    }
                }
            }
        }
    }

    DayShiftTheme {
        if (showSettings) {
            SettingsScreen(
                vm = vm,
                canClose = vm.isConfigured,
                onClose = { showSettings = false },
            )
        } else if (showGraphs) {
            TimeGraphsScreen(
                vm = vm,
                onClose = { showGraphs = false },
                onLogTime = {
                    addingLogDate = null
                    addingLog = true
                },
            )
        } else {
            TodayScreen(
                vm = vm,
                onOpenSettings = { showSettings = true },
                onOpenGraphs = { showGraphs = true },
                onOpenDatePicker = { showDatePicker = true },
                onAddTask = { part ->
                    newTaskPart = part
                    addingTask = true
                },
                onEditTask = { editingTask = it },
                onLogDuration = { timingTask = it },
                onCreateCounter = { showCreateCounter = true },
                onEditCounter = { editingCounter = it },
                onLogCounter = { loggingCounter = it },
                onAddLog = {
                    addingLogDate = null
                    addingLog = true
                },
                onEditLog = { editingLog = it },
            )
        }

        if (addingTask) {
            TaskEditorDialog(
                existing = null,
                defaultRepeatRule = "none",
                defaultTimeOfDay = newTaskPart.key,
                onDismiss = { addingTask = false },
                onSave = { draft ->
                    vm.createTask(draft)
                    addingTask = false
                },
                onDelete = null,
            )
        }

        editingTask?.let { task ->
            val refDate = vm.snapshot?.logicalDate ?: vm.snapshot?.currentLogicalDate
            TaskEditorDialog(
                existing = task,
                refDate = refDate,
                defaultRepeatRule = task.repeatRule,
                defaultTimeOfDay = task.timeOfDay,
                onBackfillDay = { dateStr, nextState ->
                    vm.backfillTaskDay(task.id, dateStr, nextState) { updated ->
                        editingTask = updated
                    }
                },
                onDismiss = { editingTask = null },
                onSave = { draft ->
                    vm.updateTask(task.id, draft)
                    editingTask = null
                },
                onDelete = {
                    vm.deleteTask(task.id)
                    editingTask = null
                },
            )
        }

        timingTask?.let { task ->
            TaskDurationDialog(
                task = task,
                onDismiss = { timingTask = null },
                onSave = { mins ->
                    vm.setTaskDuration(task, mins)
                    timingTask = null
                },
            )
        }

        if (showCreateCounter) {
            CounterEditorDialog(
                existing = null,
                onDismiss = { showCreateCounter = false },
                onSave = { name, unit, target, direction, quickAdds, pinned, timeCategory, importance, evalMode, weeklyTarget ->
                    vm.createCounter(name, unit, target, direction, quickAdds, pinned, timeCategory, importance, evalMode, weeklyTarget)
                    showCreateCounter = false
                },
                onDelete = null,
            )
        }

        editingCounter?.let { c ->
            CounterEditorDialog(
                existing = c,
                onDismiss = { editingCounter = null },
                onSave = { name, unit, target, direction, quickAdds, pinned, timeCategory, importance, evalMode, weeklyTarget ->
                    vm.updateCounter(c.id, name, unit, target, direction, quickAdds, pinned, timeCategory, importance, evalMode, weeklyTarget)
                    editingCounter = null
                },
                onDelete = {
                    vm.deleteCounter(c.id)
                    editingCounter = null
                },
            )
        }

        loggingCounter?.let { c ->
            LogCounterDialog(
                counter = c,
                onDismiss = { loggingCounter = null },
                onLog = { amount, label ->
                    vm.addCounterEntry(c.id, amount, label)
                    loggingCounter = null
                },
            )
        }

        if (addingLog) {
            QuickLogDialog(
                existing = null,
                onDismiss = {
                    addingLog = false
                    addingLogDate = null
                },
                onSave = { text, tag, category, durationMin ->
                    vm.addLog(text, tag, category, durationMin, dateOverride = addingLogDate)
                    addingLog = false
                    addingLogDate = null
                },
                onDelete = null,
            )
        }

        editingLog?.let { entry ->
            QuickLogDialog(
                existing = entry,
                onDismiss = { editingLog = null },
                onSave = { text, tag, category, durationMin ->
                    vm.updateLog(entry.id, text, tag, category, durationMin)
                    editingLog = null
                },
                onDelete = {
                    vm.deleteLog(entry.id)
                    editingLog = null
                },
            )
        }

        if (showDatePicker) {
            val snap = vm.snapshot
            val todayStr = snap?.currentLogicalDate ?: java.time.LocalDate.now().toString()
            val shownStr = snap?.logicalDate ?: todayStr
            BackfillDateDialog(
                todayDateStr = todayStr,
                selectedDateStr = shownStr,
                onSelectDate = { d ->
                    vm.jumpToDate(d)
                    showDatePicker = false
                },
                onDismiss = { showDatePicker = false },
            )
        }
    }
}

@Composable
private fun TodayScreen(
    vm: MainViewModel,
    onOpenSettings: () -> Unit,
    onOpenGraphs: () -> Unit,
    onOpenDatePicker: () -> Unit,
    onAddTask: (DayPart) -> Unit,
    onEditTask: (TaskItem) -> Unit,
    onLogDuration: (TaskItem) -> Unit,
    onCreateCounter: () -> Unit,
    onEditCounter: (CounterItem) -> Unit,
    onLogCounter: (CounterItem) -> Unit,
    onAddLog: () -> Unit,
    onEditLog: (DayLogEntry) -> Unit,
) {
    val snap = vm.snapshot
    var expandedCounters by remember { mutableStateOf(setOf<String>()) }
    // Groups with nothing left to do start folded; a tap flips a group from its default, per day
    var flippedGroups by remember(snap?.logicalDate) { mutableStateOf(setOf<DayPart>()) }

    Scaffold(
        containerColor = DSColors.Bg,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onAddTask(DayPart.ANYTIME) },
                containerColor = DSColors.Accent,
                contentColor = DSColors.Bg,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("+", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                HeaderBar(
                    snapshot = snap,
                    isLoading = vm.isLoading,
                    onPrev = { vm.shiftDate(-1) },
                    onNext = { vm.shiftDate(1) },
                    onPickDate = onOpenDatePicker,
                    onGraphs = onOpenGraphs,
                    onRefresh = { vm.refresh() },
                    onSettings = onOpenSettings,
                )
            }

            if (snap != null && !snap.isToday) {
                item {
                    Surface(
                        color = DSColors.Amber.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, DSColors.Amber.copy(alpha = 0.45f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Backfilling ${DayShiftJson.formatLogicalDate(snap.logicalDate)} (${snap.logicalDate})",
                                color = DSColors.Amber,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                color = DSColors.Amber,
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier.clickable { vm.jumpToToday() },
                            ) {
                                Text(
                                    "Today",
                                    color = DSColors.Bg,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }

            item {
                UpdateBanner(
                    state = vm.updateState,
                    onInstall = { vm.downloadAndInstall(it) },
                )
            }

            vm.errorMessage?.let { err ->
                item {
                    Surface(
                        color = DSColors.Red.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, DSColors.Red.copy(alpha = 0.4f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = err,
                                color = DSColors.Red,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.clearError() }) {
                                Text("Dismiss", color = DSColors.Red, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (snap == null) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (vm.isLoading) {
                            CircularProgressIndicator(color = DSColors.Accent)
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Could not load today's data", color = DSColors.Muted)
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = { vm.refresh() }) { Text("Retry") }
                            }
                        }
                    }
                }
            } else {
                // Counters Section Header + Cards
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Counters",
                            color = DSColors.Muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            color = DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                            modifier = Modifier.clickable(onClick = onCreateCounter),
                        ) {
                            Text(
                                "+ Counter",
                                color = DSColors.Amber,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                if (snap.counters.isEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                        ) {
                            Text(
                                "No counters yet — tap + Counter for calories, water, protein, etc.",
                                color = DSColors.Muted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    snap.counters.forEach { counter ->
                        item(key = "counter_${counter.id}") {
                            val isExpanded = counter.id in expandedCounters
                            CounterCard(
                                counter = counter,
                                timezone = snap.settings.timezone,
                                expanded = isExpanded,
                                onToggleExpand = {
                                    expandedCounters = if (isExpanded) {
                                        expandedCounters - counter.id
                                    } else {
                                        expandedCounters + counter.id
                                    }
                                },
                                onQuickAdd = { amount -> vm.addCounterEntry(counter.id, amount) },
                                onCustomLog = { onLogCounter(counter) },
                                onEditCounter = { onEditCounter(counter) },
                                onDeleteEntry = { vm.deleteCounterEntry(it.id) },
                            )
                        }
                    }
                }

                item(key = "quick_log_card") {
                    QuickLogCard(
                        logs = snap.logs,
                        timeSummary = snap.timeSummary,
                        weekSummary = snap.timeWeekSummary,
                        activeTimer = snap.activeTimer,
                        timezone = snap.settings.timezone,
                        onAdd = onAddLog,
                        onEdit = onEditLog,
                        onDelete = { vm.deleteLog(it.id) },
                        onStartTimer = { cat -> vm.startTimer(cat) },
                        onStopTimer = { discard -> vm.stopTimer(discard) },
                        onOpenGraphs = onOpenGraphs,
                    )
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Tasks", color = DSColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            buildString {
                                append("  ·  day ends ${snap.settings.dayStartHour}:00 AM")
                                if (snap.upcomingCount > 0) append(" · ${snap.upcomingCount} later")
                            },
                            color = DSColors.Muted,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val groups = groupTasks(snap.tasks)
                if (groups.isEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                        ) {
                            Text(
                                "No tasks yet — tap + to add one",
                                color = DSColors.Muted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }
                groups.forEach { group ->
                    item(key = "group_${group.part.name}") {
                        val collapsed = group.allDone != (group.part in flippedGroups)
                        GroupCard(
                            group = group,
                            snapshot = snap,
                            collapsed = collapsed,
                            onToggleCollapsed = {
                                flippedGroups = if (group.part in flippedGroups) flippedGroups - group.part
                                else flippedGroups + group.part
                            },
                            onAdd = { onAddTask(group.part) },
                            onToggle = { vm.toggleTask(it) },
                            onSkip = { vm.skipTask(it) },
                            onToggleSubtask = { task, sub -> vm.toggleSubtask(task, sub) },
                            onEdit = onEditTask,
                            onLogDuration = onLogDuration,
                        )
                    }
                }

                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }
}

@Composable
private fun HeaderBar(
    snapshot: DaySnapshot?,
    isLoading: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onPickDate: () -> Unit,
    onGraphs: () -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallChipButton("‹", onClick = onPrev)
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onPickDate),
        ) {
            val title = snapshot?.let { DayShiftJson.formatLogicalDate(it.logicalDate) + " ▾" } ?: "DayShift"
            Text(
                text = title,
                color = if (snapshot?.isToday == false) DSColors.Amber else DSColors.Text,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = when {
                snapshot == null -> "Custom day cycle"
                snapshot.isLateNight -> "🌙 Late night · still ${snapshot.logicalDate} until ${snapshot.settings.dayStartHour}:00"
                snapshot.isToday -> "Tap date to backfill · resets ${snapshot.settings.dayStartHour}:00 AM"
                else -> "Tap date to pick day"
            }
            Text(
                text = subtitle,
                color = if (snapshot?.isLateNight == true) DSColors.Sleep else DSColors.Muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        SmallChipButton("›", onClick = onNext)
        Spacer(Modifier.width(4.dp))
        SmallChipButton("📊", onClick = onGraphs)
        Spacer(Modifier.width(4.dp))
        SmallChipButton(if (isLoading) "…" else "↻", onClick = onRefresh)
        Spacer(Modifier.width(4.dp))
        SmallChipButton("⚙", onClick = onSettings)
    }
}

@Composable
private fun SmallChipButton(label: String, onClick: () -> Unit) {
    Surface(
        color = DSColors.CardElevated,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, DSColors.Border),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = DSColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun UpdateBanner(
    state: UpdateState,
    onInstall: (app.dayshift.update.AppUpdate.Release) -> Unit,
) {
    when (state) {
        is UpdateState.Available -> {
            Surface(
                color = DSColors.Accent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, DSColors.Accent.copy(alpha = 0.5f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Update v${state.release.version} available",
                            color = DSColors.Text,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        )
                        Text(
                            "Installed: v${BuildConfig.VERSION_NAME}",
                            color = DSColors.Muted,
                            fontSize = 12.sp,
                        )
                    }
                    Button(
                        onClick = { onInstall(state.release) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DSColors.Accent,
                            contentColor = DSColors.Bg,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Update", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
        is UpdateState.Downloading -> {
            Surface(
                color = DSColors.CardElevated,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, DSColors.Accent.copy(alpha = 0.4f)),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                    Text(
                        "Downloading v${state.release.version} (${(state.progress * 100).toInt()}%)...",
                        color = DSColors.Text,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = DSColors.Accent,
                        trackColor = DSColors.Border,
                    )
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun CounterCard(
    counter: CounterItem,
    timezone: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onQuickAdd: (Int) -> Unit,
    onCustomLog: () -> Unit,
    onEditCounter: () -> Unit,
    onDeleteEntry: (CounterEntry) -> Unit,
) {
    val barColor = when {
        !counter.hasTarget -> DSColors.Accent
        counter.isMaxLimit && counter.remaining < 0 -> DSColors.Red
        counter.isMaxLimit -> DSColors.Amber
        counter.remaining <= 0 -> DSColors.Green
        else -> DSColors.Accent
    }
    val statusColor = when {
        !counter.hasTarget -> DSColors.Muted
        counter.isMaxLimit && counter.remaining < 0 -> DSColors.Red
        counter.isMaxLimit -> DSColors.Green
        counter.remaining <= 0 -> DSColors.Green
        else -> DSColors.Muted
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            counter.name,
                            color = DSColors.Muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (counter.pinned) {
                            Text("· Widget", color = DSColors.Accent, fontSize = 11.sp)
                        }
                    }
                    if (counter.evaluation != null) {
                        Spacer(Modifier.height(3.dp))
                        EvaluationBadge(evaluation = counter.evaluation)
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            "${counter.total}",
                            color = DSColors.Text,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        val suffix = if (counter.hasTarget) {
                            " / ${counter.target}${counter.unitSuffix}"
                        } else {
                            counter.unitSuffix
                        }
                        if (suffix.isNotEmpty()) {
                            Text(
                                suffix,
                                color = DSColors.Muted,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(bottom = 3.dp),
                            )
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = counter.statusLabel(),
                        color = statusColor,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${counter.entries.size} log${if (counter.entries.size == 1) "" else "s"} ${if (expanded) "▲" else "▼"}",
                            color = DSColors.Muted,
                            fontSize = 11.sp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Edit",
                            color = DSColors.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clickable(onClick = onEditCounter)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            if (counter.hasTarget) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { counter.progressFraction() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = barColor,
                    trackColor = DSColors.CardElevated,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                counter.quickAdds.forEach { amount ->
                    Surface(
                        color = DSColors.CardElevated,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                        modifier = Modifier.clickable { onQuickAdd(amount) },
                    ) {
                        Text(
                            if (amount > 0) "+$amount" else "$amount",
                            color = DSColors.Amber,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
                Surface(
                    color = DSColors.Accent.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, DSColors.Accent.copy(alpha = 0.5f)),
                    modifier = Modifier.clickable(onClick = onCustomLog),
                ) {
                    Text(
                        "+ Custom",
                        color = DSColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
            }

            if (expanded) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = DSColors.Border)
                Spacer(Modifier.height(8.dp))
                if (counter.entries.isEmpty()) {
                    Text("No entries logged for ${counter.logicalDate} yet.", color = DSColors.Muted, fontSize = 13.sp)
                } else {
                    counter.entries.reversed().forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val timeStr = DayShiftJson.formatLocalTime(entry.loggedAt, timezone)
                            Text(
                                timeStr,
                                color = DSColors.Muted,
                                fontSize = 12.sp,
                                modifier = Modifier.width(44.dp),
                            )
                            Text(
                                entry.label,
                                color = DSColors.Text,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (entry.amount > 0) "+${entry.amount}" else "${entry.amount}",
                                color = if (entry.amount > 0) DSColors.Amber else DSColors.Green,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "×",
                                color = DSColors.Muted,
                                fontSize = 16.sp,
                                modifier = Modifier
                                    .clickable { onDeleteEntry(entry) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One time-of-day group; tap the header to fold it. Waiting tasks don't count towards n/m. */
@Composable
private fun GroupCard(
    group: TaskGroup,
    snapshot: DaySnapshot,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onAdd: () -> Unit,
    onToggle: (TaskItem) -> Unit,
    onSkip: (TaskItem) -> Unit,
    onToggleSubtask: (TaskItem, Subtask) -> Unit,
    onEdit: (TaskItem) -> Unit,
    onLogDuration: (TaskItem) -> Unit,
) {
    val accentColor = DSColors.Accent
    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleCollapsed),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${if (collapsed) "▸" else "▾"}  ${group.part.label}",
                    color = DSColors.Text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${group.doneCount}/${group.activeCount}${if (group.allDone) " ✓" else ""}",
                    color = if (group.allDone) DSColors.Green else accentColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(10.dp))
                Surface(
                    color = accentColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable(onClick = onAdd),
                ) {
                    Text(
                        "+ Add",
                        color = accentColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            if (!collapsed) {
                Spacer(Modifier.height(4.dp))
                group.tasks.forEachIndexed { idx, task ->
                    if (idx > 0) HorizontalDivider(color = DSColors.Border.copy(alpha = 0.6f))
                    TaskRow(
                        task = task,
                        accentColor = accentColor,
                        doneTime = if (task.completed) {
                            DayShiftJson.tickTimeOnDay(task.completedAt, snapshot.logicalDate, snapshot.settings)
                        } else {
                            null
                        },
                        waitingLabel = task.availableOn?.takeIf { task.isWaiting }
                            ?.let { DayShiftJson.formatReadyOn(it, snapshot.logicalDate) },
                        onToggle = { onToggle(task) },
                        onSkip = { onSkip(task) },
                        onToggleSubtask = { onToggleSubtask(task, it) },
                        onEdit = { onEdit(task) },
                        onLogDuration = { onLogDuration(task) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TaskRow(
    task: TaskItem,
    accentColor: Color,
    doneTime: String?,
    waitingLabel: String?,
    onToggle: () -> Unit,
    onSkip: () -> Unit,
    onToggleSubtask: (Subtask) -> Unit,
    onEdit: () -> Unit,
    onLogDuration: () -> Unit,
) {
    val ringColor = when {
        task.completed -> accentColor
        task.skipped -> DSColors.Red.copy(alpha = 0.65f)
        task.priority == 3 -> DSColors.Red
        task.priority == 2 -> DSColors.Amber
        task.priority == 1 -> DSColors.Accent
        task.isWaiting -> DSColors.Border
        else -> DSColors.Muted
    }
    // Subtasks are open while the task is open; a done or skipped task folds them.
    var showSubtasks by remember(task.id, task.completed, task.skipped) {
        mutableStateOf(!task.completed && !task.skipped)
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit)
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            task.completed -> accentColor
                            task.skipped -> DSColors.Red.copy(alpha = 0.22f)
                            else -> Color.Transparent
                        }
                    )
                    .border(2.dp, ringColor, CircleShape)
                    .clickable { if (task.skipped) onSkip() else onToggle() },
                contentAlignment = Alignment.Center,
            ) {
                if (task.completed) {
                    Text("✓", color = DSColors.Bg, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                } else if (task.skipped) {
                    Text("✕", color = DSColors.Red, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                }
            }

            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.title,
                    color = if (task.completed || task.skipped || task.isWaiting) DSColors.Muted else DSColors.Text,
                    fontSize = 15.sp,
                    textDecoration = if (task.completed || task.skipped) TextDecoration.LineThrough else TextDecoration.None,
                )
                if (task.evaluation != null) {
                    Spacer(Modifier.height(2.dp))
                    EvaluationBadge(evaluation = task.evaluation)
                }
                val durationLabel = if (task.completed && task.durationMin > 0) {
                    DayShiftJson.formatDuration(task.durationMin)
                } else {
                    null
                }
                val statusText = when {
                    task.skipped -> "✕ Not done"
                    waitingLabel != null -> "⏳ $waitingLabel"
                    durationLabel != null && doneTime != null -> "✓ $durationLabel · ticked $doneTime"
                    durationLabel != null -> "✓ $durationLabel"
                    doneTime != null -> "✓ ticked $doneTime"
                    else -> null
                }
                if (statusText != null) {
                    Text(
                        text = statusText,
                        color = when {
                            task.skipped -> DSColors.Red.copy(alpha = 0.85f)
                            waitingLabel != null -> DSColors.Amber
                            else -> accentColor
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (task.listName.isNotBlank() || task.notes.isNotBlank()) {
                    val meta = buildString {
                        if (task.listName.isNotBlank()) append(task.listName)
                        if (task.listName.isNotBlank() && task.notes.isNotBlank()) append(" · ")
                        if (task.notes.isNotBlank()) append(task.notes)
                    }
                    Text(
                        text = meta,
                        color = DSColors.Muted,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!task.completed && !task.skipped && !task.isWaiting) {
                Spacer(Modifier.width(6.dp))
                Surface(
                    color = DSColors.CardElevated,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.clickable(onClick = onSkip),
                ) {
                    Text(
                        "✕",
                        color = DSColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }

            if (!task.isWaiting || task.completed) {
                Spacer(Modifier.width(6.dp))
                val hasDuration = task.completed && task.durationMin > 0
                Surface(
                    color = if (hasDuration) DSColors.Amber.copy(alpha = 0.16f) else DSColors.CardElevated,
                    shape = RoundedCornerShape(6.dp),
                    border = if (hasDuration) BorderStroke(1.dp, DSColors.Amber.copy(alpha = 0.45f)) else null,
                    modifier = Modifier.clickable(onClick = onLogDuration),
                ) {
                    Text(
                        if (hasDuration) DayShiftJson.formatDuration(task.durationMin) else "⏱",
                        color = if (hasDuration) DSColors.Amber else DSColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }

            if (task.subtasks.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Surface(
                    color = DSColors.CardElevated,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.clickable { showSubtasks = !showSubtasks },
                ) {
                    Text(
                        "${task.subtasksDone}/${task.subtasks.size} ${if (showSubtasks) "▴" else "▾"}",
                        color = if (task.subtasksDone == task.subtasks.size) accentColor else DSColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }

            if (task.isRecurring) {
                Spacer(Modifier.width(6.dp))
                val tag = if (task.streak >= 2) "🔥 ${task.streak}" else "↻"
                Surface(
                    color = DSColors.CardElevated,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        tag,
                        color = if (task.streak >= 2) DSColors.Amber else accentColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
        }

        if (showSubtasks && task.subtasks.isNotEmpty()) {
            Column(modifier = Modifier.padding(start = 34.dp, bottom = 8.dp)) {
                task.subtasks.forEach { sub ->
                    SubtaskRow(subtask = sub, accentColor = accentColor, onToggle = { onToggleSubtask(sub) })
                }
            }
        }
    }
}

@Composable
private fun SubtaskRow(subtask: Subtask, accentColor: Color, onToggle: () -> Unit) {
    val box = RoundedCornerShape(5.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 4.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(box)
                .background(if (subtask.done) accentColor else Color.Transparent)
                .border(1.5.dp, if (subtask.done) accentColor else DSColors.Muted, box),
            contentAlignment = Alignment.Center,
        ) {
            if (subtask.done) {
                Text("✓", color = DSColors.Bg, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = subtask.title,
            color = if (subtask.done) DSColors.Muted else DSColors.Text,
            fontSize = 13.sp,
            textDecoration = if (subtask.done) TextDecoration.LineThrough else TextDecoration.None,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Streak numbers and interactive 28-day backfill grid: tap any day to cycle Done / Not done / Clear. */
@Composable
private fun TaskProgress(
    task: TaskItem,
    refDateStr: String?,
    onBackfillDay: ((dateStr: String, nextState: String) -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatPill("🔥 Streak", task.streak.toString(), Modifier.weight(1f))
            StatPill("Best", task.bestStreak.toString(), Modifier.weight(1f))
            StatPill("Done", "${task.totalDone}×", Modifier.weight(1f))
        }
        if (task.hasLimits) {
            val rules = listOfNotNull(
                task.minGapDays.takeIf { it > 0 }?.let { "at most every $it day${if (it == 1) "" else "s"}" },
                task.maxPerWeek.takeIf { it > 0 }?.let { "max $it× in 7 days" },
            )
            Text(rules.joinToString(", ").replaceFirstChar { it.uppercase() }, color = DSColors.Amber, fontSize = 12.sp)
        }
        if (task.avgDurationMin != null) {
            Text(
                "Avg time: ~${DayShiftJson.formatDuration(task.avgDurationMin)} " +
                    "(from ${task.durationSamples} ${if (task.durationSamples == 1) "log" else "logs"})",
                color = DSColors.Amber,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        if (task.durationLog.isNotEmpty()) {
            Text(
                "Times: " + task.durationLog.joinToString(" · ") { e ->
                    val day = runCatching {
                        java.time.LocalDate.parse(e.date)
                            .format(java.time.format.DateTimeFormatter.ofPattern("EEE d", java.util.Locale.US))
                    }.getOrDefault(e.date)
                    "$day ${DayShiftJson.formatDuration(e.durationMin)}"
                },
                color = DSColors.Muted,
                fontSize = 11.sp,
            )
        }
        if (task.usualTickTime != null) {
            Text(
                "Usually ticked around ~${task.usualTickTime} (rough, from ${task.tickTimeSamples} days)",
                color = DSColors.Text,
                fontSize = 12.sp,
            )
        }
        if (task.tickLog.isNotEmpty()) {
            Text(
                "Ticked: " + task.tickLog.joinToString(" · ") { e ->
                    val day = runCatching {
                        java.time.LocalDate.parse(e.date)
                            .format(java.time.format.DateTimeFormatter.ofPattern("EEE d", java.util.Locale.US))
                    }.getOrDefault(e.date)
                    if (e.time != null) "$day ${e.time}" else "$day (ticked another day)"
                },
                color = DSColors.Muted,
                fontSize = 11.sp,
            )
        }
        if (task.recent.isNotEmpty()) {
            val refDate = runCatching { java.time.LocalDate.parse(refDateStr ?: "") }
                .getOrDefault(java.time.LocalDate.now())
            val len = task.recent.length
            val cells = (0 until len).map { idx ->
                val dayDate = refDate.minusDays((len - 1 - idx).toLong())
                Triple(dayDate, task.recent[idx], dayDate.toString())
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                cells.chunked(7).forEach { week ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        week.forEach { (dayDate, ch, iso) ->
                            val bg = when (ch) {
                                '1' -> DSColors.Green.copy(alpha = 0.25f)
                                'x' -> DSColors.Amber.copy(alpha = 0.22f)
                                '0' -> DSColors.Red.copy(alpha = 0.18f)
                                else -> DSColors.CardElevated
                            }
                            val border = when (ch) {
                                '1' -> DSColors.Green
                                'x' -> DSColors.Amber
                                '0' -> DSColors.Red.copy(alpha = 0.5f)
                                else -> DSColors.Border
                            }
                            val fg = when (ch) {
                                '1' -> DSColors.Green
                                'x' -> DSColors.Amber
                                '0' -> DSColors.Red
                                else -> DSColors.Muted
                            }
                            val nextState = when (ch) {
                                '1' -> "skipped"
                                'x' -> "open"
                                else -> "done"
                            }
                            Surface(
                                color = bg,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, border),
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clickable(enabled = onBackfillDay != null) {
                                        onBackfillDay?.invoke(iso, nextState)
                                    },
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        "${dayDate.dayOfMonth}",
                                        color = fg,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    if (ch == '1' || ch == 'x') {
                                        Text(
                                            if (ch == '1') "✓" else "✕",
                                            color = fg,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Text(
                if (onBackfillDay != null) "Tap any day to backfill: ✓ Done → ✕ Not done → Clear" else "Last 28 days",
                color = DSColors.Muted,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun StatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(color = DSColors.CardElevated, shape = RoundedCornerShape(10.dp), modifier = modifier) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, color = DSColors.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(label, color = DSColors.Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TaskEditorDialog(
    existing: TaskItem?,
    defaultRepeatRule: String,
    defaultTimeOfDay: String,
    refDate: String? = null,
    onBackfillDay: ((dateStr: String, nextState: String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (TaskDraft) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var repeatRule by remember { mutableStateOf(existing?.repeatRule ?: defaultRepeatRule) }
    var repeatDays by remember {
        mutableStateOf((existing?.repeatDays?.takeIf { it.isNotEmpty() } ?: listOf(1, 2, 3, 4, 5)).toSet())
    }
    var listName by remember { mutableStateOf(existing?.listName ?: "") }
    var priority by remember { mutableIntStateOf(existing?.priority ?: 0) }
    var notes by remember { mutableStateOf(existing?.notes ?: "") }
    var timeOfDay by remember { mutableStateOf(existing?.timeOfDay ?: defaultTimeOfDay) }
    var minGapDays by remember { mutableIntStateOf(existing?.minGapDays ?: 0) }
    var maxPerWeek by remember { mutableIntStateOf(existing?.maxPerWeek ?: 0) }
    var defaultDurationText by remember {
        mutableStateOf(if ((existing?.defaultDurationMin ?: 0) > 0) existing!!.defaultDurationMin.toString() else "")
    }
    var timeCategory by remember { mutableStateOf(existing?.timeCategory ?: "") }
    var importance by remember { mutableStateOf(existing?.importance ?: "standard") }
    var evalMode by remember { mutableStateOf(existing?.evalMode ?: "cadence") }
    var weeklyTargetMinText by remember {
        mutableStateOf(if ((existing?.weeklyTargetMin ?: 0) > 0) existing!!.weeklyTargetMin.toString() else "")
    }
    // New subtasks have an empty id; the server assigns one
    val subtasks = remember { mutableStateListOf<Subtask>().apply { addAll(existing?.subtasks.orEmpty()) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = { Text(if (existing == null) "New task" else "Edit task", color = DSColors.Text) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (existing != null && existing.isRecurring) {
                    TaskProgress(
                        task = existing,
                        refDateStr = refDate,
                        onBackfillDay = onBackfillDay,
                    )
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Task title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Repeat", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TogglePill("One-off", repeatRule == "none", DSColors.Accent, { repeatRule = "none" }, Modifier.weight(1f))
                    TogglePill("Daily", repeatRule == "daily", DSColors.Accent, { repeatRule = "daily" }, Modifier.weight(1f))
                    TogglePill("Weekly", repeatRule == "weekly", DSColors.Accent, { repeatRule = "weekly" }, Modifier.weight(1f))
                }
                if (repeatRule == "weekly") {
                    val dayLabels = listOf(1 to "M", 2 to "T", 3 to "W", 4 to "T", 5 to "F", 6 to "S", 7 to "S")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        dayLabels.forEach { (dayNum, lbl) ->
                            val sel = dayNum in repeatDays
                            TogglePill(
                                label = lbl,
                                selected = sel,
                                accent = DSColors.Sleep,
                                onClick = {
                                    repeatDays = if (sel && repeatDays.size > 1) repeatDays - dayNum else repeatDays + dayNum
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                if (repeatRule != "none") {
                    Text("Limits (for things you can do, not must)", color = DSColors.Muted, fontSize = 12.sp)
                    LimitStepper(
                        label = "Min days between",
                        value = minGapDays,
                        max = 30,
                        onChange = { minGapDays = it },
                    )
                    LimitStepper(
                        label = "Max times in 7 days",
                        value = maxPerWeek,
                        max = 7,
                        onChange = { maxPerWeek = it },
                    )
                }
                Text("Time of day", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(DayPart.ANYTIME, DayPart.MORNING, DayPart.DAY, DayPart.EVENING).forEach { part ->
                        TogglePill(
                            part.label,
                            timeOfDay == part.key,
                            DSColors.Sleep,
                            { timeOfDay = part.key },
                            Modifier.weight(1f),
                        )
                    }
                }
                Text("Subtasks", color = DSColors.Muted, fontSize = 12.sp)
                subtasks.forEachIndexed { idx, sub ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = sub.title,
                            onValueChange = { subtasks[idx] = sub.copy(title = it) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { subtasks.removeAt(idx) }) {
                            Text("✕", color = DSColors.Muted)
                        }
                    }
                }
                OutlinedButton(
                    onClick = { subtasks.add(Subtask(id = "", title = "")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("+ Add subtask", color = DSColors.Accent)
                }
                Text("Priority", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TogglePill("None", priority == 0, DSColors.Muted, { priority = 0 }, Modifier.weight(1f))
                    TogglePill("Low", priority == 1, DSColors.Accent, { priority = 1 }, Modifier.weight(1f))
                    TogglePill("Med", priority == 2, DSColors.Amber, { priority = 2 }, Modifier.weight(1f))
                    TogglePill("High", priority == 3, DSColors.Red, { priority = 3 }, Modifier.weight(1f))
                }
                Text("Default time on 1-tap tick (optional)", color = DSColors.Muted, fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = defaultDurationText,
                        onValueChange = { defaultDurationText = it },
                        label = { Text("Minutes (0=off)") },
                        placeholder = { Text("e.g. 10") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    listOf(5, 10, 15, 25, 30).forEach { mins ->
                        val active = defaultDurationText.trim() == mins.toString()
                        Surface(
                            color = if (active) DSColors.Amber.copy(alpha = 0.2f) else DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Amber else DSColors.Border),
                            modifier = Modifier.clickable {
                                defaultDurationText = if (active) "" else mins.toString()
                            },
                        ) {
                            Text(
                                "${mins}m",
                                color = if (active) DSColors.Amber else DSColors.Muted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
                Text("Activity time category (for ⏱ graphs)", color = DSColors.Muted, fontSize = 12.sp)
                TimeCategoryPickerRow(
                    selectedKey = timeCategory,
                    onSelect = { timeCategory = it },
                )
                if (repeatRule != "none") {
                    Text("Importance tier", color = DSColors.Muted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TogglePill("Core", importance == "core", DSColors.Accent, { importance = "core" }, Modifier.weight(1f))
                        TogglePill("Standard", importance == "standard", DSColors.Green, { importance = "standard" }, Modifier.weight(1f))
                        TogglePill("Optional", importance == "optional", DSColors.Muted, { importance = "optional" }, Modifier.weight(1f))
                    }
                    Text("7-day evaluation mode", color = DSColors.Muted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TogglePill("Cadence", evalMode == "cadence", DSColors.Accent, { evalMode = "cadence" }, Modifier.weight(1f))
                        TogglePill("Weekly vol", evalMode == "weekly_volume", DSColors.Amber, { evalMode = "weekly_volume" }, Modifier.weight(1f))
                        TogglePill("Flexible", evalMode == "flexible", DSColors.Muted, { evalMode = "flexible" }, Modifier.weight(1f))
                    }
                    if (evalMode == "weekly_volume") {
                        OutlinedTextField(
                            value = weeklyTargetMinText,
                            onValueChange = { weeklyTargetMinText = it },
                            label = { Text("Weekly target (minutes)") },
                            placeholder = { Text("e.g. 180 (3h/week)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                OutlinedTextField(
                    value = listName,
                    onValueChange = { listName = it },
                    label = { Text("List / tag (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes (optional)") },
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val weeklyMin = weeklyTargetMinText.trim().toIntOrNull()?.coerceIn(0, 10080) ?: 0
                    val defaultMin = defaultDurationText.trim().toIntOrNull()?.coerceIn(0, 1440) ?: 0
                    onSave(
                        TaskDraft(
                            title = title,
                            repeatRule = repeatRule,
                            repeatDays = repeatDays.sorted(),
                            listName = listName,
                            priority = priority,
                            notes = notes,
                            subtasks = subtasks.filter { it.title.isNotBlank() },
                            timeOfDay = timeOfDay,
                            minGapDays = if (repeatRule == "none") 0 else minGapDays,
                            maxPerWeek = if (repeatRule == "none") 0 else maxPerWeek,
                            defaultDurationMin = defaultMin,
                            timeCategory = timeCategory,
                            importance = importance,
                            evalMode = if (repeatRule == "none") "flexible" else evalMode,
                            weeklyTargetMin = if (evalMode == "weekly_volume") weeklyMin else 0,
                        )
                    )
                },
                enabled = title.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("Delete", color = DSColors.Red) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = DSColors.Muted) }
            }
        },
    )
}

@Composable
private fun TaskDurationDialog(
    task: TaskItem,
    onDismiss: () -> Unit,
    onSave: (durationMin: Int) -> Unit,
) {
    var durationText by remember(task.id, task.durationMin) {
        mutableStateOf(if (task.completed && task.durationMin > 0) task.durationMin.toString() else "")
    }
    val basePresets = listOf(5, 10, 15, 20, 30, 45, 60, 90)
    val presets = remember(task.avgDurationMin) {
        val avg = task.avgDurationMin
        if (avg != null && avg > 0 && avg !in basePresets) listOf(avg) + basePresets else basePresets
    }
    val parsedMin = durationText.trim().toIntOrNull()
    val canSave = parsedMin != null && parsedMin in 1..1440

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = { Text("Time spent", color = DSColors.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    task.title,
                    color = DSColors.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (task.completed) "Optional — log how many minutes it took."
                    else "Optional — saving also marks this task done.",
                    color = DSColors.Muted,
                    fontSize = 12.sp,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    presets.forEach { mins ->
                        val active = durationText.trim() == mins.toString()
                        val isAvg = task.avgDurationMin == mins && mins !in basePresets
                        Surface(
                            color = if (active) DSColors.Amber.copy(alpha = 0.22f) else DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Amber else DSColors.Border),
                            modifier = Modifier.clickable {
                                durationText = if (active) "" else mins.toString()
                            },
                        ) {
                            Text(
                                (if (isAvg) "~" else "") + DayShiftJson.formatDuration(mins),
                                color = if (active) DSColors.Amber else DSColors.Muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = durationText,
                    onValueChange = { durationText = it },
                    label = { Text("Minutes") },
                    placeholder = { Text("e.g. 20") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (canSave) onSave(parsedMin!!) },
                enabled = canSave,
            ) {
                Text(if (task.completed) "Save" else "Done & Save")
            }
        },
        dismissButton = {
            Row {
                if (task.completed && task.durationMin > 0) {
                    TextButton(onClick = { onSave(0) }) { Text("Clear", color = DSColors.Red) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = DSColors.Muted) }
            }
        },
    )
}

@Composable
private fun CounterEditorDialog(
    existing: CounterItem?,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        unit: String,
        target: Int,
        direction: String,
        quickAdds: List<Int>,
        pinned: Boolean,
        timeCategory: String,
        importance: String,
        evalMode: String,
        weeklyTarget: Int,
    ) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var unit by remember { mutableStateOf(existing?.unit ?: "") }
    var targetText by remember { mutableStateOf((existing?.target ?: 0).toString()) }
    var direction by remember { mutableStateOf(existing?.direction ?: "min") }
    var quickText by remember {
        mutableStateOf((existing?.quickAdds ?: listOf(1, 5, 10)).joinToString(", "))
    }
    var pinned by remember { mutableStateOf(existing?.pinned ?: true) }
    var timeCategory by remember { mutableStateOf(existing?.timeCategory ?: "") }
    var importance by remember { mutableStateOf(existing?.importance ?: "standard") }
    var evalMode by remember { mutableStateOf(existing?.evalMode ?: "weekly_budget") }
    var weeklyTargetText by remember {
        mutableStateOf(if ((existing?.weeklyTarget ?: 0) > 0) existing!!.weeklyTarget.toString() else "")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = { Text(if (existing == null) "New counter" else "Edit counter", color = DSColors.Text) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    placeholder = { Text("e.g. Calories, Water, Protein") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = unit,
                        onValueChange = { unit = it },
                        label = { Text("Unit") },
                        placeholder = { Text("kcal / ml / g") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = targetText,
                        onValueChange = { targetText = it },
                        label = { Text("Target (0=none)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text("Target mode", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TogglePill(
                        label = "Reach goal (min)",
                        selected = direction == "min",
                        accent = DSColors.Green,
                        onClick = { direction = "min" },
                        modifier = Modifier.weight(1f),
                    )
                    TogglePill(
                        label = "Stay under (max)",
                        selected = direction == "max",
                        accent = DSColors.Amber,
                        onClick = { direction = "max" },
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = quickText,
                    onValueChange = { quickText = it },
                    label = { Text("Quick-add buttons") },
                    placeholder = { Text("100, 200, 350, 500") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Show on home-screen widget", color = DSColors.Text, fontSize = 14.sp)
                    }
                    Switch(checked = pinned, onCheckedChange = { pinned = it })
                }
                Text("Count minutes in Time Graphs (optional)", color = DSColors.Muted, fontSize = 12.sp)
                TimeCategoryPickerRow(
                    selectedKey = timeCategory,
                    onSelect = { timeCategory = it },
                )
                Text("Importance tier", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TogglePill("Core", importance == "core", DSColors.Accent, { importance = "core" }, Modifier.weight(1f))
                    TogglePill("Standard", importance == "standard", DSColors.Green, { importance = "standard" }, Modifier.weight(1f))
                    TogglePill("Optional", importance == "optional", DSColors.Muted, { importance = "optional" }, Modifier.weight(1f))
                }
                Text("7-day evaluation mode", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TogglePill("Weekly avg", evalMode == "weekly_budget", DSColors.Amber, { evalMode = "weekly_budget" }, Modifier.weight(1f))
                    TogglePill("Daily strict", evalMode == "daily_strict", DSColors.Accent, { evalMode = "daily_strict" }, Modifier.weight(1f))
                    TogglePill("Flexible", evalMode == "flexible", DSColors.Muted, { evalMode = "flexible" }, Modifier.weight(1f))
                }
                if (evalMode == "weekly_budget" && direction == "min") {
                    OutlinedTextField(
                        value = weeklyTargetText,
                        onValueChange = { weeklyTargetText = it },
                        label = { Text("Custom weekly target (0 = 7× daily)") },
                        placeholder = { Text("e.g. 900 for 5×180m Work") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val target = targetText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val weekly = weeklyTargetText.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val quick = quickText.split(",")
                        .mapNotNull { it.trim().toIntOrNull() }
                        .filter { it != 0 }
                        .ifEmpty { listOf(1, 5, 10) }
                    onSave(name, unit, target, direction, quick, pinned, timeCategory, importance, evalMode, weekly)
                },
                enabled = name.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("Delete", color = DSColors.Red) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = DSColors.Muted) }
            }
        },
    )
}

/** Horizontal picker for linking a task or minute counter to an activity time category. */
@Composable
private fun TimeCategoryPickerRow(
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val noneSelected = selectedKey.isBlank()
        Surface(
            color = if (noneSelected) DSColors.Accent.copy(alpha = 0.2f) else DSColors.CardElevated,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, if (noneSelected) DSColors.Accent else DSColors.Border),
            modifier = Modifier.clickable { onSelect("") },
        ) {
            Text(
                "None",
                color = if (noneSelected) DSColors.Accent else DSColors.Muted,
                fontSize = 12.sp,
                fontWeight = if (noneSelected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            )
        }
        ActivityCategory.entries.forEach { cat ->
            val active = selectedKey.equals(cat.key, ignoreCase = true)
            val color = TimeColors.forCategory(cat)
            Surface(
                color = if (active) color.copy(alpha = 0.22f) else DSColors.CardElevated,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, if (active) color else DSColors.Border),
                modifier = Modifier.clickable { onSelect(if (active) "" else cat.key) },
            ) {
                Text(
                    cat.shortLabel,
                    color = if (active) color else DSColors.Muted,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/** "Label   − n +" with 0 shown as "off". */
@Composable
private fun LimitStepper(label: String, value: Int, max: Int, onChange: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = DSColors.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = { onChange((value - 1).coerceAtLeast(0)) }, enabled = value > 0) {
            Text("−", fontSize = 18.sp)
        }
        Text(
            if (value == 0) "off" else value.toString(),
            color = if (value == 0) DSColors.Muted else DSColors.Amber,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(32.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        TextButton(onClick = { onChange((value + 1).coerceAtMost(max)) }, enabled = value < max) {
            Text("+", fontSize = 18.sp)
        }
    }
}

@Composable
private fun TogglePill(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = if (selected) accent.copy(alpha = 0.2f) else DSColors.CardElevated,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) accent else DSColors.Border),
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = if (selected) accent else DSColors.Muted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LogCounterDialog(
    counter: CounterItem,
    onDismiss: () -> Unit,
    onLog: (amount: Int, label: String) -> Unit,
) {
    var amountText by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    val amount = amountText.trim().toIntOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = { Text("Log ${counter.name}", color = DSColors.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Amount${if (counter.unit.isNotBlank()) " (${counter.unit})" else ""}") },
                    placeholder = { Text("e.g. 350 or -100") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label / note (optional)") },
                    placeholder = { Text("e.g. Late yogurt") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (amount != null && amount != 0) onLog(amount, label) },
                enabled = amount != null && amount != 0,
            ) {
                Text("Log")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = DSColors.Muted) }
        },
    )
}

@Composable
private fun QuickLogCard(
    logs: List<DayLogEntry>,
    timeSummary: DayTimeSummary,
    weekSummary: DayTimeSummary,
    activeTimer: ActiveTimer?,
    timezone: String,
    onAdd: () -> Unit,
    onEdit: (DayLogEntry) -> Unit,
    onDelete: (DayLogEntry) -> Unit,
    onStartTimer: (String) -> Unit,
    onStopTimer: (Boolean) -> Unit,
    onOpenGraphs: () -> Unit,
) {
    val awakeMin = 16 * 60
    val gapMin = (awakeMin - timeSummary.loggedMin).coerceAtLeast(0)
    val effWeekTarget = weekSummary.targetMin
    val weekProdFrac = if (effWeekTarget > 0) (weekSummary.productiveMin.toFloat() / effWeekTarget.toFloat()).coerceIn(0f, 1f) else 0f
    val weekProdPct = if (effWeekTarget > 0) ((weekSummary.productiveMin * 100f) / effWeekTarget.toFloat()).toInt() else 0
    val weekProdColor = when {
        effWeekTarget <= 0 -> TimeColors.Productive
        weekProdPct >= 85 -> DSColors.Green
        weekProdPct >= 55 -> DSColors.Amber
        else -> DSColors.Accent
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Activity Log",
                        color = DSColors.Text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "Today ${DayShiftJson.formatDurationOrZero(timeSummary.loggedMin)} · Gap ${DayShiftJson.formatDurationOrZero(gapMin)} (16h)",
                        color = DSColors.Muted,
                        fontSize = 11.sp,
                    )
                }
                Surface(
                    color = DSColors.Accent.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable(onClick = onOpenGraphs),
                ) {
                    Text(
                        "Graphs ›",
                        color = DSColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Surface(
                    color = DSColors.Sleep.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable(onClick = onAdd),
                ) {
                    Text(
                        "+ Log",
                        color = DSColors.Sleep,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // Today's stacked bar (Productive + Personal + Leisure vs Unlogged Gap)
            StackedDayProgressBar(summary = timeSummary, baselineMin = awakeMin)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BucketMicroStat("Prod", timeSummary.productiveMin, TimeColors.Productive)
                BucketMicroStat("Leisure", timeSummary.leisureMin, TimeColors.Leisure)
                BucketMicroStat("Personal", timeSummary.personalMin, TimeColors.Personal)
            }

            // Rolling 7-day Productive vs Target + compact 6-category 7d totals
            Surface(
                color = DSColors.CardElevated.copy(alpha = 0.65f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, DSColors.Border),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenGraphs),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "7d Productive",
                            color = DSColors.Muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            if (effWeekTarget > 0) {
                                "${DayShiftJson.formatDurationOrZero(weekSummary.productiveMin)} / ${DayShiftJson.formatDuration(effWeekTarget)} ($weekProdPct%)"
                            } else {
                                DayShiftJson.formatDurationOrZero(weekSummary.productiveMin)
                            },
                            color = weekProdColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (effWeekTarget > 0) {
                        LinearProgressIndicator(
                            progress = { weekProdFrac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = weekProdColor,
                            trackColor = TimeColors.Unlogged,
                        )
                    }
                    ActivityCategory.entries.chunked(3).forEach { rowCats ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            rowCats.forEach { cat ->
                                val c = TimeColors.forCategory(cat)
                                val mins = weekSummary.minutesFor(cat)
                                val tgt = weekSummary.targetFor(cat)
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(c),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            cat.shortLabel,
                                            color = DSColors.Muted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        if (tgt > 0) {
                                            "${DayShiftJson.formatDurationOrZero(mins)}/${DayShiftJson.formatDuration(tgt)}"
                                        } else {
                                            DayShiftJson.formatDurationOrZero(mins)
                                        },
                                        color = if (mins > 0) DSColors.Text else DSColors.Muted.copy(alpha = 0.6f),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Optional 1-tap live timer (stops directly into Activity Log)
            if (activeTimer != null) {
                LiveTimerBanner(
                    timer = activeTimer,
                    onStop = { onStopTimer(false) },
                    onDiscard = { onStopTimer(true) },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Timer:", color = DSColors.Muted, fontSize = 11.sp)
                ActivityCategory.entries.forEach { cat ->
                    val running = activeTimer?.category == cat.key
                    val c = TimeColors.forCategory(cat)
                    Surface(
                        color = if (running) c.copy(alpha = 0.24f) else DSColors.CardElevated,
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, if (running) c else DSColors.Border),
                        modifier = Modifier.clickable {
                            if (running) onStopTimer(false) else onStartTimer(cat.key)
                        },
                    ) {
                        Text(
                            if (running) "■ ${cat.shortLabel}" else "▶ ${cat.shortLabel}",
                            color = if (running) c else DSColors.Muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (logs.isEmpty()) {
                Text(
                    "Log activities with minutes & category — graphs update automatically alongside Work counter & timed tasks.",
                    color = DSColors.Muted,
                    fontSize = 11.sp,
                )
            } else {
                Column {
                    logs.reversed().forEachIndexed { idx, entry ->
                        if (idx > 0) HorizontalDivider(color = DSColors.Border.copy(alpha = 0.6f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onEdit(entry) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            val timeStr = DayShiftJson.formatLocalTime(entry.loggedAt, timezone)
                            Text(
                                timeStr,
                                color = DSColors.Muted,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .width(44.dp)
                                    .padding(top = 1.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    entry.text,
                                    color = DSColors.Text,
                                    fontSize = 14.sp,
                                )
                                if (entry.category.isNotBlank() || entry.tag.isNotBlank() || entry.durationMin > 0) {
                                    Spacer(Modifier.height(4.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val catObj = ActivityCategory.of(entry.category)
                                        if (catObj != null) {
                                            val cc = TimeColors.forCategory(catObj)
                                            Surface(
                                                color = cc.copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    catObj.shortLabel,
                                                    color = cc,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (entry.tag.isNotBlank()) {
                                            Surface(
                                                color = DSColors.Sleep.copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    "#${entry.tag}",
                                                    color = DSColors.Sleep,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (entry.durationMin > 0) {
                                            Surface(
                                                color = DSColors.CardElevated,
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    DayShiftJson.formatDuration(entry.durationMin),
                                                    color = DSColors.Amber,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "×",
                                color = DSColors.Muted,
                                fontSize = 16.sp,
                                modifier = Modifier
                                    .clickable { onDelete(entry) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLogDialog(
    existing: DayLogEntry?,
    onDismiss: () -> Unit,
    onSave: (text: String, tag: String, category: String, durationMin: Int) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var text by remember(existing) { mutableStateOf(existing?.text ?: "") }
    var tag by remember(existing) { mutableStateOf(existing?.tag ?: "") }
    var category by remember(existing) { mutableStateOf(existing?.category ?: "") }
    var durationText by remember(existing) {
        mutableStateOf(if (existing != null && existing.durationMin > 0) existing.durationMin.toString() else "")
    }
    val suggestedTags = listOf("obsession", "warmup", "socialization", "cosplay", "mood")
    val suggestedMins = listOf(15, 30, 60, 120)
    val parsedMin = durationText.trim().toIntOrNull()?.coerceIn(0, 1440) ?: 0
    val durationValid = durationText.isBlank() || (durationText.trim().toIntOrNull()?.let { it in 0..1440 } == true)
    val canSave = durationValid && (text.isNotBlank() || (category.isNotBlank() && parsedMin > 0))

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = {
            Text(
                if (existing == null) "Activity Log" else "Edit Log",
                color = DSColors.Text,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Category (counts automatically in Time Graphs)", color = DSColors.Muted, fontSize = 11.sp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ActivityCategory.entries.chunked(3).forEach { rowCats ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            rowCats.forEach { cat ->
                                val active = category.equals(cat.key, ignoreCase = true)
                                val c = TimeColors.forCategory(cat)
                                Surface(
                                    color = if (active) c.copy(alpha = 0.22f) else DSColors.CardElevated,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, if (active) c else DSColors.Border),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { category = if (active) "" else cat.key },
                                ) {
                                    Text(
                                        cat.shortLabel,
                                        color = if (active) c else DSColors.Muted,
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                ActivityCategory.of(category)?.let { cat ->
                    Text(cat.examples, color = DSColors.Muted, fontSize = 11.sp)
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(if (category.isNotBlank() && parsedMin > 0) "Activity or note (optional)" else "Activity or note") },
                    placeholder = { Text("e.g. Manhwa, Dota 2, MEXT draft, 3D workflow...") },
                    minLines = 1,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = durationText,
                        onValueChange = { durationText = it },
                        label = { Text("Minutes") },
                        placeholder = { Text("0") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    suggestedMins.forEach { mins ->
                        val active = durationText.trim() == mins.toString()
                        Surface(
                            color = if (active) DSColors.Amber.copy(alpha = 0.2f) else DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Amber else DSColors.Border),
                            modifier = Modifier.clickable {
                                durationText = if (active) "" else mins.toString()
                            },
                        ) {
                            Text(
                                DayShiftJson.formatDuration(mins),
                                color = if (active) DSColors.Amber else DSColors.Muted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = tag,
                    onValueChange = { tag = it },
                    label = { Text("Tag (optional)") },
                    placeholder = { Text("e.g. obsession, warmup, socialization") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    suggestedTags.forEach { preset ->
                        val active = tag.trim().equals(preset, ignoreCase = true)
                        Surface(
                            color = if (active) DSColors.Sleep.copy(alpha = 0.22f) else DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Sleep else DSColors.Border),
                            modifier = Modifier.clickable { tag = if (active) "" else preset },
                        ) {
                            Text(
                                "#$preset",
                                color = if (active) DSColors.Sleep else DSColors.Muted,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("Delete log", color = DSColors.Red, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(text, tag, category, parsedMin) },
                enabled = canSave,
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = DSColors.Muted) }
        },
    )
}

@Composable
private fun BackfillDateDialog(
    todayDateStr: String,
    selectedDateStr: String,
    onSelectDate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val today = runCatching { java.time.LocalDate.parse(todayDateStr) }.getOrDefault(java.time.LocalDate.now())
    val selected = runCatching { java.time.LocalDate.parse(selectedDateStr) }.getOrDefault(today)
    // Align a 5-week grid ending on the Sunday of today's week so weekdays line up Mon..Sun
    val daysToSunday = 7 - today.dayOfWeek.value
    val gridEnd = today.plusDays(daysToSunday.toLong())
    val gridStart = gridEnd.minusDays(34) // 5 weeks = 35 days
    val allDates = (0L..34L).map { gridStart.plusDays(it) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = { Text("Jump to Date / Backfill", color = DSColors.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(0L to "Today", 1L to "Yesterday", 2L to "2d ago", 3L to "3d ago").forEach { (ago, label) ->
                        val d = today.minusDays(ago)
                        val active = d == selected
                        Surface(
                            color = if (active) DSColors.Amber.copy(alpha = 0.22f) else DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Amber else DSColors.Border),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onSelectDate(d.toString()) },
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    label,
                                    color = if (active) DSColors.Amber else DSColors.Text,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Weekday header Mon..Sun
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("M", "T", "W", "T", "F", "S", "S").forEach { wd ->
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(wd, color = DSColors.Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    allDates.chunked(7).forEach { week ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            week.forEach { d ->
                                val isFuture = d.isAfter(today.plusDays(1))
                                val isSelected = d == selected
                                val isToday = d == today
                                val bg = when {
                                    isSelected -> DSColors.Amber.copy(alpha = 0.25f)
                                    isToday -> DSColors.Accent.copy(alpha = 0.18f)
                                    isFuture -> Color.Transparent
                                    else -> DSColors.CardElevated
                                }
                                val border = when {
                                    isSelected -> DSColors.Amber
                                    isToday -> DSColors.Accent
                                    isFuture -> DSColors.Border.copy(alpha = 0.3f)
                                    else -> DSColors.Border
                                }
                                Surface(
                                    color = bg,
                                    shape = RoundedCornerShape(7.dp),
                                    border = BorderStroke(1.dp, border),
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clickable(enabled = !isFuture) { onSelectDate(d.toString()) },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            "${d.dayOfMonth}",
                                            color = when {
                                                isSelected -> DSColors.Amber
                                                isToday -> DSColors.Accent
                                                isFuture -> DSColors.Muted.copy(alpha = 0.35f)
                                                else -> DSColors.Text
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Text(
                    "Pick any day to log tasks, counters, or Activity Logs for that day.",
                    color = DSColors.Muted,
                    fontSize = 11.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = DSColors.Muted) }
        },
    )
}

@Composable
private fun SettingsScreen(
    vm: MainViewModel,
    canClose: Boolean,
    onClose: () -> Unit,
) {
    val currentSettings = vm.snapshot?.settings
    var urlInput by remember(vm.serverUrl) { mutableStateOf(vm.serverUrl) }
    var tokenInput by remember(vm.apiToken) { mutableStateOf(vm.apiToken) }
    var pasteJson by remember { mutableStateOf("") }

    var dayStartHour by remember(currentSettings) { mutableIntStateOf(currentSettings?.dayStartHour ?: 6) }
    var tzInput by remember(currentSettings) { mutableStateOf(currentSettings?.timezone ?: ZoneId.systemDefault().id) }

    Scaffold(containerColor = DSColors.Bg) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Settings",
                    color = DSColors.Text,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (canClose) {
                    TextButton(onClick = onClose) {
                        Text("Done", color = DSColors.Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            vm.toastMessage?.let { msg ->
                Surface(color = DSColors.Green.copy(alpha = 0.14f), shape = RoundedCornerShape(10.dp)) {
                    Text(msg, color = DSColors.Green, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                }
            }

            vm.errorMessage?.let { err ->
                Surface(color = DSColors.Red.copy(alpha = 0.14f), shape = RoundedCornerShape(10.dp)) {
                    Text(err, color = DSColors.Red, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, DSColors.Border),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Server connection", color = DSColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    OutlinedTextField(
                        value = pasteJson,
                        onValueChange = { raw ->
                            pasteJson = raw
                            runCatching {
                                val j = JSONObject(raw.trim())
                                val u = j.optString("url", "")
                                val t = j.optString("token", "")
                                if (u.isNotBlank() && t.isNotBlank()) {
                                    urlInput = u
                                    tokenInput = t
                                }
                            }
                        },
                        label = { Text("Quick paste setup JSON (optional)") },
                        placeholder = { Text("{\"url\":\"https://...\",\"token\":\"...\"}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("Server URL") },
                        placeholder = { Text("https://your-host.sslip.io") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("API Token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            vm.clearToast()
                            vm.saveConnection(urlInput, tokenInput) { onClose() }
                        },
                        enabled = urlInput.isNotBlank() && tokenInput.isNotBlank() && !vm.isLoading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (vm.isLoading) "Connecting..." else "Save & Connect")
                    }
                }
            }

            if (vm.isConfigured) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, DSColors.Border),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Day cycle", color = DSColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)

                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("New day starts at", color = DSColors.Text, fontSize = 14.sp)
                                Text(
                                    "Hours before this stay on yesterday",
                                    color = DSColors.Muted,
                                    fontSize = 11.sp,
                                )
                            }
                            SmallChipButton("−") { dayStartHour = (dayStartHour - 1).coerceIn(0, 12) }
                            Text(
                                String.format(Locale.US, "%02d:00", dayStartHour),
                                color = DSColors.Sleep,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            SmallChipButton("+") { dayStartHour = (dayStartHour + 1).coerceIn(0, 12) }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = tzInput,
                                onValueChange = { tzInput = it },
                                label = { Text("Timezone (IANA)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = { tzInput = ZoneId.systemDefault().id }) {
                                Text("Phone TZ", fontSize = 12.sp)
                            }
                        }

                        Button(
                            onClick = { vm.updateServerSettings(dayStartHour, tzInput.trim()) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Save Day Cycle Settings")
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, DSColors.Border),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("App updates", color = DSColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Installed: v${BuildConfig.VERSION_NAME} · GitHub: ${app.dayshift.update.AppUpdate.REPO}",
                        color = DSColors.Muted,
                        fontSize = 12.sp,
                    )
                    when (val st = vm.updateState) {
                        is UpdateState.Checking -> Text("Checking GitHub Releases...", color = DSColors.Muted, fontSize = 13.sp)
                        is UpdateState.UpToDate -> Text("You're on the latest version.", color = DSColors.Green, fontSize = 13.sp)
                        is UpdateState.Error -> Text(st.message, color = DSColors.Red, fontSize = 13.sp)
                        is UpdateState.Available -> {
                            Text("New version v${st.release.version} is ready.", color = DSColors.Accent, fontSize = 13.sp)
                            Button(
                                onClick = { vm.downloadAndInstall(st.release) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Download & Install v${st.release.version}")
                            }
                        }
                        is UpdateState.Downloading -> {
                            Text("Downloading v${st.release.version} (${(st.progress * 100).toInt()}%)...", color = DSColors.Text, fontSize = 13.sp)
                            LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth())
                        }
                        UpdateState.Idle -> Unit
                    }
                    OutlinedButton(
                        onClick = { vm.checkForUpdates(silent = false) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Check for updates")
                    }
                }
            }
        }
    }
}
