package app.dayshift.data

import android.content.Context
import android.content.SharedPreferences

class LocalStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_URL, value.trim().trimEnd('/')).apply()

    var apiToken: String
        get() = prefs.getString(KEY_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TOKEN, value.trim()).apply()

    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && apiToken.isNotBlank()

    fun saveTodaySnapshot(snapshot: DaySnapshot) {
        if (!snapshot.isToday) return
        prefs.edit()
            .putString(KEY_TODAY_JSON, DayShiftJson.toJson(snapshot))
            .putLong(KEY_TODAY_UPDATED, System.currentTimeMillis())
            .apply()
    }

    fun saveTodayRaw(rawJson: String) {
        prefs.edit()
            .putString(KEY_TODAY_JSON, rawJson)
            .putLong(KEY_TODAY_UPDATED, System.currentTimeMillis())
            .apply()
    }

    fun loadCachedToday(): DaySnapshot? {
        val raw = prefs.getString(KEY_TODAY_JSON, null) ?: return null
        return runCatching { DayShiftJson.parseDaySnapshot(raw) }.getOrNull()
    }

    fun optimisticallyToggleTask(taskId: String): DaySnapshot? {
        val snap = loadCachedToday() ?: return null
        val updatedTasks = snap.tasks.map { t ->
            if (t.id == taskId) t.copy(completed = !t.completed) else t
        }
        val next = snap.copy(tasks = updatedTasks)
        saveTodaySnapshot(next)
        return next
    }

    fun optimisticallyToggleSubtask(taskId: String, subtaskId: String): DaySnapshot? {
        val snap = loadCachedToday() ?: return null
        val next = snap.copy(tasks = snap.tasks.map { t -> if (t.id == taskId) t.withSubtaskToggled(subtaskId) else t })
        saveTodaySnapshot(next)
        return next
    }

    fun optimisticallyAddCounterEntry(counterId: String, amount: Int): DaySnapshot? {
        val snap = loadCachedToday() ?: return null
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
        val next = snap.copy(counters = updatedCounters)
        saveTodaySnapshot(next)
        return next
    }

    companion object {
        private const val PREFS_NAME = "dayshift_prefs"
        private const val KEY_URL = "server_url"
        private const val KEY_TOKEN = "api_token"
        private const val KEY_TODAY_JSON = "today_snapshot_json"
        private const val KEY_TODAY_UPDATED = "today_snapshot_updated_ms"
    }
}
