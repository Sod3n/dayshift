package app.dayshift.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import app.dayshift.data.CounterEntry
import app.dayshift.data.CounterItem
import app.dayshift.data.DayLogEntry
import app.dayshift.data.DayPart
import app.dayshift.data.DayShiftJson
import app.dayshift.data.DaySnapshot
import app.dayshift.data.DayTimeSummary
import app.dayshift.data.FocusGroup
import app.dayshift.data.FocusTier
import app.dayshift.data.Subtask
import app.dayshift.data.TaskDraft
import app.dayshift.data.TaskGroup
import app.dayshift.data.TaskItem
import app.dayshift.data.TimeCategory
import app.dayshift.data.formatCompactCount
import app.dayshift.data.groupTasks
import app.dayshift.data.groupTasksByFocus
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
    var inspectingCounterId by remember { mutableStateOf<String?>(null) }
    var addingLog by remember { mutableStateOf(false) }
    var addingLogDate by remember { mutableStateOf<String?>(null) }
    var editingLog by remember { mutableStateOf<DayLogEntry?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<TimeCategory?>(null) }
    var addingCategory by remember { mutableStateOf(false) }
    val categories = vm.snapshot?.categories ?: TimeCategory.DEFAULTS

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
                categories = categories,
                canClose = vm.isConfigured,
                onAddCategory = { addingCategory = true },
                onEditCategory = { editingCategory = it },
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
                onInspectCounter = { inspectingCounterId = it.id },
                onEditCounter = { editingCounter = it },
                onLogCounter = { loggingCounter = it },
                onAddLog = {
                    addingLogDate = null
                    addingLog = true
                },
                onEditLog = { editingLog = it },
                onEditCategory = { editingCategory = it },
            )
        }

        if (addingTask) {
            TaskEditorDialog(
                existing = null,
                categories = categories,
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
                categories = categories,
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
                categories = categories,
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
                categories = categories,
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

        inspectingCounterId?.let { cid ->
            val snap = vm.snapshot
            val counter = snap?.counters?.firstOrNull { it.id == cid }
            if (counter != null && snap != null) {
                CounterDetailDialog(
                    counter = counter,
                    category = TimeCategory.find(categories, counter.timeCategory),
                    timezone = snap.settings.timezone,
                    onQuickAdd = { amount -> vm.addCounterEntry(counter.id, amount) },
                    onCustomLog = {
                        inspectingCounterId = null
                        loggingCounter = counter
                    },
                    onEdit = {
                        inspectingCounterId = null
                        editingCounter = counter
                    },
                    onDeleteEntry = { vm.deleteCounterEntry(it.id) },
                    onDismiss = { inspectingCounterId = null },
                )
            } else {
                inspectingCounterId = null
            }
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
                categories = categories,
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
                categories = categories,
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

        if (addingCategory) {
            CategoryEditorDialog(
                existing = null,
                canDelete = false,
                onDismiss = { addingCategory = false },
                onSave = { name, shortLabel, description, colorHex, bucket ->
                    vm.createCategory(name, shortLabel, description, colorHex, bucket)
                    addingCategory = false
                },
                onDelete = null,
            )
        }

        editingCategory?.let { cat ->
            CategoryEditorDialog(
                existing = cat,
                canDelete = categories.size > 1,
                onDismiss = { editingCategory = null },
                onSave = { name, shortLabel, description, colorHex, bucket ->
                    vm.updateCategory(cat.key, name, shortLabel, description, colorHex, bucket)
                    editingCategory = null
                },
                onDelete = {
                    vm.deleteCategory(cat.key)
                    editingCategory = null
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
    onInspectCounter: (CounterItem) -> Unit,
    onEditCounter: (CounterItem) -> Unit,
    onLogCounter: (CounterItem) -> Unit,
    onAddLog: () -> Unit,
    onEditLog: (DayLogEntry) -> Unit,
    onEditCategory: (TimeCategory) -> Unit,
) {
    val snap = vm.snapshot
    // Task view mode: true = Focus ("Push now" vs "Can delay"), false = By Time (Morning/Day/Evening)
    var focusMode by remember { mutableStateOf(true) }
    var selectedCategoryKey by remember { mutableStateOf<String?>(null) }
    var flippedFocusTiers by remember(snap?.logicalDate) { mutableStateOf(setOf<FocusTier>()) }
    var flippedGroups by remember(snap?.logicalDate) { mutableStateOf(setOf<DayPart>()) }
    var logsExpanded by remember(snap?.logicalDate) { mutableStateOf(false) }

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

            if (vm.pendingSyncCount > 0) {
                item(key = "pending_sync_banner") {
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
                                "⏳ ${vm.pendingSyncCount} change${if (vm.pendingSyncCount == 1) "" else "s"} saved locally · waiting to sync",
                                color = DSColors.Amber,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                color = DSColors.Amber,
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier.clickable { vm.syncPendingNow() },
                            ) {
                                Text(
                                    "Sync now",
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
                val categories = snap.categories
                val activeCatFilter = selectedCategoryKey?.takeIf { key ->
                    categories.any { it.key == key }
                }

                // 1) Top Weekly Pulse + Interactive Category Filter
                item(key = "weekly_pulse_card") {
                    WeeklyPulseCard(
                        categories = categories,
                        timeSummary = snap.timeSummary,
                        weekSummary = snap.timeWeekSummary,
                        activeTimer = snap.activeTimer,
                        selectedCategoryKey = activeCatFilter,
                        tasks = snap.tasks,
                        counters = snap.counters,
                        onSelectCategory = { key ->
                            selectedCategoryKey = if (selectedCategoryKey == key) null else key
                        },
                        onEditCategory = onEditCategory,
                        onAddLog = onAddLog,
                        onStartTimer = { cat -> vm.startTimer(cat) },
                        onStopTimer = { discard -> vm.stopTimer(discard) },
                        onOpenGraphs = onOpenGraphs,
                    )
                }

                // 2) Tasks Section (Focus vs By Time)
                val visibleTasks = if (activeCatFilter != null) {
                    snap.tasks.filter { it.timeCategory.equals(activeCatFilter, ignoreCase = true) }
                } else {
                    snap.tasks
                }

                item(key = "tasks_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val filterCat = TimeCategory.find(categories, activeCatFilter)
                            Text(
                                if (filterCat != null) "${filterCat.name} tasks" else "Tasks",
                                color = if (filterCat != null) TimeColors.forCategory(filterCat) else DSColors.Text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                buildString {
                                    append("Ends ${snap.settings.dayStartHour}:00 AM")
                                    if (snap.upcomingCount > 0) append(" · ${snap.upcomingCount} later")
                                },
                                color = DSColors.Muted,
                                fontSize = 11.sp,
                            )
                        }
                        Surface(
                            color = DSColors.Card,
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                        ) {
                            Row(modifier = Modifier.padding(2.dp)) {
                                Surface(
                                    color = if (focusMode) DSColors.Accent.copy(alpha = 0.22f) else Color.Transparent,
                                    shape = RoundedCornerShape(7.dp),
                                    modifier = Modifier.clickable { focusMode = true },
                                ) {
                                    Text(
                                        "Focus",
                                        color = if (focusMode) DSColors.Accent else DSColors.Muted,
                                        fontSize = 11.sp,
                                        fontWeight = if (focusMode) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                                Surface(
                                    color = if (!focusMode) DSColors.Accent.copy(alpha = 0.22f) else Color.Transparent,
                                    shape = RoundedCornerShape(7.dp),
                                    modifier = Modifier.clickable { focusMode = false },
                                ) {
                                    Text(
                                        "By Time",
                                        color = if (!focusMode) DSColors.Accent else DSColors.Muted,
                                        fontSize = 11.sp,
                                        fontWeight = if (!focusMode) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (visibleTasks.isEmpty()) {
                    item(key = "tasks_empty") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                        ) {
                            Text(
                                if (activeCatFilter != null) {
                                    "No tasks linked to this category today — tap category again to show all."
                                } else {
                                    "No tasks yet — tap + to add one"
                                },
                                color = DSColors.Muted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                } else if (focusMode) {
                    val focusGroups = groupTasksByFocus(visibleTasks)
                    focusGroups.forEach { fg ->
                        item(key = "focus_${fg.tier.name}") {
                            val collapsed = fg.tier.defaultFolded != (fg.tier in flippedFocusTiers)
                            FocusGroupCard(
                                group = fg,
                                snapshot = snap,
                                categories = categories,
                                collapsed = collapsed,
                                onToggleCollapsed = {
                                    flippedFocusTiers = if (fg.tier in flippedFocusTiers) {
                                        flippedFocusTiers - fg.tier
                                    } else {
                                        flippedFocusTiers + fg.tier
                                    }
                                },
                                onToggle = { vm.toggleTask(it) },
                                onSkip = { vm.skipTask(it) },
                                onToggleSubtask = { task, sub -> vm.toggleSubtask(task, sub) },
                                onEdit = onEditTask,
                                onLogDuration = onLogDuration,
                            )
                        }
                    }
                } else {
                    val groups = groupTasks(visibleTasks)
                    groups.forEach { group ->
                        item(key = "group_${group.part.name}") {
                            val collapsed = group.allDone != (group.part in flippedGroups)
                            GroupCard(
                                group = group,
                                snapshot = snap,
                                categories = categories,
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
                }

                // 3) Compact 2-Column Counters Grid
                item(key = "counters_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Counters",
                            color = DSColors.Text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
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
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                val visibleCounters = if (activeCatFilter != null) {
                    snap.counters.filter { it.timeCategory.equals(activeCatFilter, ignoreCase = true) }
                } else {
                    snap.counters
                }
                if (visibleCounters.isEmpty()) {
                    if (activeCatFilter == null) {
                        item(key = "counters_empty") {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, DSColors.Border),
                            ) {
                                Text(
                                    "No counters yet — tap + Counter for calories, water, work minutes, etc.",
                                    color = DSColors.Muted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(14.dp),
                                )
                            }
                        }
                    }
                } else {
                    val rows = visibleCounters.chunked(2)
                    rows.forEachIndexed { rowIdx, pair ->
                        item(key = "counter_row_$rowIdx") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                pair.forEach { counter ->
                                    CompactCounterTile(
                                        counter = counter,
                                        category = TimeCategory.find(categories, counter.timeCategory),
                                        onTap = { onInspectCounter(counter) },
                                        onQuickAdd = { amount -> vm.addCounterEntry(counter.id, amount) },
                                        onCustomLog = { onLogCounter(counter) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // 4) Compact Today's Log Entries (collapsible)
                item(key = "day_logs_card") {
                    DayLogsCard(
                        logs = snap.logs,
                        categories = categories,
                        timezone = snap.settings.timezone,
                        expanded = logsExpanded,
                        onToggleExpanded = { logsExpanded = !logsExpanded },
                        onAdd = onAddLog,
                        onEdit = onEditLog,
                        onDelete = { vm.deleteLog(it.id) },
                    )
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
private fun CompactCounterTile(
    counter: CounterItem,
    category: TimeCategory?,
    onTap: () -> Unit,
    onQuickAdd: (Int) -> Unit,
    onCustomLog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val catColor = category?.let { TimeColors.forCategory(it) }
    val evalColor = counter.evaluation?.let { TimeColors.forEvalStatus(it.status) }
    val barColor = when {
        !counter.hasTarget -> catColor ?: DSColors.Accent
        counter.isMaxLimit && counter.remaining < 0 -> DSColors.Red
        counter.isMaxLimit -> DSColors.Amber
        counter.remaining <= 0 -> DSColors.Green
        else -> catColor ?: DSColors.Accent
    }
    val containerBg = if (catColor != null) catColor.copy(alpha = 0.08f) else DSColors.Card
    val borderColor = if (catColor != null) catColor.copy(alpha = 0.30f) else DSColors.Border

    Surface(
        modifier = modifier.clickable(onClick = onTap),
        color = containerBg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            if (catColor != null) {
                Box(
                    modifier = Modifier
                        .width(3.5.dp)
                        .fillMaxHeight()
                        .background(catColor),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        counter.shortName,
                        color = DSColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (evalColor != null && counter.evaluation?.status != "flexible") {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(evalColor),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        formatCompactCount(counter.total),
                        color = DSColors.Text,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    val suffix = if (counter.hasTarget) {
                        "/${formatCompactCount(counter.target)}${counter.unitSuffix}"
                    } else {
                        counter.unitSuffix
                    }
                    if (suffix.isNotEmpty()) {
                        Text(
                            suffix,
                            color = DSColors.Muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                }
                if (counter.hasTarget) {
                    LinearProgressIndicator(
                        progress = { counter.progressFraction() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = barColor,
                        trackColor = DSColors.CardElevated,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val shownQuicks = counter.quickAdds.take(2)
                    shownQuicks.forEach { amount ->
                        Surface(
                            color = DSColors.CardElevated,
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                            modifier = Modifier.clickable { onQuickAdd(amount) },
                        ) {
                            Text(
                                if (amount > 0) "+${formatCompactCount(amount)}" else formatCompactCount(amount),
                                color = DSColors.Amber,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                    }
                    if (shownQuicks.size < 2) {
                        Surface(
                            color = DSColors.Accent.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.clickable(onClick = onCustomLog),
                        ) {
                            Text(
                                "+",
                                color = DSColors.Accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CounterDetailDialog(
    counter: CounterItem,
    category: TimeCategory?,
    timezone: String,
    onQuickAdd: (Int) -> Unit,
    onCustomLog: () -> Unit,
    onEdit: () -> Unit,
    onDeleteEntry: (CounterEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val catColor = category?.let { TimeColors.forCategory(it) }
    val statusColor = when {
        !counter.hasTarget -> DSColors.Muted
        counter.isMaxLimit && counter.remaining < 0 -> DSColors.Red
        counter.isMaxLimit -> DSColors.Green
        counter.remaining <= 0 -> DSColors.Green
        else -> DSColors.Accent
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(counter.name, color = DSColors.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    if (category != null && catColor != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(catColor))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "${category.name}${if (category.description.isNotBlank()) " · ${category.description}" else ""}",
                                color = catColor,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                TextButton(onClick = onEdit) {
                    Text("Edit", color = DSColors.Accent, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth()) {
                    Text("${counter.total}", color = DSColors.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    val suffix = if (counter.hasTarget) " / ${counter.target}${counter.unitSuffix}" else counter.unitSuffix
                    if (suffix.isNotEmpty()) {
                        Text(suffix, color = DSColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(bottom = 3.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    Text(counter.statusLabel(), color = statusColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                if (counter.evaluation != null) {
                    EvaluationBadge(evaluation = counter.evaluation)
                    if (counter.evaluation.detail.isNotBlank()) {
                        Text(counter.evaluation.detail, color = DSColors.Muted, fontSize = 11.sp)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    counter.quickAdds.forEach { amount ->
                        Surface(
                            color = DSColors.CardElevated,
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, DSColors.Border),
                            modifier = Modifier.clickable { onQuickAdd(amount) },
                        ) {
                            Text(
                                if (amount > 0) "+$amount" else "$amount",
                                color = DSColors.Amber,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Surface(
                        color = DSColors.Accent.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, DSColors.Accent.copy(alpha = 0.5f)),
                        modifier = Modifier.clickable(onClick = onCustomLog),
                    ) {
                        Text(
                            "+ Custom",
                            color = DSColors.Accent,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        )
                    }
                }
                HorizontalDivider(color = DSColors.Border)
                if (counter.entries.isEmpty()) {
                    Text("No entries logged for ${counter.logicalDate} yet.", color = DSColors.Muted, fontSize = 12.sp)
                } else {
                    counter.entries.reversed().forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                DayShiftJson.formatLocalTime(entry.loggedAt, timezone),
                                color = DSColors.Muted,
                                fontSize = 11.sp,
                                modifier = Modifier.width(42.dp),
                            )
                            Text(
                                entry.label,
                                color = DSColors.Text,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (entry.amount > 0) "+${entry.amount}" else "${entry.amount}",
                                color = if (entry.amount > 0) DSColors.Amber else DSColors.Green,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "×",
                                color = DSColors.Muted,
                                fontSize = 15.sp,
                                modifier = Modifier
                                    .clickable { onDeleteEntry(entry) }
                                    .padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = DSColors.Accent) }
        },
    )
}

@Composable
private fun FocusGroupCard(
    group: FocusGroup,
    snapshot: DaySnapshot,
    categories: List<TimeCategory>,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onToggle: (TaskItem) -> Unit,
    onSkip: (TaskItem) -> Unit,
    onToggleSubtask: (TaskItem, Subtask) -> Unit,
    onEdit: (TaskItem) -> Unit,
    onLogDuration: (TaskItem) -> Unit,
) {
    val tierColor = when (group.tier) {
        FocusTier.PUSH -> DSColors.Red
        FocusTier.TODAY -> DSColors.Accent
        FocusTier.DELAY -> DSColors.Muted
        FocusTier.DONE -> DSColors.Green
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleCollapsed)
                .padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(tierColor),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                group.tier.title,
                color = if (group.tier == FocusTier.PUSH) DSColors.Text else tierColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "${group.tasks.size}",
                color = tierColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (collapsed) "▸" else "▾",
                color = DSColors.Muted,
                fontSize = 12.sp,
            )
            Spacer(Modifier.weight(1f))
            if (!collapsed) {
                Text(
                    group.tier.subtitle,
                    color = DSColors.Muted.copy(alpha = 0.75f),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!collapsed) {
            group.tasks.forEach { task ->
                TaskRow(
                    task = task,
                    category = TimeCategory.find(categories, task.timeCategory),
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

/** One time-of-day group; tap the header to fold it. Waiting tasks don't count towards n/m. */
@Composable
private fun GroupCard(
    group: TaskGroup,
    snapshot: DaySnapshot,
    categories: List<TimeCategory>,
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
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleCollapsed)
                .padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${if (collapsed) "▸" else "▾"}  ${group.part.label}",
                color = DSColors.Text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${group.doneCount}/${group.activeCount}${if (group.allDone) " ✓" else ""}",
                color = if (group.allDone) DSColors.Green else accentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                color = accentColor.copy(alpha = 0.14f),
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.clickable(onClick = onAdd),
            ) {
                Text(
                    "+",
                    color = accentColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        if (!collapsed) {
            group.tasks.forEach { task ->
                TaskRow(
                    task = task,
                    category = TimeCategory.find(categories, task.timeCategory),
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

@Composable
private fun TaskRow(
    task: TaskItem,
    category: TimeCategory?,
    doneTime: String?,
    waitingLabel: String?,
    onToggle: () -> Unit,
    onSkip: () -> Unit,
    onToggleSubtask: (Subtask) -> Unit,
    onEdit: () -> Unit,
    onLogDuration: () -> Unit,
) {
    val mutedState = task.completed || task.skipped || task.isWaiting
    val catColor = category?.let { TimeColors.forCategory(it) }
    val stripeColor = when {
        task.skipped -> DSColors.Red.copy(alpha = 0.45f)
        task.completed -> (catColor ?: DSColors.Green).copy(alpha = 0.45f)
        catColor != null -> catColor
        else -> DSColors.Border
    }
    val cardBg = when {
        mutedState -> DSColors.Card.copy(alpha = 0.72f)
        catColor != null -> catColor.copy(alpha = 0.08f)
        else -> DSColors.Card
    }
    val cardBorder = when {
        mutedState -> DSColors.Border.copy(alpha = 0.55f)
        catColor != null -> catColor.copy(alpha = 0.28f)
        else -> DSColors.Border
    }
    val checkAccent = catColor ?: DSColors.Accent
    val ringColor = when {
        task.completed -> checkAccent
        task.skipped -> DSColors.Red.copy(alpha = 0.65f)
        task.priority == 3 -> DSColors.Red
        task.priority == 2 -> DSColors.Amber
        catColor != null -> catColor.copy(alpha = 0.85f)
        task.isWaiting -> DSColors.Border
        else -> DSColors.Muted
    }
    var showSubtasks by remember(task.id, task.completed, task.skipped) {
        mutableStateOf(!task.completed && !task.skipped)
    }

    val ev = task.evaluation
    val has7dBar = ev != null && ev.target7d > 0 && ev.status != "flexible"
    val evalColor = ev?.let { TimeColors.forEvalStatus(it.status) } ?: DSColors.Muted
    val evalFrac = if (has7dBar && ev != null) {
        (ev.actual7d.toFloat() / ev.target7d.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val rightBadgeText: String? = when {
        task.skipped -> "✕ Not done"
        task.completed && task.durationMin > 0 -> "✓ ${DayShiftJson.formatDuration(task.durationMin)}"
        task.completed -> "✓"
        waitingLabel != null -> waitingLabel
        has7dBar && ev != null -> if (ev.mode == "weekly_volume") {
            "${DayShiftJson.formatDurationOrZero(ev.actual7d)}/${DayShiftJson.formatDuration(ev.target7d)}"
        } else {
            "${ev.actual7d}/${ev.target7d}d"
        }
        task.evalMode == "flexible" || task.importance == "optional" -> "flex"
        else -> null
    }
    val rightBadgeColor: Color = when {
        task.skipped -> DSColors.Red.copy(alpha = 0.85f)
        task.completed -> checkAccent
        waitingLabel != null -> DSColors.Amber
        has7dBar -> evalColor
        else -> DSColors.Muted
    }

    Surface(
        color = cardBg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .background(stripeColor),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onEdit)
                            .padding(start = 10.dp, end = 10.dp, top = 9.dp, bottom = if (has7dBar && !mutedState) 6.dp else 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        task.completed -> checkAccent
                                        task.skipped -> DSColors.Red.copy(alpha = 0.22f)
                                        else -> Color.Transparent
                                    }
                                )
                                .border(2.dp, ringColor, CircleShape)
                                .clickable { if (task.skipped) onSkip() else onToggle() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (task.completed) {
                                Text("✓", color = DSColors.Bg, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                            } else if (task.skipped) {
                                Text("✕", color = DSColors.Red, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }

                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = task.title,
                                color = if (mutedState) DSColors.Muted else DSColors.Text,
                                fontSize = 14.sp,
                                fontWeight = if (mutedState) FontWeight.Normal else FontWeight.SemiBold,
                                textDecoration = if (task.completed || task.skipped) TextDecoration.LineThrough else TextDecoration.None,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (category != null && catColor != null) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(if (mutedState) catColor.copy(alpha = 0.5f) else catColor),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            category.shortLabel,
                                            color = if (mutedState) DSColors.Muted else catColor,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                                if (task.subtasks.isNotEmpty()) {
                                    Text(
                                        "${task.subtasksDone}/${task.subtasks.size} ${if (showSubtasks) "▴" else "▾"}",
                                        color = if (task.subtasksDone == task.subtasks.size) checkAccent else DSColors.Muted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clickable { showSubtasks = !showSubtasks },
                                    )
                                }
                                val subMeta = when {
                                    task.completed && doneTime != null -> "ticked $doneTime"
                                    !mutedState && task.defaultDurationMin > 0 -> "~${DayShiftJson.formatDuration(task.defaultDurationMin)}"
                                    task.notes.isNotBlank() -> task.notes
                                    else -> ""
                                }
                                if (subMeta.isNotBlank()) {
                                    Text(
                                        "· $subMeta",
                                        color = DSColors.Muted.copy(alpha = 0.8f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        if (rightBadgeText != null) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                color = rightBadgeColor.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(7.dp),
                            ) {
                                Text(
                                    rightBadgeText,
                                    color = rightBadgeColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                        }

                        if (!task.isWaiting || task.completed) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "⏱",
                                color = if (task.completed && task.durationMin > 0) DSColors.Amber else DSColors.Muted.copy(alpha = 0.7f),
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clickable(onClick = onLogDuration)
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }

                        if (!task.completed && !task.skipped && !task.isWaiting) {
                            Text(
                                "✕",
                                color = DSColors.Muted.copy(alpha = 0.55f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clickable(onClick = onSkip)
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                    }

                    if (has7dBar && !mutedState) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 10.dp, bottom = 7.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(TimeColors.Unlogged),
                        ) {
                            if (evalFrac > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(evalFrac)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(evalColor),
                                )
                            }
                        }
                    }

                    if (showSubtasks && task.subtasks.isNotEmpty()) {
                        Column(modifier = Modifier.padding(start = 38.dp, end = 10.dp, bottom = 8.dp)) {
                            task.subtasks.forEach { sub ->
                                SubtaskRow(subtask = sub, accentColor = checkAccent, onToggle = { onToggleSubtask(sub) })
                            }
                        }
                    }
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
    categories: List<TimeCategory>,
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
                Text("Activity time category (colors task card & graphs)", color = DSColors.Muted, fontSize = 12.sp)
                TimeCategoryPickerRow(
                    categories = categories,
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
    categories: List<TimeCategory>,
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
                    categories = categories,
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
    categories: List<TimeCategory>,
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    val selectedCat = TimeCategory.find(categories, selectedKey)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
            categories.forEach { cat ->
                val active = selectedKey.equals(cat.key, ignoreCase = true)
                val color = TimeColors.forCategory(cat)
                Surface(
                    color = if (active) color.copy(alpha = 0.22f) else DSColors.CardElevated,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, if (active) color else DSColors.Border),
                    modifier = Modifier.clickable { onSelect(if (active) "" else cat.key) },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(color),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            cat.shortLabel,
                            color = if (active) color else DSColors.Muted,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
        if (selectedCat != null && selectedCat.description.isNotBlank()) {
            Text(
                "${selectedCat.name}: ${selectedCat.description}",
                color = TimeColors.forCategory(selectedCat).copy(alpha = 0.9f),
                fontSize = 11.sp,
            )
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
private fun WeeklyPulseCard(
    categories: List<TimeCategory>,
    timeSummary: DayTimeSummary,
    weekSummary: DayTimeSummary,
    activeTimer: ActiveTimer?,
    selectedCategoryKey: String?,
    tasks: List<TaskItem>,
    counters: List<CounterItem>,
    onSelectCategory: (String) -> Unit,
    onEditCategory: (TimeCategory) -> Unit,
    onAddLog: () -> Unit,
    onStartTimer: (String) -> Unit,
    onStopTimer: (Boolean) -> Unit,
    onOpenGraphs: () -> Unit,
) {
    var showTimerPicker by remember { mutableStateOf(false) }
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
    val selectedCat = TimeCategory.find(categories, selectedCategoryKey)

    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            // Top headline: 7d Productive vs Task-Derived Target + Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (effWeekTarget > 0) {
                                "${DayShiftJson.formatDurationOrZero(weekSummary.productiveMin)} / ${DayShiftJson.formatDuration(effWeekTarget)}"
                            } else {
                                DayShiftJson.formatDurationOrZero(weekSummary.productiveMin)
                            },
                            color = DSColors.Text,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (effWeekTarget > 0) {
                            Surface(
                                color = weekProdColor.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    "$weekProdPct%",
                                    color = weekProdColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        "7d Productive · Today ${DayShiftJson.formatDurationOrZero(timeSummary.loggedMin)} (gap ${DayShiftJson.formatDurationOrZero(gapMin)})",
                        color = DSColors.Muted,
                        fontSize = 11.sp,
                    )
                }
                Surface(
                    color = DSColors.CardElevated,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, DSColors.Border),
                    modifier = Modifier.clickable(onClick = onOpenGraphs),
                ) {
                    Text(
                        "Graphs",
                        color = DSColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.width(5.dp))
                Surface(
                    color = DSColors.Sleep.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable(onClick = onAddLog),
                ) {
                    Text(
                        "+ Log",
                        color = DSColors.Sleep,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }

            if (effWeekTarget > 0) {
                LinearProgressIndicator(
                    progress = { weekProdFrac },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = weekProdColor,
                    trackColor = TimeColors.Unlogged,
                )
            } else {
                StackedDayProgressBar(summary = timeSummary, baselineMin = awakeMin)
            }

            // Interactive color-coded Category Progress Tiles (tap to inspect meaning & filter tasks)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                categories.chunked(3).forEach { rowCats ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowCats.forEach { cat ->
                            val c = TimeColors.forCategory(cat)
                            val mins = weekSummary.minutesFor(cat.key)
                            val tgt = weekSummary.targetFor(cat.key)
                            val selected = selectedCategoryKey.equals(cat.key, ignoreCase = true)
                            val frac = if (tgt > 0) (mins.toFloat() / tgt.toFloat()).coerceIn(0f, 1f) else 0f
                            Surface(
                                color = if (selected) c.copy(alpha = 0.22f) else c.copy(alpha = 0.08f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) c else c.copy(alpha = 0.28f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onSelectCategory(cat.key) },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(c),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            cat.shortLabel,
                                            color = if (selected) DSColors.Text else c,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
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
                                        color = if (mins > 0) DSColors.Text else DSColors.Muted.copy(alpha = 0.7f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (tgt > 0) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(TimeColors.Unlogged),
                                        ) {
                                            if (frac > 0f) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth(frac)
                                                        .fillMaxHeight()
                                                        .clip(RoundedCornerShape(2.dp))
                                                        .background(c),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        repeat(3 - rowCats.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            // Selected Category Info Banner: shows what the category means, bucket, linked items & quick edit
            if (selectedCat != null) {
                val sc = TimeColors.forCategory(selectedCat)
                val linkedTasks = tasks.count { it.timeCategory.equals(selectedCat.key, ignoreCase = true) }
                val linkedCounters = counters.count { it.timeCategory.equals(selectedCat.key, ignoreCase = true) }
                val bucketLabel = when (selectedCat.bucket) {
                    "productive" -> "Productive"
                    "personal" -> "Personal (non-prod)"
                    else -> "Leisure"
                }
                Surface(
                    color = sc.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, sc.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                selectedCat.name,
                                color = sc,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "· $bucketLabel",
                                color = DSColors.Muted,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Edit",
                                color = sc,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clickable { onEditCategory(selectedCat) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                            Text(
                                "All",
                                color = DSColors.Text,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clickable { onSelectCategory(selectedCat.key) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                        if (selectedCat.description.isNotBlank()) {
                            Text(
                                selectedCat.description,
                                color = DSColors.Text.copy(alpha = 0.9f),
                                fontSize = 11.sp,
                            )
                        }
                        Text(
                            "Filtering today: $linkedTasks task${if (linkedTasks == 1) "" else "s"}" +
                                if (linkedCounters > 0) " · $linkedCounters counter${if (linkedCounters == 1) "" else "s"}" else "",
                            color = DSColors.Muted,
                            fontSize = 10.sp,
                        )
                    }
                }
            }

            // Live timer banner (if running) or quiet collapsible timer toggle
            if (activeTimer != null) {
                LiveTimerBanner(
                    timer = activeTimer,
                    categories = categories,
                    onStop = { onStopTimer(false) },
                    onDiscard = { onStopTimer(true) },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (showTimerPicker) "▾ Start live timer" else "▸ Start live timer",
                        color = DSColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable { showTimerPicker = !showTimerPicker }
                            .padding(vertical = 2.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Tap a category to see meaning & filter",
                        color = DSColors.Muted.copy(alpha = 0.65f),
                        fontSize = 10.sp,
                    )
                }
                if (showTimerPicker) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        categories.forEach { cat ->
                            val c = TimeColors.forCategory(cat)
                            Surface(
                                color = c.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(7.dp),
                                border = BorderStroke(1.dp, c.copy(alpha = 0.4f)),
                                modifier = Modifier.clickable {
                                    onStartTimer(cat.key)
                                    showTimerPicker = false
                                },
                            ) {
                                Text(
                                    "▶ ${cat.shortLabel}",
                                    color = c,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayLogsCard(
    logs: List<DayLogEntry>,
    categories: List<TimeCategory>,
    timezone: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (DayLogEntry) -> Unit,
    onDelete: (DayLogEntry) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${if (expanded) "▾" else "▸"}  Today's Log (${logs.size})",
                    color = DSColors.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = DSColors.Sleep.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier.clickable(onClick = onAdd),
                ) {
                    Text(
                        "+ Log",
                        color = DSColors.Sleep,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }

            if (expanded) {
                Spacer(Modifier.height(6.dp))
                if (logs.isEmpty()) {
                    Text(
                        "No activity notes logged today.",
                        color = DSColors.Muted,
                        fontSize = 12.sp,
                    )
                } else {
                    logs.reversed().forEachIndexed { idx, entry ->
                        if (idx > 0) HorizontalDivider(color = DSColors.Border.copy(alpha = 0.6f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onEdit(entry) }
                                .padding(vertical = 7.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            val timeStr = DayShiftJson.formatLocalTime(entry.loggedAt, timezone)
                            Text(
                                timeStr,
                                color = DSColors.Muted,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .width(42.dp)
                                    .padding(top = 1.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.text, color = DSColors.Text, fontSize = 13.sp)
                                if (entry.category.isNotBlank() || entry.tag.isNotBlank() || entry.durationMin > 0) {
                                    Spacer(Modifier.height(3.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        val catObj = TimeCategory.find(categories, entry.category)
                                        if (catObj != null) {
                                            val cc = TimeColors.forCategory(catObj)
                                            Surface(
                                                color = cc.copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    catObj.shortLabel,
                                                    color = cc,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (entry.tag.isNotBlank()) {
                                            Text("#${entry.tag}", color = DSColors.Sleep, fontSize = 11.sp)
                                        }
                                        if (entry.durationMin > 0) {
                                            Text(
                                                DayShiftJson.formatDuration(entry.durationMin),
                                                color = DSColors.Amber,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "×",
                                color = DSColors.Muted,
                                fontSize = 15.sp,
                                modifier = Modifier
                                    .clickable { onDelete(entry) }
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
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
    categories: List<TimeCategory>,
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
                    categories.chunked(3).forEach { rowCats ->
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
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                            }
                            repeat(3 - rowCats.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                TimeCategory.find(categories, category)?.let { cat ->
                    if (cat.description.isNotBlank()) {
                        Text("${cat.name}: ${cat.description}", color = TimeColors.forCategory(cat), fontSize = 11.sp)
                    }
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
    categories: List<TimeCategory>,
    canClose: Boolean,
    onAddCategory: () -> Unit,
    onEditCategory: (TimeCategory) -> Unit,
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
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Activity categories", color = DSColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Text(
                                    "Colors task cards & controls Productive / Personal / Leisure rollups",
                                    color = DSColors.Muted,
                                    fontSize = 11.sp,
                                )
                            }
                            Surface(
                                color = DSColors.Accent.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.clickable(onClick = onAddCategory),
                            ) {
                                Text(
                                    "+ Add",
                                    color = DSColors.Accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                        categories.forEachIndexed { idx, cat ->
                            if (idx > 0) HorizontalDivider(color = DSColors.Border.copy(alpha = 0.6f))
                            val c = TimeColors.forCategory(cat)
                            val bucketText = when (cat.bucket) {
                                "productive" -> "Productive"
                                "personal" -> "Personal"
                                else -> "Leisure"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onEditCategory(cat) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .background(c),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(cat.name, color = DSColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Surface(
                                            color = c.copy(alpha = 0.14f),
                                            shape = RoundedCornerShape(5.dp),
                                        ) {
                                            Text(
                                                bucketText,
                                                color = c,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    if (cat.description.isNotBlank()) {
                                        Text(
                                            cat.description,
                                            color = DSColors.Muted,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text("Edit ›", color = DSColors.Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }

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

@Composable
private fun CategoryEditorDialog(
    existing: TimeCategory?,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, shortLabel: String, description: String, colorHex: String, bucket: String) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember(existing) { mutableStateOf(existing?.name ?: "") }
    var shortLabel by remember(existing) { mutableStateOf(existing?.shortLabel ?: "") }
    var description by remember(existing) { mutableStateOf(existing?.description ?: "") }
    var colorHex by remember(existing) { mutableStateOf(existing?.colorHex ?: TimeColors.Palette.first()) }
    var bucket by remember(existing) { mutableStateOf(existing?.bucket ?: "productive") }
    val validHex = Regex("^#[0-9A-Fa-f]{6}$").matches(colorHex.trim())
    val canSave = name.isNotBlank() && validHex

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = {
            Text(
                if (existing == null) "New Category" else "Edit Category",
                color = DSColors.Text,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    placeholder = { Text("e.g. Illustration, Health, Study") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = shortLabel,
                    onValueChange = { shortLabel = it },
                    label = { Text("Short label (chips & cards)") },
                    placeholder = { Text("e.g. Art, Dev, Maint") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("What counts here (examples)") },
                    placeholder = { Text("e.g. Exercise, stretching, IPL") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Counts toward", color = DSColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TogglePill("Productive", bucket == "productive", TimeColors.Productive, { bucket = "productive" }, Modifier.weight(1f))
                    TogglePill("Personal", bucket == "personal", TimeColors.Personal, { bucket = "personal" }, Modifier.weight(1f))
                    TogglePill("Leisure", bucket == "leisure", TimeColors.Leisure, { bucket = "leisure" }, Modifier.weight(1f))
                }
                Text("Color", color = DSColors.Muted, fontSize = 12.sp)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeColors.Palette.chunked(6).forEach { rowHexes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            rowHexes.forEach { hex ->
                                val c = TimeColors.parseHex(hex)
                                val active = colorHex.equals(hex, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(c)
                                        .border(
                                            width = if (active) 3.dp else 1.dp,
                                            color = if (active) DSColors.Text else Color.Transparent,
                                            shape = CircleShape,
                                        )
                                        .clickable { colorHex = hex },
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = colorHex,
                    onValueChange = { colorHex = it },
                    label = { Text("Hex color (#RRGGBB)") },
                    singleLine = true,
                    isError = !validHex,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (canDelete && onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("Delete category", color = DSColors.Red, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, shortLabel, description, colorHex, bucket) },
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
