package app.dayshift.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class AppSettings(
    val dayStartHour: Int = 6,
    val timezone: String = ZoneId.systemDefault().id,
    val calorieTarget: Int = 2000,
    val quickCalories: List<Int> = listOf(100, 200, 350, 500),
)

data class TaskItem(
    val id: String,
    val title: String,
    val section: String, // "general" or "before_sleep"
    val isRecurring: Boolean,
    val notes: String = "",
    val dueDate: String? = null,
    val sortOrder: Int = 0,
    val completed: Boolean = false,
    val completedAt: String? = null,
    val streak: Int = 0,
) {
    val isBeforeSleep: Boolean get() = section == "before_sleep"
}

data class CalorieEntry(
    val id: String,
    val logicalDate: String,
    val kcal: Int,
    val label: String,
    val loggedAt: String,
)

data class CalorieSummary(
    val logicalDate: String,
    val totalKcal: Int,
    val targetKcal: Int,
    val remainingKcal: Int,
    val entries: List<CalorieEntry>,
)

data class DaySnapshot(
    val logicalDate: String,
    val currentLogicalDate: String,
    val isToday: Boolean,
    val isLateNight: Boolean,
    val nextResetAt: String,
    val settings: AppSettings,
    val tasks: List<TaskItem>,
    val calories: CalorieSummary,
) {
    val beforeSleepTasks: List<TaskItem> get() = tasks.filter { it.isBeforeSleep }
    val generalTasks: List<TaskItem> get() = tasks.filter { !it.isBeforeSleep }
}

object DayShiftJson {
    fun parseSettings(obj: JSONObject): AppSettings {
        val quickArr = obj.optJSONArray("quick_calories")
        val quick = mutableListOf<Int>()
        if (quickArr != null) {
            for (i in 0 until quickArr.length()) {
                val v = quickArr.optInt(i, 0)
                if (v > 0) quick.add(v)
            }
        }
        return AppSettings(
            dayStartHour = obj.optInt("day_start_hour", 6).coerceIn(0, 12),
            timezone = obj.optString("timezone", "UTC").ifBlank { "UTC" },
            calorieTarget = obj.optInt("calorie_target", 2000).coerceAtLeast(100),
            quickCalories = quick.ifEmpty { listOf(100, 200, 350, 500) },
        )
    }

    fun parseTask(obj: JSONObject): TaskItem = TaskItem(
        id = obj.getString("id"),
        title = obj.getString("title"),
        section = obj.optString("section", "general"),
        isRecurring = obj.optBoolean("is_recurring", false),
        notes = obj.optString("notes", ""),
        dueDate = obj.optString("due_date", "").takeIf { it.isNotEmpty() && !obj.isNull("due_date") },
        sortOrder = obj.optInt("sort_order", 0),
        completed = obj.optBoolean("completed", false),
        completedAt = obj.optString("completed_at", "").takeIf { it.isNotEmpty() && !obj.isNull("completed_at") },
        streak = obj.optInt("streak", 0),
    )

    fun parseCalorieEntry(obj: JSONObject): CalorieEntry = CalorieEntry(
        id = obj.getString("id"),
        logicalDate = obj.optString("logical_date", ""),
        kcal = obj.getInt("kcal"),
        label = obj.optString("label", ""),
        loggedAt = obj.optString("logged_at", ""),
    )

    fun parseCalories(obj: JSONObject): CalorieSummary {
        val entriesArr = obj.optJSONArray("entries") ?: JSONArray()
        val entries = (0 until entriesArr.length()).map { parseCalorieEntry(entriesArr.getJSONObject(it)) }
        return CalorieSummary(
            logicalDate = obj.optString("logical_date", ""),
            totalKcal = obj.optInt("total_kcal", 0),
            targetKcal = obj.optInt("target_kcal", 2000),
            remainingKcal = obj.optInt("remaining_kcal", 2000),
            entries = entries,
        )
    }

    fun parseDaySnapshot(raw: String): DaySnapshot {
        val obj = JSONObject(raw)
        val settings = parseSettings(obj.optJSONObject("settings") ?: JSONObject())
        val tasksArr = obj.optJSONArray("tasks") ?: JSONArray()
        val tasks = (0 until tasksArr.length()).map { parseTask(tasksArr.getJSONObject(it)) }
        val calories = parseCalories(obj.optJSONObject("calories") ?: JSONObject())
        return DaySnapshot(
            logicalDate = obj.getString("logical_date"),
            currentLogicalDate = obj.optString("current_logical_date", obj.getString("logical_date")),
            isToday = obj.optBoolean("is_today", true),
            isLateNight = obj.optBoolean("is_late_night", false),
            nextResetAt = obj.optString("next_reset_at", ""),
            settings = settings,
            tasks = tasks,
            calories = calories,
        )
    }

    fun toJson(snapshot: DaySnapshot): String {
        val root = JSONObject()
        root.put("logical_date", snapshot.logicalDate)
        root.put("current_logical_date", snapshot.currentLogicalDate)
        root.put("is_today", snapshot.isToday)
        root.put("is_late_night", snapshot.isLateNight)
        root.put("next_reset_at", snapshot.nextResetAt)

        val settingsObj = JSONObject()
        settingsObj.put("day_start_hour", snapshot.settings.dayStartHour)
        settingsObj.put("timezone", snapshot.settings.timezone)
        settingsObj.put("calorie_target", snapshot.settings.calorieTarget)
        val quickArr = JSONArray()
        snapshot.settings.quickCalories.forEach { quickArr.put(it) }
        settingsObj.put("quick_calories", quickArr)
        root.put("settings", settingsObj)

        val tasksArr = JSONArray()
        snapshot.tasks.forEach { t ->
            val o = JSONObject()
            o.put("id", t.id)
            o.put("title", t.title)
            o.put("section", t.section)
            o.put("is_recurring", t.isRecurring)
            o.put("notes", t.notes)
            if (t.dueDate != null) o.put("due_date", t.dueDate)
            o.put("sort_order", t.sortOrder)
            o.put("completed", t.completed)
            if (t.completedAt != null) o.put("completed_at", t.completedAt)
            o.put("streak", t.streak)
            tasksArr.put(o)
        }
        root.put("tasks", tasksArr)

        val calObj = JSONObject()
        calObj.put("logical_date", snapshot.calories.logicalDate)
        calObj.put("total_kcal", snapshot.calories.totalKcal)
        calObj.put("target_kcal", snapshot.calories.targetKcal)
        calObj.put("remaining_kcal", snapshot.calories.remainingKcal)
        val entriesArr = JSONArray()
        snapshot.calories.entries.forEach { e ->
            val eo = JSONObject()
            eo.put("id", e.id)
            eo.put("logical_date", e.logicalDate)
            eo.put("kcal", e.kcal)
            eo.put("label", e.label)
            eo.put("logged_at", e.loggedAt)
            entriesArr.put(eo)
        }
        calObj.put("entries", entriesArr)
        root.put("calories", calObj)
        return root.toString()
    }

    /** Formats YYYY-MM-DD as "Wed, Dec 16". */
    fun formatLogicalDate(dateStr: String): String = runCatching {
        val d = LocalDate.parse(dateStr)
        d.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
    }.getOrDefault(dateStr)

    /** Formats an ISO8601 UTC timestamp into local HH:mm. */
    fun formatLocalTime(isoUtc: String, tzName: String): String = runCatching {
        val instant = Instant.parse(isoUtc)
        val zone = runCatching { ZoneId.of(tzName) }.getOrDefault(ZoneId.systemDefault())
        instant.atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
    }.getOrDefault("")
}
