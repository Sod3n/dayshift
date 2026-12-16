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
    fun createTask(
        title: String,
        section: String,
        repeatRule: String,
        repeatDays: List<Int> = emptyList(),
        listName: String = "",
        priority: Int = 0,
        notes: String = "",
        dueDate: String? = null,
    ): TaskItem {
        val body = JSONObject().apply {
            put("title", title)
            put("section", section)
            put("repeat_rule", repeatRule)
            if (repeatRule == "weekly") {
                val arr = JSONArray()
                repeatDays.forEach { arr.put(it) }
                put("repeat_days", arr)
            }
            put("list_name", listName)
            put("priority", priority)
            put("notes", notes)
            if (!dueDate.isNullOrBlank() && repeatRule == "none") put("due_date", dueDate)
        }
        return DayShiftJson.parseTask(JSONObject(request("POST", "/api/tasks", body)))
    }

    fun updateTask(
        id: String,
        title: String,
        section: String,
        repeatRule: String,
        repeatDays: List<Int>,
        listName: String,
        priority: Int,
        notes: String,
    ): TaskItem {
        val body = JSONObject().apply {
            put("title", title)
            put("section", section)
            put("repeat_rule", repeatRule)
            val arr = JSONArray()
            repeatDays.forEach { arr.put(it) }
            put("repeat_days", arr)
            put("list_name", listName)
            put("priority", priority)
            put("notes", notes)
        }
        return DayShiftJson.parseTask(JSONObject(request("PATCH", "/api/tasks/$id", body)))
    }

    fun toggleTask(id: String, date: String? = null, completed: Boolean? = null): TaskItem {
        val body = JSONObject().apply {
            if (!date.isNullOrBlank()) put("date", date)
            if (completed != null) put("completed", completed)
        }
        return DayShiftJson.parseTask(JSONObject(request("POST", "/api/tasks/$id/toggle", body)))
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

    fun updateSettings(dayStartHour: Int? = null, timezone: String? = null): AppSettings {
        val body = JSONObject().apply {
            if (dayStartHour != null) put("day_start_hour", dayStartHour)
            if (!timezone.isNullOrBlank()) put("timezone", timezone)
        }
        return DayShiftJson.parseSettings(JSONObject(request("PATCH", "/api/settings", body)))
    }
}
