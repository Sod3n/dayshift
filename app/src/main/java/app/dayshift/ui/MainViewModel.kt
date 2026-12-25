package app.dayshift.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.dayshift.BuildConfig
import app.dayshift.data.ApiClient
import app.dayshift.data.DayShiftJson
import app.dayshift.data.DaySnapshot
import app.dayshift.data.LocalStore
import app.dayshift.data.ScorecardResponse
import app.dayshift.data.Subtask
import app.dayshift.data.TaskDraft
import app.dayshift.data.TaskItem
import app.dayshift.data.TimeStatsResponse
import app.dayshift.update.AppInstall
import app.dayshift.update.AppUpdate
import app.dayshift.widget.DayShiftWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppUpdate.Release) : UpdateState
    data class Downloading(val release: AppUpdate.Release, val progress: Float) : UpdateState
    data class Error(val message: String) : UpdateState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = LocalStore(app)

    var serverUrl by mutableStateOf(store.serverUrl)
        private set
    var apiToken by mutableStateOf(store.apiToken)
        private set
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && apiToken.isNotBlank()

    var snapshot by mutableStateOf<DaySnapshot?>(store.loadCachedToday())
        private set
    var selectedDate by mutableStateOf<String?>(null) // null = current logical today
        private set
    var isLoading by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var toastMessage by mutableStateOf<String?>(null)
        private set
    var updateState by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    var timeStats by mutableStateOf<TimeStatsResponse?>(null)
        private set
    var timeStatsDays by mutableStateOf(14)
        private set
    var isLoadingTimeStats by mutableStateOf(false)
        private set
    var scorecard by mutableStateOf<ScorecardResponse?>(null)
        private set
    var isLoadingScorecard by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch(Dispatchers.IO) {
            AppInstall.clean(getApplication(), BuildConfig.VERSION_NAME)
        }
        if (isConfigured) {
            refresh()
        }
        checkForUpdates(silent = true)
    }

    private fun api(): ApiClient = ApiClient(serverUrl, apiToken)

    fun clearError() {
        errorMessage = null
    }

    fun clearToast() {
        toastMessage = null
    }

    fun saveConnection(url: String, token: String, onSuccess: () -> Unit = {}) {
        val cleanUrl = url.trim().trimEnd('/')
        val cleanToken = token.trim()
        serverUrl = cleanUrl
        apiToken = cleanToken
        store.serverUrl = cleanUrl
        store.apiToken = cleanToken
        selectedDate = null
        refresh(onSuccess = onSuccess)
    }

    fun refresh(dateOverride: String? = selectedDate, onSuccess: () -> Unit = {}) {
        if (!isConfigured) return
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = api().getTodayRaw(dateOverride)
                    val parsed = DayShiftJson.parseDaySnapshot(raw)
                    if (dateOverride == null || parsed.isToday) {
                        store.saveTodayRaw(raw)
                        DayShiftWidgetProvider.scheduleNextRollover(getApplication(), parsed.nextResetAt)
                    }
                    parsed
                }
            }
            isLoading = false
            result.onSuccess { snap ->
                snapshot = snap
                if (snap.isToday) {
                    DayShiftWidgetProvider.refreshWidgets(getApplication())
                }
                onSuccess()
            }.onFailure { err ->
                errorMessage = err.message ?: "Connection failed"
            }
        }
    }

    fun shiftDate(deltaDays: Long) {
        val base = selectedDate ?: snapshot?.logicalDate ?: return
        val next = runCatching { LocalDate.parse(base).plusDays(deltaDays).toString() }.getOrNull() ?: return
        selectedDate = if (next == snapshot?.currentLogicalDate) null else next
        refresh(selectedDate)
    }

    fun jumpToToday() {
        selectedDate = null
        refresh(null)
    }

    fun jumpToDate(dateStr: String) {
        selectedDate = if (dateStr == snapshot?.currentLogicalDate) null else dateStr
        refresh(selectedDate)
    }

    // Tasks
    fun toggleTask(task: TaskItem) {
        val snap = snapshot ?: return
        val newCompleted = !task.completed
        val optimistic = snap.copy(
            tasks = snap.tasks.map {
                if (it.id == task.id) {
                    it.copy(
                        completed = newCompleted,
                        skipped = if (newCompleted) false else it.skipped,
                        durationMin = if (newCompleted) {
                            if (it.durationMin > 0) it.durationMin else it.defaultDurationMin
                        } else {
                            0
                        },
                        subtasks = if (!newCompleted) it.subtasks.map { s -> s.copy(done = false) } else it.subtasks,
                    )
                } else {
                    it
                }
            }
        )
        snapshot = optimistic
        if (optimistic.isToday) {
            store.saveTodaySnapshot(optimistic)
            DayShiftWidgetProvider.refreshWidgets(getApplication())
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().toggleTask(task.id, date = snap.logicalDate, completed = newCompleted) }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to update task"
                refresh(selectedDate)
            }
        }
    }

    /** Marks or clears a task as explicitly Skipped / Not Done (✕) on the currently viewed day. */
    fun skipTask(task: TaskItem, desiredSkipped: Boolean? = null) {
        val snap = snapshot ?: return
        val nextSkipped = desiredSkipped ?: !task.skipped
        val optimistic = snap.copy(
            tasks = snap.tasks.map {
                if (it.id == task.id) {
                    it.copy(
                        skipped = nextSkipped,
                        completed = if (nextSkipped) false else it.completed,
                        durationMin = if (nextSkipped) 0 else it.durationMin,
                        subtasks = if (nextSkipped) it.subtasks.map { s -> s.copy(done = false) } else it.subtasks,
                    )
                } else {
                    it
                }
            }
        )
        snapshot = optimistic
        if (optimistic.isToday) {
            store.saveTodaySnapshot(optimistic)
            DayShiftWidgetProvider.refreshWidgets(getApplication())
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().skipTask(task.id, date = snap.logicalDate, skipped = nextSkipped) }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to update task"
                refresh(selectedDate)
            }
        }
    }

    /** Backfills a single past day for a recurring task: "done", "skipped", or "open". */
    fun backfillTaskDay(
        taskId: String,
        dateStr: String,
        targetState: String,
        onUpdated: (TaskItem) -> Unit = {},
    ) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val client = api()
                    when (targetState) {
                        "done" -> client.toggleTask(taskId, date = dateStr, completed = true)
                        "skipped" -> client.skipTask(taskId, date = dateStr, skipped = true)
                        else -> {
                            client.skipTask(taskId, date = dateStr, skipped = false)
                            client.toggleTask(taskId, date = dateStr, completed = false)
                        }
                    }
                }
            }
            res.onSuccess { updated ->
                onUpdated(updated)
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
                if (scorecard != null) loadScorecard()
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to backfill day"
            }
        }
    }

    /** Logs (or clears with 0) optional minutes spent on a task; marks an open task completed. */
    fun setTaskDuration(task: TaskItem, durationMin: Int) {
        val snap = snapshot ?: return
        val cleanMin = durationMin.coerceIn(0, 1440)
        val optimistic = snap.copy(
            tasks = snap.tasks.map {
                if (it.id == task.id) it.copy(completed = true, durationMin = cleanMin) else it
            }
        )
        snapshot = optimistic
        if (optimistic.isToday) {
            store.saveTodaySnapshot(optimistic)
            DayShiftWidgetProvider.refreshWidgets(getApplication())
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().toggleTask(
                        task.id,
                        date = snap.logicalDate,
                        completed = true,
                        durationMin = cleanMin,
                    )
                }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to save duration"
                refresh(selectedDate)
            }
        }
    }

    fun toggleSubtask(task: TaskItem, subtask: Subtask) {
        val snap = snapshot ?: return
        val optimistic = snap.copy(
            tasks = snap.tasks.map { if (it.id == task.id) it.withSubtaskToggled(subtask.id) else it }
        )
        snapshot = optimistic
        if (optimistic.isToday) {
            store.saveTodaySnapshot(optimistic)
            DayShiftWidgetProvider.refreshWidgets(getApplication())
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().toggleSubtask(subtask.id, date = snap.logicalDate, done = !subtask.done) }
            }
            res.onFailure { err -> errorMessage = err.message ?: "Failed to update subtask" }
            refresh(selectedDate)
        }
    }

    fun createTask(draft: TaskDraft) {
        if (draft.title.isBlank()) return
        val due = if (draft.repeatRule == "none" && selectedDate != null) selectedDate else null
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().createTask(draft.trimmed(), dueDate = due) }
            }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to create task" }
        }
    }

    fun updateTask(id: String, draft: TaskDraft) {
        if (draft.title.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().updateTask(id, draft.trimmed()) }
            }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to edit task" }
        }
    }

    private fun TaskDraft.trimmed() = copy(title = title.trim(), listName = listName.trim(), notes = notes.trim())

    fun deleteTask(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().deleteTask(id) } }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to delete task" }
        }
    }

    // General Numeric Counters
    fun createCounter(
        name: String,
        unit: String,
        target: Int,
        direction: String,
        quickAdds: List<Int>,
        pinned: Boolean,
        timeCategory: String = "",
        importance: String = "standard",
        evalMode: String = "weekly_budget",
        weeklyTarget: Int = 0,
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().createCounter(
                        name.trim(), unit.trim(), target, direction, quickAdds, pinned,
                        timeCategory, importance, evalMode, weeklyTarget,
                    )
                }
            }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to create counter" }
        }
    }

    fun updateCounter(
        id: String,
        name: String,
        unit: String,
        target: Int,
        direction: String,
        quickAdds: List<Int>,
        pinned: Boolean,
        timeCategory: String = "",
        importance: String = "standard",
        evalMode: String = "weekly_budget",
        weeklyTarget: Int = 0,
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().updateCounter(
                        id, name.trim(), unit.trim(), target, direction, quickAdds, pinned,
                        timeCategory, importance, evalMode, weeklyTarget,
                    )
                }
            }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to update counter" }
        }
    }

    fun deleteCounter(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().deleteCounter(id) } }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to delete counter" }
        }
    }

    fun addCounterEntry(counterId: String, amount: Int, label: String = "") {
        if (amount == 0) return
        val targetDate = selectedDate ?: snapshot?.logicalDate
        snapshot?.let { snap ->
            val updatedCounters = snap.counters.map { c ->
                if (c.id == counterId) {
                    val newTotal = c.total + amount
                    c.copy(
                        total = newTotal,
                        remaining = if (c.target > 0) c.target - newTotal else 0,
                    )
                } else {
                    c
                }
            }
            val optimistic = snap.copy(counters = updatedCounters)
            snapshot = optimistic
            if (optimistic.isToday) {
                store.saveTodaySnapshot(optimistic)
                DayShiftWidgetProvider.refreshWidgets(getApplication())
            }
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().addCounterEntry(counterId, amount, label.trim(), date = targetDate) }
            }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err ->
                    errorMessage = err.message ?: "Failed to log entry"
                    refresh(selectedDate)
                }
        }
    }

    fun deleteCounterEntry(entryId: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().deleteCounterEntry(entryId) } }
            res.onSuccess { refresh(selectedDate) }
                .onFailure { err -> errorMessage = err.message ?: "Failed to delete entry" }
        }
    }

    // Quick Logs / Daily Notes
    fun addLog(
        text: String,
        tag: String = "",
        category: String = "",
        durationMin: Int = 0,
        dateOverride: String? = null,
    ) {
        val cleanText = text.trim()
        val cleanCat = category.trim()
        val cleanMin = durationMin.coerceAtLeast(0)
        if (cleanText.isBlank() && (cleanCat.isBlank() || cleanMin <= 0)) return
        val targetDate = dateOverride ?: selectedDate ?: snapshot?.logicalDate
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().createLog(cleanText, tag.trim(), cleanCat, cleanMin, date = targetDate) }
            }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err -> errorMessage = err.message ?: "Failed to add log" }
        }
    }

    fun updateLog(id: String, text: String, tag: String = "", category: String = "", durationMin: Int = 0) {
        val cleanText = text.trim()
        if (cleanText.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().updateLog(id, cleanText, tag.trim(), category.trim(), durationMin.coerceAtLeast(0)) }
            }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err -> errorMessage = err.message ?: "Failed to update log" }
        }
    }

    fun deleteLog(id: String) {
        snapshot?.let { snap ->
            val optimistic = snap.copy(logs = snap.logs.filterNot { it.id == id })
            snapshot = optimistic
            if (optimistic.isToday) {
                store.saveTodaySnapshot(optimistic)
            }
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().deleteLog(id) } }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to delete log"
                refresh(selectedDate)
            }
        }
    }

    // Activity Time Tracking & Graphs
    fun loadTimeStats(days: Int = timeStatsDays) {
        if (!isConfigured) return
        val clamped = days.coerceIn(1, 90)
        timeStatsDays = clamped
        viewModelScope.launch {
            isLoadingTimeStats = true
            val res = withContext(Dispatchers.IO) { runCatching { api().getTimeStats(clamped) } }
            isLoadingTimeStats = false
            res.onSuccess { timeStats = it }
                .onFailure { err -> errorMessage = err.message ?: "Failed to load time graphs" }
        }
    }

    fun loadScorecard() {
        if (!isConfigured) return
        viewModelScope.launch {
            isLoadingScorecard = true
            val res = withContext(Dispatchers.IO) { runCatching { api().getScorecard(selectedDate) } }
            isLoadingScorecard = false
            res.onSuccess { scorecard = it }
                .onFailure { err -> errorMessage = err.message ?: "Failed to load scorecard" }
        }
    }

    fun addTimeEntry(category: String, durationMin: Int, note: String = "", dateOverride: String? = null) {
        if (durationMin <= 0) return
        val targetDate = dateOverride ?: selectedDate ?: snapshot?.logicalDate
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().createTimeEntry(category, durationMin.coerceIn(1, 1440), note.trim(), date = targetDate) }
            }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err -> errorMessage = err.message ?: "Failed to log time" }
        }
    }

    fun deleteTimeEntry(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().deleteTimeEntry(id) } }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err -> errorMessage = err.message ?: "Failed to delete time entry" }
        }
    }

    fun startTimer(category: String, note: String = "") {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().startTimer(category, note.trim()) } }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err -> errorMessage = err.message ?: "Failed to start timer" }
        }
    }

    fun stopTimer(discard: Boolean = false) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api().stopTimer(discard = discard) } }
            res.onSuccess {
                refresh(selectedDate)
                if (timeStats != null) loadTimeStats(timeStatsDays)
            }.onFailure { err -> errorMessage = err.message ?: "Failed to stop timer" }
        }
    }

    fun updateServerSettings(dayStartHour: Int, timezone: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().updateSettings(dayStartHour = dayStartHour, timezone = timezone) }
            }
            res.onSuccess {
                toastMessage = "Settings saved"
                selectedDate = null
                refresh(null)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to save settings"
            }
        }
    }

    fun createCategory(
        name: String,
        shortLabel: String,
        description: String,
        colorHex: String,
        bucket: String,
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().createCategory(
                        name = name.trim(),
                        shortLabel = shortLabel.trim().ifBlank { name.trim().take(10) },
                        description = description.trim(),
                        colorHex = colorHex.trim(),
                        bucket = bucket,
                    )
                }
            }
            res.onSuccess {
                toastMessage = "Category created"
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to create category"
            }
        }
    }

    fun updateCategory(
        key: String,
        name: String,
        shortLabel: String,
        description: String,
        colorHex: String,
        bucket: String,
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().updateCategory(
                        key = key,
                        name = name.trim(),
                        shortLabel = shortLabel.trim().ifBlank { name.trim().take(10) },
                        description = description.trim(),
                        colorHex = colorHex.trim(),
                        bucket = bucket,
                    )
                }
            }
            res.onSuccess {
                toastMessage = "Category saved"
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to update category"
            }
        }
    }

    fun deleteCategory(key: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().deleteCategory(key) }
            }
            res.onSuccess {
                toastMessage = "Category deleted"
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to delete category"
            }
        }
    }

    fun checkForUpdates(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) updateState = UpdateState.Checking
            val res = withContext(Dispatchers.IO) {
                runCatching { AppUpdate.fetchLatest(BuildConfig.VERSION_NAME) }
            }
            res.onSuccess { rel ->
                updateState = when {
                    rel != null -> UpdateState.Available(rel)
                    !silent -> UpdateState.UpToDate
                    else -> UpdateState.Idle
                }
            }.onFailure { err ->
                if (!silent) {
                    updateState = UpdateState.Error(err.message ?: "Update check failed")
                }
            }
        }
    }

    fun downloadAndInstall(release: AppUpdate.Release) {
        val apkUrl = release.apk
        if (apkUrl.isNullOrBlank()) {
            updateState = UpdateState.Error("Release v${release.version} has no APK attached")
            return
        }
        viewModelScope.launch {
            updateState = UpdateState.Downloading(release, 0f)
            val ctx = getApplication<Application>()
            val apkFile = AppInstall.file(ctx, release.version)
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    if (!apkFile.exists() || (release.size > 0 && apkFile.length() != release.size)) {
                        AppInstall.download(apkUrl, apkFile, release.size) { p ->
                            viewModelScope.launch(Dispatchers.Main) {
                                updateState = UpdateState.Downloading(release, p)
                            }
                        }
                    }
                    val refusal = AppInstall.refusal(ctx, apkFile)
                    if (refusal != null) {
                        apkFile.delete()
                        error(refusal)
                    }
                    apkFile
                }
            }
            res.onSuccess { file ->
                updateState = UpdateState.Available(release)
                AppInstall.install(ctx, file)
            }.onFailure { err ->
                updateState = UpdateState.Error(err.message ?: "Update failed")
            }
        }
    }
}
