package app.dayshift.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class ApiException(val code: Int, message: String) : Exception(message)

class ApiClient(
    private val baseUrl: String,
    private val token: String,
) {
    private val cleanBase = baseUrl.trim().trimEnd('/')

    private fun request(method: String, path: String, body: JSONObject? = null): String {
        if (cleanBase.isBlank() || token.isBlank()) {
            throw ApiException(0, "Server URL and API token are required")
        }
        val conn = (URL("$cleanBase$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer ${token.trim()}")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "HTTP $code"
                throw ApiException(code, msg)
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    fun getTodayRaw(date: String? = null): String {
        val q = if (!date.isNullOrBlank()) "?date=$date" else ""
        return request("GET", "/api/today$q")
    }

    fun getToday(date: String? = null): DaySnapshot =
        DayShiftJson.parseDaySnapshot(getTodayRaw(date))

    // Tasks
    fun createTask(draft: TaskDraft, dueDate: String? = null): TaskItem {
        val body = taskJson(draft).apply {
            if (!dueDate.isNullOrBlank() && draft.repeatRule == "none") put("due_date", dueDate)
        }
        return DayShiftJson.parseTask(JSONObject(request("POST", "/api/tasks", body)))
    }

    fun updateTask(id: String, draft: TaskDraft): TaskItem =
        DayShiftJson.parseTask(JSONObject(request("PATCH", "/api/tasks/$id", taskJson(draft))))

    private fun taskJson(draft: TaskDraft): JSONObject = JSONObject().apply {
        put("title", draft.title)
        put("repeat_rule", draft.repeatRule)
        val arr = JSONArray()
        if (draft.repeatRule == "weekly") draft.repeatDays.forEach { arr.put(it) }
        put("repeat_days", arr)
        put("list_name", draft.listName)
        put("priority", draft.priority)
        put("notes", draft.notes)
        put("time_of_day", draft.timeOfDay)
        put("min_gap_days", draft.minGapDays)
        put("max_per_week", draft.maxPerWeek)
        put("default_duration_min", draft.defaultDurationMin)
        put("time_category", draft.timeCategory)
        put("importance", draft.importance)
        put("eval_mode", draft.evalMode)
        put("weekly_target_min", draft.weeklyTargetMin)
        put("subtasks", subtasksJson(draft.subtasks))
    }

    /** Subtasks with an empty id are new; the server keeps ids (and their checks) of the others. */
    private fun subtasksJson(subtasks: List<Subtask>): JSONArray {
        val arr = JSONArray()
        subtasks.filter { it.title.isNotBlank() }.forEach { st ->
            val o = JSONObject().put("title", st.title.trim())
            if (st.id.isNotBlank()) o.put("id", st.id)
            arr.put(o)
        }
        return arr
    }

    /** Checks or unchecks a subtask for [date] (default: today); returns the parent task. */
    fun toggleSubtask(id: String, date: String? = null, done: Boolean? = null): TaskItem {
        val body = JSONObject().apply {
            if (!date.isNullOrBlank()) put("date", date)
            if (done != null) put("done", done)
        }
        return DayShiftJson.parseTask(JSONObject(request("POST", "/api/subtasks/$id/toggle", body)))
    }

    fun toggleTask(
        id: String,
        date: String? = null,
        completed: Boolean? = null,
        durationMin: Int? = null,
    ): TaskItem {
        val body = JSONObject().apply {
            if (!date.isNullOrBlank()) put("date", date)
            if (completed != null) put("completed", completed)
            if (durationMin != null) put("duration_min", durationMin)
        }
        return DayShiftJson.parseTask(JSONObject(request("POST", "/api/tasks/$id/toggle", body)))
    }

    fun skipTask(id: String, date: String? = null, skipped: Boolean? = null): TaskItem {
        val body = JSONObject().apply {
            if (!date.isNullOrBlank()) put("date", date)
            if (skipped != null) put("skipped", skipped)
        }
        return DayShiftJson.parseTask(JSONObject(request("POST", "/api/tasks/$id/skip", body)))
    }

    fun deleteTask(id: String) {
        request("DELETE", "/api/tasks/$id")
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
    ): CounterItem {
        val body = JSONObject().apply {
            put("name", name)
            put("unit", unit)
            put("target", target)
            put("direction", direction)
            val arr = JSONArray()
            quickAdds.forEach { arr.put(it) }
            put("quick_adds", arr)
            put("pinned", pinned)
            put("time_category", timeCategory)
            put("importance", importance)
            put("eval_mode", evalMode)
            put("weekly_target", weeklyTarget)
        }
        return DayShiftJson.parseCounter(JSONObject(request("POST", "/api/counters", body)))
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
    ): CounterItem {
        val body = JSONObject().apply {
            put("name", name)
            put("unit", unit)
            put("target", target)
            put("direction", direction)
            val arr = JSONArray()
            quickAdds.forEach { arr.put(it) }
            put("quick_adds", arr)
            put("pinned", pinned)
            put("time_category", timeCategory)
            put("importance", importance)
            put("eval_mode", evalMode)
            put("weekly_target", weeklyTarget)
        }
        return DayShiftJson.parseCounter(JSONObject(request("PATCH", "/api/counters/$id", body)))
    }

    fun deleteCounter(id: String) {
        request("DELETE", "/api/counters/$id")
    }

    fun addCounterEntry(counterId: String, amount: Int, label: String = "", date: String? = null): CounterItem {
        val body = JSONObject().apply {
            put("amount", amount)
            if (label.isNotBlank()) put("label", label)
            if (!date.isNullOrBlank()) put("date", date)
        }
        val resp = JSONObject(request("POST", "/api/counters/$counterId/entries", body))
        return DayShiftJson.parseCounter(resp.getJSONObject("counter"))
    }

    fun deleteCounterEntry(entryId: String): CounterItem {
        val resp = JSONObject(request("DELETE", "/api/counter-entries/$entryId"))
        return DayShiftJson.parseCounter(resp.getJSONObject("counter"))
    }

    // Quick Logs / Daily Notes
    fun createLog(
        text: String,
        tag: String = "",
        category: String = "",
        durationMin: Int = 0,
        date: String? = null,
    ): DayLogEntry {
        val body = JSONObject().apply {
            put("text", text)
            if (tag.isNotBlank()) put("tag", tag)
            if (category.isNotBlank()) put("category", category)
            if (durationMin > 0) put("duration_min", durationMin)
            if (!date.isNullOrBlank()) put("date", date)
        }
        return DayShiftJson.parseLog(JSONObject(request("POST", "/api/logs", body)))
    }

    fun updateLog(
        id: String,
        text: String,
        tag: String = "",
        category: String = "",
        durationMin: Int = 0,
    ): DayLogEntry {
        val body = JSONObject().apply {
            put("text", text)
            put("tag", tag)
            put("category", category)
            put("duration_min", durationMin)
        }
        return DayShiftJson.parseLog(JSONObject(request("PATCH", "/api/logs/$id", body)))
    }

    fun deleteLog(id: String) {
        request("DELETE", "/api/logs/$id")
    }

    // Activity Time Tracking & Live Timer
    fun createTimeEntry(category: String, durationMin: Int, note: String = "", date: String? = null): TimeEntry {
        val body = JSONObject().apply {
            put("category", category)
            put("duration_min", durationMin)
            if (note.isNotBlank()) put("note", note)
            if (!date.isNullOrBlank()) put("date", date)
        }
        return DayShiftJson.parseTimeEntry(JSONObject(request("POST", "/api/time", body)))
    }

    fun deleteTimeEntry(id: String) {
        request("DELETE", "/api/time/$id")
    }

    fun startTimer(category: String, note: String = ""): ActiveTimer? {
        val body = JSONObject().apply {
            put("category", category)
            if (note.isNotBlank()) put("note", note)
        }
        val resp = JSONObject(request("POST", "/api/time/timer/start", body))
        return DayShiftJson.parseActiveTimer(resp.optJSONObject("active_timer"))
    }

    fun stopTimer(discard: Boolean = false, note: String? = null) {
        val body = JSONObject().apply {
            put("discard", discard)
            if (note != null) put("note", note)
        }
        request("POST", "/api/time/timer/stop", body)
    }

    fun getTimeStats(days: Int = 14): TimeStatsResponse =
        DayShiftJson.parseTimeStats(request("GET", "/api/time/stats?days=$days"))

    fun getScorecard(date: String? = null): ScorecardResponse {
        val q = if (!date.isNullOrBlank()) "?date=$date" else ""
        return DayShiftJson.parseScorecard(request("GET", "/api/scorecard$q"))
    }

    // Editable Activity Categories
    fun createCategory(
        name: String,
        shortLabel: String,
        description: String,
        colorHex: String,
        bucket: String,
    ): TimeCategory {
        val body = JSONObject().apply {
            put("name", name)
            put("short_label", shortLabel)
            put("description", description)
            put("color_hex", colorHex)
            put("bucket", bucket)
        }
        return DayShiftJson.parseCategory(JSONObject(request("POST", "/api/categories", body)))
    }

    fun updateCategory(
        key: String,
        name: String,
        shortLabel: String,
        description: String,
        colorHex: String,
        bucket: String,
    ): TimeCategory {
        val body = JSONObject().apply {
            put("name", name)
            put("short_label", shortLabel)
            put("description", description)
            put("color_hex", colorHex)
            put("bucket", bucket)
        }
        return DayShiftJson.parseCategory(JSONObject(request("PATCH", "/api/categories/$key", body)))
    }

    fun deleteCategory(key: String) {
        request("DELETE", "/api/categories/$key")
    }

    fun updateSettings(dayStartHour: Int? = null, timezone: String? = null): AppSettings {
        val body = JSONObject().apply {
            if (dayStartHour != null) put("day_start_hour", dayStartHour)
            if (!timezone.isNullOrBlank()) put("timezone", timezone)
        }
        return DayShiftJson.parseSettings(JSONObject(request("PATCH", "/api/settings", body)))
    }
}
