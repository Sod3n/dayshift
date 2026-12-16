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
import app.dayshift.data.TaskItem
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

    fun toggleTask(task: TaskItem) {
        val snap = snapshot ?: return
        val newCompleted = !task.completed
        // Optimistic update
        val optimistic = snap.copy(
            tasks = snap.tasks.map { if (it.id == task.id) it.copy(completed = newCompleted) else it }
        )
        snapshot = optimistic
        if (optimistic.isToday) {
            store.saveTodaySnapshot(optimistic)
            DayShiftWidgetProvider.refreshWidgets(getApplication())
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().toggleTask(task.id, date = snap.logicalDate, completed = newCompleted)
                }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to update task"
                refresh(selectedDate)
            }
        }
    }

    fun createTask(title: String, section: String, isRecurring: Boolean, notes: String) {
        if (title.isBlank()) return
        val due = if (!isRecurring && selectedDate != null) selectedDate else null
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().createTask(
                        title = title.trim(),
                        section = section,
                        isRecurring = isRecurring,
                        notes = notes.trim(),
                        dueDate = due,
                    )
                }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to create task"
            }
        }
    }

    fun updateTask(id: String, title: String, section: String, isRecurring: Boolean, notes: String) {
        if (title.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().updateTask(id, title.trim(), section, isRecurring, notes.trim())
                }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to edit task"
            }
        }
    }

    fun deleteTask(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().deleteTask(id) }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to delete task"
            }
        }
    }

    fun addCalorie(kcal: Int, label: String = "") {
        if (kcal == 0) return
        val targetDate = selectedDate ?: snapshot?.logicalDate
        snapshot?.let { snap ->
            val newTotal = snap.calories.totalKcal + kcal
            val optimistic = snap.copy(
                calories = snap.calories.copy(
                    totalKcal = newTotal,
                    remainingKcal = snap.calories.targetKcal - newTotal,
                )
            )
            snapshot = optimistic
            if (optimistic.isToday) {
                store.saveTodaySnapshot(optimistic)
                DayShiftWidgetProvider.refreshWidgets(getApplication())
            }
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().addCalorie(kcal, label.trim(), date = targetDate) }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to log calories"
                refresh(selectedDate)
            }
        }
    }

    fun deleteCalorie(entryId: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api().deleteCalorie(entryId) }
            }
            res.onSuccess {
                refresh(selectedDate)
            }.onFailure { err ->
                errorMessage = err.message ?: "Failed to delete entry"
            }
        }
    }

    fun updateServerSettings(
        dayStartHour: Int,
        timezone: String,
        calorieTarget: Int,
        quickCalories: List<Int>,
    ) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    api().updateSettings(
                        dayStartHour = dayStartHour,
                        timezone = timezone,
                        calorieTarget = calorieTarget,
                        quickCalories = quickCalories,
                    )
                }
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
