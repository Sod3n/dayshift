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
)

data class TaskItem(
    val id: String,
    val title: String,
    val section: String, // "general" or "before_sleep"
    val isRecurring: Boolean,
    val repeatRule: String = if (isRecurring) "daily" else "none", // "none", "daily", "weekly"
    val repeatDays: List<Int> = emptyList(), // ISO 1=Mon..7=Sun
    val listName: String = "",
    val priority: Int = 0, // 0..3
    val notes: String = "",
    val dueDate: String? = null,
    val sortOrder: Int = 0,
    val completed: Boolean = false,
    val completedAt: String? = null,
    val streak: Int = 0,
) {
    val isBeforeSleep: Boolean get() = section == "before_sleep"
}

data class CounterEntry(
    val id: String,
    val counterId: String,
    val logicalDate: String,
    val amount: Int,
    val label: String,
    val loggedAt: String,
)

data class CounterItem(
    val id: String,
    val name: String,
    val unit: String = "",
    val target: Int = 0,
    val direction: String = "min", // "min" (reach goal) or "max" (stay under limit)
    val quickAdds: List<Int> = listOf(1, 5, 10),
    val pinned: Boolean = true,
    val sortOrder: Int = 0,
    val logicalDate: String = "",
    val total: Int = 0,
    val remaining: Int = 0,
    val entries: List<CounterEntry> = emptyList(),
) {
    val isMaxLimit: Boolean get() = direction == "max"
    val hasTarget: Boolean get() = target > 0
    val unitSuffix: String get() = if (unit.isNotBlank()) " $unit" else ""

    fun progressFraction(): Float =
        if (target > 0) (total.toFloat() / target).coerceIn(0f, 1f) else 0f

    fun statusLabel(): String {
        if (target <= 0) return "${entries.size} log${if (entries.size == 1) "" else "s"}"
        return if (isMaxLimit) {
            if (remaining >= 0) "$remaining left" else "${-remaining} over"
        } else {
            if (remaining > 0) "$remaining to go" else "Goal reached ✓"
        }
    }
}

data class DaySnapshot(
    val logicalDate: String,
    val currentLogicalDate: String,
    val isToday: Boolean,
    val isLateNight: Boolean,
    val nextResetAt: String,
    val settings: AppSettings,
    val counters: List<CounterItem>,
    val tasks: List<TaskItem>,
    val upcomingCount: Int = 0,
) {
    val beforeSleepTasks: List<TaskItem> get() = tasks.filter { it.isBeforeSleep }
    val generalTasks: List<TaskItem> get() = tasks.filter { !it.isBeforeSleep }
    val pinnedCounters: List<CounterItem> get() = counters.filter { it.pinned }
}

object DayShiftJson {
    fun parseSettings(obj: JSONObject): AppSettings = AppSettings(
        dayStartHour = obj.optInt("day_start_hour", 6).coerceIn(0, 12),
        timezone = obj.optString("timezone", "UTC").ifBlank { "UTC" },
    )

    fun parseTask(obj: JSONObject): TaskItem {
        val repeatRule = obj.optString("repeat_rule", "").ifBlank {
            if (obj.optBoolean("is_recurring", false)) "daily" else "none"
        }
        val daysArr = obj.optJSONArray("repeat_days")
        val repeatDays = mutableListOf<Int>()
        if (daysArr != null) {
            for (i in 0 until daysArr.length()) {
                val d = daysArr.optInt(i, 0)
                if (d in 1..7) repeatDays.add(d)
            }
        }
        return TaskItem(
            id = obj.getString("id"),
            title = obj.getString("title"),
            section = obj.optString("section", "general"),
            isRecurring = repeatRule != "none",
            repeatRule = repeatRule,
            repeatDays = repeatDays,
            listName = obj.optString("list_name", ""),
            priority = obj.optInt("priority", 0).coerceIn(0, 3),
            notes = obj.optString("notes", ""),
            dueDate = obj.optString("due_date", "").takeIf { it.isNotEmpty() && !obj.isNull("due_date") },
            sortOrder = obj.optInt("sort_order", 0),
            completed = obj.optBoolean("completed", false),
            completedAt = obj.optString("completed_at", "").takeIf { it.isNotEmpty() && !obj.isNull("completed_at") },
            streak = obj.optInt("streak", 0),
        )
    }

    fun parseCounterEntry(obj: JSONObject): CounterEntry = CounterEntry(
        id = obj.getString("id"),
        counterId = obj.optString("counter_id", ""),
        logicalDate = obj.optString("logical_date", ""),
        amount = obj.getInt("amount"),
        label = obj.optString("label", ""),
        loggedAt = obj.optString("logged_at", ""),
    )

    fun parseCounter(obj: JSONObject): CounterItem {
        val qaArr = obj.optJSONArray("quick_adds")
        val quickAdds = mutableListOf<Int>()
        if (qaArr != null) {
            for (i in 0 until qaArr.length()) {
                val v = qaArr.optInt(i, 0)
                if (v != 0) quickAdds.add(v)
            }
        }
        val entriesArr = obj.optJSONArray("entries") ?: JSONArray()
        val entries = (0 until entriesArr.length()).map { parseCounterEntry(entriesArr.getJSONObject(it)) }
        val target = obj.optInt("target", 0).coerceAtLeast(0)
        val total = obj.optInt("total", 0)
        return CounterItem(
            id = obj.getString("id"),
            name = obj.getString("name"),
            unit = obj.optString("unit", ""),
            target = target,
            direction = obj.optString("direction", "min"),
            quickAdds = quickAdds.ifEmpty { listOf(1, 5, 10) },
            pinned = obj.optBoolean("pinned", true),
            sortOrder = obj.optInt("sort_order", 0),
            logicalDate = obj.optString("logical_date", ""),
            total = total,
            remaining = obj.optInt("remaining", if (target > 0) target - total else 0),
            entries = entries,
        )
    }

    fun parseDaySnapshot(raw: String): DaySnapshot {
        val obj = JSONObject(raw)
        val settings = parseSettings(obj.optJSONObject("settings") ?: JSONObject())
        val tasksArr = obj.optJSONArray("tasks") ?: JSONArray()
        val tasks = (0 until tasksArr.length()).map { parseTask(tasksArr.getJSONObject(it)) }
        val countersArr = obj.optJSONArray("counters") ?: JSONArray()
        val counters = (0 until countersArr.length()).map { parseCounter(countersArr.getJSONObject(it)) }
        return DaySnapshot(
            logicalDate = obj.getString("logical_date"),
            currentLogicalDate = obj.optString("current_logical_date", obj.getString("logical_date")),
            isToday = obj.optBoolean("is_today", true),
            isLateNight = obj.optBoolean("is_late_night", false),
            nextResetAt = obj.optString("next_reset_at", ""),
            settings = settings,
            counters = counters,
            tasks = tasks,
            upcomingCount = obj.optInt("upcoming_count", 0),
        )
    }

    fun toJson(snapshot: DaySnapshot): String {
        val root = JSONObject()
        root.put("logical_date", snapshot.logicalDate)
        root.put("current_logical_date", snapshot.currentLogicalDate)
        root.put("is_today", snapshot.isToday)
        root.put("is_late_night", snapshot.isLateNight)
        root.put("next_reset_at", snapshot.nextResetAt)
        root.put("upcoming_count", snapshot.upcomingCount)

        val settingsObj = JSONObject()
        settingsObj.put("day_start_hour", snapshot.settings.dayStartHour)
        settingsObj.put("timezone", snapshot.settings.timezone)
        root.put("settings", settingsObj)

        val countersArr = JSONArray()
        snapshot.counters.forEach { c ->
            val co = JSONObject()
            co.put("id", c.id)
            co.put("name", c.name)
            co.put("unit", c.unit)
            co.put("target", c.target)
            co.put("direction", c.direction)
            val qa = JSONArray()
            c.quickAdds.forEach { qa.put(it) }
            co.put("quick_adds", qa)
            co.put("pinned", c.pinned)
            co.put("sort_order", c.sortOrder)
            co.put("logical_date", c.logicalDate)
            co.put("total", c.total)
            co.put("remaining", c.remaining)
            val eArr = JSONArray()
            c.entries.forEach { e ->
                val eo = JSONObject()
                eo.put("id", e.id)
                eo.put("counter_id", e.counterId)
                eo.put("logical_date", e.logicalDate)
                eo.put("amount", e.amount)
                eo.put("label", e.label)
                eo.put("logged_at", e.loggedAt)
                eArr.put(eo)
            }
            co.put("entries", eArr)
            countersArr.put(co)
        }
        root.put("counters", countersArr)

        val tasksArr = JSONArray()
        snapshot.tasks.forEach { t ->
            val o = JSONObject()
            o.put("id", t.id)
            o.put("title", t.title)
            o.put("section", t.section)
            o.put("is_recurring", t.isRecurring)
            o.put("repeat_rule", t.repeatRule)
            val rArr = JSONArray()
            t.repeatDays.forEach { rArr.put(it) }
            o.put("repeat_days", rArr)
            o.put("list_name", t.listName)
            o.put("priority", t.priority)
            o.put("notes", t.notes)
            if (t.dueDate != null) o.put("due_date", t.dueDate)
            o.put("sort_order", t.sortOrder)
            o.put("completed", t.completed)
            if (t.completedAt != null) o.put("completed_at", t.completedAt)
            o.put("streak", t.streak)
            tasksArr.put(o)
        }
        root.put("tasks", tasksArr)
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
