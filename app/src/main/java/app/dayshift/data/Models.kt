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

/** A checklist item of a task; [done] is for the shown day (recurring tasks) or for good (one-off). */
data class Subtask(
    val id: String,
    val title: String,
    val done: Boolean = false,
)

/** One tick of a task for [date]: [time] is the local HH:mm it was ticked, or null when it was
 *  ticked on another day (back-filled or imported). ROUGH: when it was ticked, not when it was
 *  done (a shower before sleep may be ticked the next morning). */
data class TickLogEntry(val date: String, val time: String?)

/** One timed completion of a task for [date], in minutes. */
data class DurationLogEntry(val date: String, val durationMin: Int)

/** Where a task sits in the day. [key] is the server's time_of_day; ANYTIME ("") isn't tied to a time. */
enum class DayPart(val key: String, val label: String) {
    MORNING("morning", "Morning"),
    DAY("day", "Day"),
    EVENING("evening", "Evening"),
    ANYTIME("", "Anytime");

    companion object {
        fun of(key: String): DayPart = entries.firstOrNull { it.key == key } ?: ANYTIME
    }
}

/** User-editable activity time category (stored in DB, returned by /api/today & /api/categories). */
data class TimeCategory(
    val key: String,
    val name: String,
    val shortLabel: String = name,
    val description: String = "",
    val colorHex: String = "#818CF8",
    val bucket: String = "productive", // "productive", "personal", "leisure"
    val sortOrder: Int = 0,
) {
    val isProductive: Boolean get() = bucket == "productive"

    companion object {
        val DEFAULTS: List<TimeCategory> = listOf(
            TimeCategory("work", "Work", "Work", "Paid programming, reviewing results", "#818CF8", "productive", 0),
            TimeCategory("development", "Development", "Dev", "Illustration, MEXT, voice, makeup practice", "#34D399", "productive", 10),
            TimeCategory("physical", "Physical progress", "Physical", "Exercise, stretching, IPL", "#38BDF8", "productive", 20),
            TimeCategory("maintenance", "Maintenance", "Maint", "Cleaning, hygiene, household responsibilities", "#2DD4BF", "productive", 30),
            TimeCategory("personal", "Personal interests", "Personal", "Recreational programming, unrelated research", "#FBBF24", "personal", 40),
            TimeCategory("leisure", "Leisure", "Leisure", "Games, manhwa, entertainment", "#F472B6", "leisure", 50),
        )

        fun find(categories: List<TimeCategory>, key: String?): TimeCategory? {
            val k = key?.trim().orEmpty()
            if (k.isEmpty()) return null
            return categories.firstOrNull { it.key.equals(k, ignoreCase = true) }
        }
    }
}

/** Actionability tier for Focus view: visually separates what to push on vs what can safely wait. */
enum class FocusTier(val title: String, val subtitle: String, val defaultFolded: Boolean) {
    PUSH("Push now", "Behind on 7d target or core priority", false),
    TODAY("Today", "On-track scheduled items", false),
    DELAY("Can delay", "Optional, flexible, or 7d target already met", true),
    DONE("Done", "Completed or marked not done", true),
}

data class FocusGroup(val tier: FocusTier, val tasks: List<TaskItem>)

fun taskFocusTier(task: TaskItem): FocusTier {
    if (task.completed || task.skipped) return FocusTier.DONE
    if (task.isWaiting) return FocusTier.DELAY
    val ev = task.evaluation
    if (task.evalMode == "flexible" || task.importance == "optional") return FocusTier.DELAY
    if (task.evalMode == "weekly_volume" && ev?.status == "good") return FocusTier.DELAY
    if (ev?.status == "bad" || ev?.status == "warn") return FocusTier.PUSH
    if (task.importance == "core" || task.priority >= 2) return FocusTier.PUSH
    return FocusTier.TODAY
}

fun groupTasksByFocus(tasks: List<TaskItem>): List<FocusGroup> {
    val statusRank: (TaskItem) -> Int = { t ->
        when (t.evaluation?.status) {
            "bad" -> 0
            "warn" -> 1
            "good" -> 2
            else -> 3
        }
    }
    val impRank: (TaskItem) -> Int = { t ->
        when (t.importance) {
            "core" -> 0
            "standard" -> 1
            else -> 2
        }
    }
    val order = compareBy<TaskItem>(
        statusRank,
        impRank,
        { -it.priority },
        { it.sortOrder },
    )
    return FocusTier.entries.mapNotNull { tier ->
        val list = tasks.filter { taskFocusTier(it) == tier }
        if (list.isEmpty()) null else FocusGroup(tier, list.sortedWith(order))
    }
}

/** Tasks of one time of day, in display order: open, then waiting (not allowed yet), then done. */
data class TaskGroup(val part: DayPart, val tasks: List<TaskItem>) {
    val doneCount: Int get() = tasks.count { it.completed }
    /** Tasks that can be done on the shown day (waiting ones don't count). */
    val activeCount: Int get() = tasks.count { !it.isWaiting }
    /** Nothing left to do in this group: it starts folded. */
    val allDone: Boolean get() = tasks.none { !it.completed && !it.skipped && !it.isWaiting }
}

fun groupTasks(tasks: List<TaskItem>): List<TaskGroup> {
    val order = compareBy<TaskItem>(
        { if (it.skipped) 3 else if (it.completed) 2 else if (it.isWaiting) 1 else 0 },
        { -it.priority },
        { !it.isRecurring },
        { it.sortOrder },
    )
    return DayPart.entries.mapNotNull { part ->
        val inPart = tasks.filter { DayPart.of(it.timeOfDay) == part }
        if (inPart.isEmpty()) null else TaskGroup(part, inPart.sortedWith(order))
    }
}

data class TaskItem(
    val id: String,
    val title: String,
    val isRecurring: Boolean,
    val repeatRule: String = if (isRecurring) "daily" else "none", // "none", "daily", "weekly"
    val repeatDays: List<Int> = emptyList(), // ISO 1=Mon..7=Sun
    val listName: String = "",
    val priority: Int = 0, // 0..3
    val timeOfDay: String = "", // DayPart.key: "", "morning", "day", "evening"
    /** Limits (recurring only, 0 = off): days that must pass since it was last done,
     *  and at most this many times in any 7 days. */
    val minGapDays: Int = 0,
    val maxPerWeek: Int = 0,
    /** False while a limit doesn't allow it yet on the shown day; [availableOn] says from when. */
    val available: Boolean = true,
    val availableOn: String? = null,
    /** ROUGH: median local time (HH:mm) it gets *ticked*, from [tickTimeSamples] days; ticks come
     *  late or early, so this says nothing reliable about when it is done. */
    val usualTickTime: String? = null,
    val tickTimeSamples: Int = 0,
    val tickLog: List<TickLogEntry> = emptyList(),
    val notes: String = "",
    val dueDate: String? = null,
    val sortOrder: Int = 0,
    val completed: Boolean = false,
    val skipped: Boolean = false,
    val completedAt: String? = null,
    /** Optional logged duration (minutes) for this task's completion on the shown day; 0 = not logged. */
    val durationMin: Int = 0,
    val defaultDurationMin: Int = 0,
    val timeCategory: String = "",
    val importance: String = "standard", // "core", "standard", "optional"
    val evalMode: String = "cadence",    // "cadence", "weekly_volume", "flexible"
    val weeklyTargetMin: Int = 0,
    val evaluation: Evaluation? = null,
    val avgDurationMin: Int? = null,
    val totalDurationMin: Int = 0,
    val durationSamples: Int = 0,
    val durationLog: List<DurationLogEntry> = emptyList(),
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val totalDone: Int = 0,
    /** Last 28 days, oldest first: 1 done, 0 missed, - not scheduled or not over yet. */
    val recent: String = "",
    val subtasks: List<Subtask> = emptyList(),
) {
    val subtasksDone: Int get() = subtasks.count { it.done }
    val hasLimits: Boolean get() = minGapDays > 0 || maxPerWeek > 0
    /** Not done and not allowed yet on the shown day. */
    val isWaiting: Boolean get() = !available && !completed && !skipped

    /** Local mirror of the server rule: checking the last open subtask completes the task,
     *  unchecking one of a fully checked list reopens it. */
    fun withSubtaskToggled(subtaskId: String): TaskItem {
        if (subtasks.none { it.id == subtaskId }) return this
        val allBefore = subtasks.all { it.done }
        val next = subtasks.map { if (it.id == subtaskId) it.copy(done = !it.done) else it }
        val allAfter = next.all { it.done }
        val nextCompleted = when {
            allAfter && !allBefore -> true
            allBefore && !allAfter -> false
            else -> completed
        }
        return copy(subtasks = next, completed = nextCompleted)
    }
}

/** What the task editor produces; the server fills in the rest. */
data class TaskDraft(
    val title: String,
    val repeatRule: String,
    val repeatDays: List<Int>,
    val listName: String,
    val priority: Int,
    val notes: String,
    val subtasks: List<Subtask>,
    val timeOfDay: String = "",
    val minGapDays: Int = 0,
    val maxPerWeek: Int = 0,
    val defaultDurationMin: Int = 0,
    val timeCategory: String = "",
    val importance: String = "standard",
    val evalMode: String = "cadence",
    val weeklyTargetMin: Int = 0,
)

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
    val timeCategory: String = "",
    val importance: String = "standard",
    val evalMode: String = "weekly_budget",
    val weeklyTarget: Int = 0,
    val evaluation: Evaluation? = null,
    val logicalDate: String = "",
    val total: Int = 0,
    val remaining: Int = 0,
    val entries: List<CounterEntry> = emptyList(),
) {
    val isMaxLimit: Boolean get() = direction == "max"
    val hasTarget: Boolean get() = target > 0
    val unitSuffix: String get() = if (unit.isNotBlank()) " $unit" else ""
    /** Strips trailing parenthetical hints like "(1-3)" for tight widget labels. */
    val shortName: String get() = name.replace(SHORT_NAME_HINT, "").ifBlank { name }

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

    /** Compact value text for narrow 2-column widget tiles (e.g. "500/1.5k", "0/2k ml", "25/25 g ✓"). */
    fun compactWidgetValue(): String {
        val compactUnit = if (unit.isNotBlank() && unit.length <= 3) " $unit" else ""
        return if (hasTarget) {
            val doneMark = if (!isMaxLimit && remaining <= 0) " ✓" else ""
            "${formatCompactCount(total)}/${formatCompactCount(target)}$compactUnit$doneMark"
        } else {
            "${formatCompactCount(total)}$unitSuffix"
        }
    }

    companion object {
        private val SHORT_NAME_HINT = Regex("\\s*\\([^)]*\\)$")
    }
}

/** Formats large integers compactly for tight widget tiles (e.g. 1500 -> "1.5k", 2000 -> "2k"). */
fun formatCompactCount(value: Int): String {
    val abs = kotlin.math.abs(value)
    if (abs < 1000) return value.toString()
    val sign = if (value < 0) "-" else ""
    val whole = abs / 1000
    val tenths = (abs % 1000) / 100
    val rem = abs % 100
    return when {
        rem == 0 && tenths == 0 -> "${sign}${whole}k"
        rem == 0 -> "${sign}${whole}.${tenths}k"
        abs >= 10_000 -> "${sign}${whole}.${tenths}k"
        else -> value.toString()
    }
}

/** Multi-line friendly summary shown when the widget's COUNTERS group is folded. */
fun foldedCountersSummary(counters: List<CounterItem>): String =
    counters.joinToString(" · ") { c ->
        if (c.hasTarget) "${c.shortName} ${formatCompactCount(c.total)}/${formatCompactCount(c.target)}"
        else "${c.shortName} ${formatCompactCount(c.total)}"
    }

data class DayLogEntry(
    val id: String,
    val logicalDate: String,
    val text: String,
    val tag: String = "",
    val category: String = "",
    val durationMin: Int = 0,
    val loggedAt: String = "",
)

data class ActiveTimer(
    val category: String,
    val startedAt: String,
    val note: String = "",
)

data class TimeEntry(
    val id: String,
    val logicalDate: String,
    val category: String,
    val durationMin: Int,
    val note: String = "",
    val loggedAt: String = "",
)

data class TimeBreakdownItem(
    val id: String,
    val source: String, // "entry", "counter", "task", "log"
    val category: String,
    val durationMin: Int,
    val label: String,
    val loggedAt: String = "",
)

data class DayTimeSummary(
    val logicalDate: String = "",
    val byCategory: Map<String, Int> = emptyMap(),
    val targetByCategory: Map<String, Int> = emptyMap(),
    val productiveMin: Int = 0,
    val personalMin: Int = 0,
    val leisureMin: Int = 0,
    val loggedMin: Int = 0,
    val targetMin: Int = 0,
    val items: List<TimeBreakdownItem> = emptyList(),
) {
    fun minutesFor(key: String): Int = byCategory[key] ?: 0
    fun targetFor(key: String): Int = targetByCategory[key] ?: 0
}

data class TimeStatsResponse(
    val currentLogicalDate: String,
    val daysCount: Int,
    val activeTimer: ActiveTimer?,
    val categories: List<TimeCategory> = TimeCategory.DEFAULTS,
    val totals: DayTimeSummary,
    val days: List<DayTimeSummary>,
)

data class Evaluation(
    val importance: String = "standard",
    val mode: String = "",
    val status: String = "flexible", // "good", "warn", "bad", "flexible"
    val score: Int? = null,
    val label: String = "",
    val detail: String = "",
    val actual7d: Int = 0,
    val target7d: Int = 0,
)

data class ScorecardItem(
    val kind: String, // "task" or "counter"
    val id: String,
    val name: String,
    val unit: String = "",
    val evaluation: Evaluation,
)

data class ScorecardResponse(
    val logicalDate: String,
    val overallScore: Int?,
    val coreScore: Int?,
    val standardScore: Int?,
    val goodCount: Int,
    val warnCount: Int,
    val badCount: Int,
    val flexibleCount: Int,
    val items: List<ScorecardItem>,
)

data class DaySnapshot(
    val logicalDate: String,
    val currentLogicalDate: String,
    val isToday: Boolean,
    val isLateNight: Boolean,
    val nextResetAt: String,
    val settings: AppSettings,
    val counters: List<CounterItem>,
    val tasks: List<TaskItem>,
    val logs: List<DayLogEntry> = emptyList(),
    val activeTimer: ActiveTimer? = null,
    val timeEntries: List<TimeEntry> = emptyList(),
    val timeSummary: DayTimeSummary = DayTimeSummary(),
    val timeWeekSummary: DayTimeSummary = DayTimeSummary(),
    val upcomingCount: Int = 0,
    val categories: List<TimeCategory> = TimeCategory.DEFAULTS,
) {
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
        val ticked = obj.optJSONObject("ticked_times") ?: JSONObject()
        val logArr = ticked.optJSONArray("log") ?: JSONArray()
        val tickLog = (0 until logArr.length()).map { i ->
            val e = logArr.getJSONObject(i)
            TickLogEntry(
                date = e.optString("date", ""),
                time = e.optString("time", "").takeIf { it.isNotEmpty() && !e.isNull("time") },
            )
        }
        val durs = obj.optJSONObject("durations") ?: JSONObject()
        val durLogArr = durs.optJSONArray("log") ?: JSONArray()
        val durationLog = (0 until durLogArr.length()).mapNotNull { i ->
            val e = durLogArr.optJSONObject(i) ?: return@mapNotNull null
            val mins = e.optInt("duration_min", 0)
            if (mins > 0) DurationLogEntry(date = e.optString("date", ""), durationMin = mins) else null
        }
        val avgDuration = if (durs.has("avg") && !durs.isNull("avg")) durs.optInt("avg", 0).takeIf { it > 0 } else null
        val subArr = obj.optJSONArray("subtasks") ?: JSONArray()
        val subtasks = (0 until subArr.length()).map { i ->
            val s = subArr.getJSONObject(i)
            Subtask(id = s.getString("id"), title = s.optString("title", ""), done = s.optBoolean("done", false))
        }
        return TaskItem(
            id = obj.getString("id"),
            title = obj.getString("title"),
            isRecurring = repeatRule != "none",
            repeatRule = repeatRule,
            repeatDays = repeatDays,
            listName = obj.optString("list_name", ""),
            priority = obj.optInt("priority", 0).coerceIn(0, 3),
            timeOfDay = obj.optString("time_of_day", ""),
            minGapDays = obj.optInt("min_gap_days", 0),
            maxPerWeek = obj.optInt("max_per_week", 0),
            available = obj.optBoolean("available", true),
            availableOn = obj.optString("available_on", "").takeIf { it.isNotEmpty() && !obj.isNull("available_on") },
            usualTickTime = ticked.optString("usual", "").takeIf { it.isNotEmpty() && !ticked.isNull("usual") },
            tickTimeSamples = ticked.optInt("samples", 0),
            tickLog = tickLog,
            notes = obj.optString("notes", ""),
            dueDate = obj.optString("due_date", "").takeIf { it.isNotEmpty() && !obj.isNull("due_date") },
            sortOrder = obj.optInt("sort_order", 0),
            completed = obj.optBoolean("completed", false),
            skipped = obj.optBoolean("skipped", false),
            completedAt = obj.optString("completed_at", "").takeIf { it.isNotEmpty() && !obj.isNull("completed_at") },
            durationMin = obj.optInt("duration_min", 0).coerceAtLeast(0),
            defaultDurationMin = obj.optInt("default_duration_min", 0).coerceAtLeast(0),
            timeCategory = obj.optString("time_category", ""),
            importance = obj.optString("importance", "standard").ifBlank { "standard" },
            evalMode = obj.optString("eval_mode", "cadence").ifBlank { "cadence" },
            weeklyTargetMin = obj.optInt("weekly_target_min", 0).coerceAtLeast(0),
            evaluation = parseEvaluation(obj.optJSONObject("evaluation")),
            avgDurationMin = avgDuration,
            totalDurationMin = durs.optInt("total", 0).coerceAtLeast(0),
            durationSamples = durs.optInt("samples", 0).coerceAtLeast(0),
            durationLog = durationLog,
            streak = obj.optInt("streak", 0),
            bestStreak = obj.optInt("best_streak", 0),
            totalDone = obj.optInt("total_done", 0),
            recent = obj.optString("recent", ""),
            subtasks = subtasks,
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
            timeCategory = obj.optString("time_category", ""),
            importance = obj.optString("importance", "standard").ifBlank { "standard" },
            evalMode = obj.optString("eval_mode", "weekly_budget").ifBlank { "weekly_budget" },
            weeklyTarget = obj.optInt("weekly_target", 0).coerceAtLeast(0),
            evaluation = parseEvaluation(obj.optJSONObject("evaluation")),
            logicalDate = obj.optString("logical_date", ""),
            total = total,
            remaining = obj.optInt("remaining", if (target > 0) target - total else 0),
            entries = entries,
        )
    }

    fun parseLog(obj: JSONObject): DayLogEntry = DayLogEntry(
        id = obj.getString("id"),
        logicalDate = obj.optString("logical_date", ""),
        text = obj.optString("text", ""),
        tag = obj.optString("tag", ""),
        category = obj.optString("category", ""),
        durationMin = obj.optInt("duration_min", 0).coerceAtLeast(0),
        loggedAt = obj.optString("logged_at", ""),
    )

    fun parseActiveTimer(obj: JSONObject?): ActiveTimer? {
        if (obj == null) return null
        val cat = obj.optString("category", "")
        val startedAt = obj.optString("started_at", "")
        if (cat.isBlank() || startedAt.isBlank()) return null
        return ActiveTimer(category = cat, startedAt = startedAt, note = obj.optString("note", ""))
    }

    fun parseTimeEntry(obj: JSONObject): TimeEntry = TimeEntry(
        id = obj.getString("id"),
        logicalDate = obj.optString("logical_date", ""),
        category = obj.optString("category", ""),
        durationMin = obj.optInt("duration_min", 0).coerceAtLeast(0),
        note = obj.optString("note", ""),
        loggedAt = obj.optString("logged_at", ""),
    )

    fun parseCategory(obj: JSONObject): TimeCategory = TimeCategory(
        key = obj.optString("key", ""),
        name = obj.optString("name", obj.optString("key", "")),
        shortLabel = obj.optString("short_label", "").ifBlank { obj.optString("name", "") },
        description = obj.optString("description", ""),
        colorHex = obj.optString("color_hex", "#818CF8"),
        bucket = obj.optString("bucket", "productive"),
        sortOrder = obj.optInt("sort_order", 0),
    )

    fun parseCategories(arr: JSONArray?): List<TimeCategory> {
        if (arr == null || arr.length() == 0) return TimeCategory.DEFAULTS
        val list = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val cat = parseCategory(o)
            if (cat.key.isBlank()) null else cat
        }
        return if (list.isEmpty()) TimeCategory.DEFAULTS else list
    }

    fun parseDayTimeSummary(obj: JSONObject?): DayTimeSummary {
        if (obj == null) return DayTimeSummary()
        val byCatObj = obj.optJSONObject("by_category")
        val byCat = linkedMapOf<String, Int>()
        byCatObj?.keys()?.forEach { k ->
            byCat[k] = byCatObj.optInt(k, 0).coerceAtLeast(0)
        }
        val targetCatObj = obj.optJSONObject("target_by_category")
        val targetByCat = linkedMapOf<String, Int>()
        targetCatObj?.keys()?.forEach { k ->
            targetByCat[k] = targetCatObj.optInt(k, 0).coerceAtLeast(0)
        }
        val itemsArr = obj.optJSONArray("items") ?: JSONArray()
        val items = (0 until itemsArr.length()).mapNotNull { i ->
            val it = itemsArr.optJSONObject(i) ?: return@mapNotNull null
            TimeBreakdownItem(
                id = it.optString("id", ""),
                source = it.optString("source", "entry"),
                category = it.optString("category", ""),
                durationMin = it.optInt("duration_min", 0).coerceAtLeast(0),
                label = it.optString("label", ""),
                loggedAt = it.optString("logged_at", ""),
            )
        }
        return DayTimeSummary(
            logicalDate = obj.optString("logical_date", ""),
            byCategory = byCat,
            targetByCategory = targetByCat,
            productiveMin = obj.optInt("productive_min", 0).coerceAtLeast(0),
            personalMin = obj.optInt("personal_min", 0).coerceAtLeast(0),
            leisureMin = obj.optInt("leisure_min", 0).coerceAtLeast(0),
            loggedMin = obj.optInt("logged_min", 0).coerceAtLeast(0),
            targetMin = obj.optInt("target_min", 0).coerceAtLeast(0),
            items = items,
        )
    }

    fun parseTimeStats(raw: String): TimeStatsResponse {
        val obj = JSONObject(raw)
        val daysArr = obj.optJSONArray("days") ?: JSONArray()
        val days = (0 until daysArr.length()).map { parseDayTimeSummary(daysArr.getJSONObject(it)) }
        return TimeStatsResponse(
            currentLogicalDate = obj.optString("current_logical_date", ""),
            daysCount = obj.optInt("days_count", days.size),
            activeTimer = parseActiveTimer(obj.optJSONObject("active_timer")),
            categories = parseCategories(obj.optJSONArray("categories")),
            totals = parseDayTimeSummary(obj.optJSONObject("totals")),
            days = days,
        )
    }

    fun parseEvaluation(obj: JSONObject?): Evaluation? {
        if (obj == null) return null
        val score = if (obj.has("score") && !obj.isNull("score")) obj.optInt("score", 0) else null
        return Evaluation(
            importance = obj.optString("importance", "standard"),
            mode = obj.optString("mode", ""),
            status = obj.optString("status", "flexible"),
            score = score,
            label = obj.optString("label", ""),
            detail = obj.optString("detail", ""),
            actual7d = obj.optInt("actual_7d", 0),
            target7d = obj.optInt("target_7d", 0),
        )
    }

    fun evaluationToJson(ev: Evaluation): JSONObject = JSONObject().apply {
        put("importance", ev.importance)
        put("mode", ev.mode)
        put("status", ev.status)
        put("score", ev.score ?: JSONObject.NULL)
        put("label", ev.label)
        put("detail", ev.detail)
        put("actual_7d", ev.actual7d)
        put("target_7d", ev.target7d)
    }

    fun parseScorecard(raw: String): ScorecardResponse {
        val obj = JSONObject(raw)
        val counts = obj.optJSONObject("counts") ?: JSONObject()
        val itemsArr = obj.optJSONArray("items") ?: JSONArray()
        val items = (0 until itemsArr.length()).mapNotNull { i ->
            val it = itemsArr.optJSONObject(i) ?: return@mapNotNull null
            val ev = parseEvaluation(it) ?: return@mapNotNull null
            ScorecardItem(
                kind = it.optString("kind", "task"),
                id = it.optString("id", ""),
                name = it.optString("name", ""),
                unit = it.optString("unit", ""),
                evaluation = ev,
            )
        }
        fun optNullableInt(key: String): Int? =
            if (obj.has(key) && !obj.isNull(key)) obj.optInt(key, 0) else null
        return ScorecardResponse(
            logicalDate = obj.optString("logical_date", ""),
            overallScore = optNullableInt("overall_score"),
            coreScore = optNullableInt("core_score"),
            standardScore = optNullableInt("standard_score"),
            goodCount = counts.optInt("good", 0),
            warnCount = counts.optInt("warn", 0),
            badCount = counts.optInt("bad", 0),
            flexibleCount = counts.optInt("flexible", 0),
            items = items,
        )
    }

    fun parseDaySnapshot(raw: String): DaySnapshot {
        val obj = JSONObject(raw)
        val settings = parseSettings(obj.optJSONObject("settings") ?: JSONObject())
        val tasksArr = obj.optJSONArray("tasks") ?: JSONArray()
        val tasks = (0 until tasksArr.length()).map { parseTask(tasksArr.getJSONObject(it)) }
        val countersArr = obj.optJSONArray("counters") ?: JSONArray()
        val counters = (0 until countersArr.length()).map { parseCounter(countersArr.getJSONObject(it)) }
        val logsArr = obj.optJSONArray("logs") ?: JSONArray()
        val logs = (0 until logsArr.length()).map { parseLog(logsArr.getJSONObject(it)) }
        val timeArr = obj.optJSONArray("time_entries") ?: JSONArray()
        val timeEntries = (0 until timeArr.length()).map { parseTimeEntry(timeArr.getJSONObject(it)) }
        return DaySnapshot(
            logicalDate = obj.getString("logical_date"),
            currentLogicalDate = obj.optString("current_logical_date", obj.getString("logical_date")),
            isToday = obj.optBoolean("is_today", true),
            isLateNight = obj.optBoolean("is_late_night", false),
            nextResetAt = obj.optString("next_reset_at", ""),
            settings = settings,
            categories = parseCategories(obj.optJSONArray("categories")),
            counters = counters,
            tasks = tasks,
            logs = logs,
            activeTimer = parseActiveTimer(obj.optJSONObject("active_timer")),
            timeEntries = timeEntries,
            timeSummary = parseDayTimeSummary(obj.optJSONObject("time_summary")),
            timeWeekSummary = parseDayTimeSummary(obj.optJSONObject("time_week_summary")),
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

        val catsArr = JSONArray()
        snapshot.categories.forEach { cat ->
            catsArr.put(
                JSONObject()
                    .put("key", cat.key)
                    .put("name", cat.name)
                    .put("short_label", cat.shortLabel)
                    .put("description", cat.description)
                    .put("color_hex", cat.colorHex)
                    .put("bucket", cat.bucket)
                    .put("sort_order", cat.sortOrder),
            )
        }
        root.put("categories", catsArr)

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
            co.put("time_category", c.timeCategory)
            co.put("importance", c.importance)
            co.put("eval_mode", c.evalMode)
            co.put("weekly_target", c.weeklyTarget)
            c.evaluation?.let { co.put("evaluation", evaluationToJson(it)) }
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
            o.put("is_recurring", t.isRecurring)
            o.put("repeat_rule", t.repeatRule)
            val rArr = JSONArray()
            t.repeatDays.forEach { rArr.put(it) }
            o.put("repeat_days", rArr)
            o.put("list_name", t.listName)
            o.put("priority", t.priority)
            o.put("time_of_day", t.timeOfDay)
            o.put("min_gap_days", t.minGapDays)
            o.put("max_per_week", t.maxPerWeek)
            o.put("available", t.available)
            if (t.availableOn != null) o.put("available_on", t.availableOn)
            val logArr = JSONArray()
            t.tickLog.forEach { e ->
                logArr.put(JSONObject().put("date", e.date).put("time", e.time ?: JSONObject.NULL))
            }
            o.put(
                "ticked_times",
                JSONObject()
                    .put("rough", true)
                    .put("usual", t.usualTickTime ?: JSONObject.NULL)
                    .put("samples", t.tickTimeSamples)
                    .put("log", logArr),
            )
            o.put("notes", t.notes)
            if (t.dueDate != null) o.put("due_date", t.dueDate)
            o.put("sort_order", t.sortOrder)
            o.put("completed", t.completed)
            o.put("skipped", t.skipped)
            if (t.completedAt != null) o.put("completed_at", t.completedAt)
            o.put("duration_min", t.durationMin)
            o.put("default_duration_min", t.defaultDurationMin)
            o.put("time_category", t.timeCategory)
            o.put("importance", t.importance)
            o.put("eval_mode", t.evalMode)
            o.put("weekly_target_min", t.weeklyTargetMin)
            t.evaluation?.let { o.put("evaluation", evaluationToJson(it)) }
            val durLogArr = JSONArray()
            t.durationLog.forEach { e ->
                durLogArr.put(JSONObject().put("date", e.date).put("duration_min", e.durationMin))
            }
            o.put(
                "durations",
                JSONObject()
                    .put("avg", t.avgDurationMin ?: JSONObject.NULL)
                    .put("total", t.totalDurationMin)
                    .put("samples", t.durationSamples)
                    .put("log", durLogArr),
            )
            o.put("streak", t.streak)
            o.put("best_streak", t.bestStreak)
            o.put("total_done", t.totalDone)
            o.put("recent", t.recent)
            val sArr = JSONArray()
            t.subtasks.forEach { st ->
                sArr.put(JSONObject().put("id", st.id).put("title", st.title).put("done", st.done))
            }
            o.put("subtasks", sArr)
            tasksArr.put(o)
        }
        root.put("tasks", tasksArr)

        val logsArr = JSONArray()
        snapshot.logs.forEach { l ->
            logsArr.put(
                JSONObject()
                    .put("id", l.id)
                    .put("logical_date", l.logicalDate)
                    .put("text", l.text)
                    .put("tag", l.tag)
                    .put("category", l.category)
                    .put("duration_min", l.durationMin)
                    .put("logged_at", l.loggedAt)
            )
        }
        root.put("logs", logsArr)

        snapshot.activeTimer?.let { at ->
            root.put(
                "active_timer",
                JSONObject()
                    .put("category", at.category)
                    .put("started_at", at.startedAt)
                    .put("note", at.note),
            )
        }
        val teArr = JSONArray()
        snapshot.timeEntries.forEach { te ->
            teArr.put(
                JSONObject()
                    .put("id", te.id)
                    .put("logical_date", te.logicalDate)
                    .put("category", te.category)
                    .put("duration_min", te.durationMin)
                    .put("note", te.note)
                    .put("logged_at", te.loggedAt),
            )
        }
        root.put("time_entries", teArr)
        val ts = snapshot.timeSummary
        val byCatObj = JSONObject()
        ts.byCategory.forEach { (k, v) -> byCatObj.put(k, v) }
        val tsItems = JSONArray()
        ts.items.forEach { it ->
            tsItems.put(
                JSONObject()
                    .put("id", it.id)
                    .put("source", it.source)
                    .put("category", it.category)
                    .put("duration_min", it.durationMin)
                    .put("label", it.label)
                    .put("logged_at", it.loggedAt),
            )
        }
        root.put(
            "time_summary",
            JSONObject()
                .put("logical_date", ts.logicalDate)
                .put("by_category", byCatObj)
                .put("productive_min", ts.productiveMin)
                .put("personal_min", ts.personalMin)
                .put("leisure_min", ts.leisureMin)
                .put("logged_min", ts.loggedMin)
                .put("target_min", ts.targetMin)
                .put("items", tsItems),
        )
        val tws = snapshot.timeWeekSummary
        val weekByCatObj = JSONObject()
        val weekTargetByCatObj = JSONObject()
        tws.byCategory.forEach { (k, v) -> weekByCatObj.put(k, v) }
        tws.targetByCategory.forEach { (k, v) -> weekTargetByCatObj.put(k, v) }
        root.put(
            "time_week_summary",
            JSONObject()
                .put("logical_date", tws.logicalDate)
                .put("by_category", weekByCatObj)
                .put("target_by_category", weekTargetByCatObj)
                .put("productive_min", tws.productiveMin)
                .put("personal_min", tws.personalMin)
                .put("leisure_min", tws.leisureMin)
                .put("logged_min", tws.loggedMin)
                .put("target_min", tws.targetMin),
        )
        return root.toString()
    }

    /** Formats YYYY-MM-DD as "Wed, Dec 16". */
    fun formatLogicalDate(dateStr: String): String = runCatching {
        val d = LocalDate.parse(dateStr)
        d.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
    }.getOrDefault(dateStr)

    /** "Ready tomorrow", "Ready Sat" (within a week) or "Ready Dec 28", seen from [shownDate]. */
    fun formatReadyOn(availableOn: String, shownDate: String): String = runCatching {
        val on = LocalDate.parse(availableOn)
        val days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(shownDate), on)
        when {
            days <= 0 -> "Ready"
            days == 1L -> "Ready tomorrow"
            days < 7 -> "Ready " + on.format(DateTimeFormatter.ofPattern("EEE", Locale.US))
            else -> "Ready " + on.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
        }
    }.getOrDefault("Ready $availableOn")

    /** Local HH:mm the task was ticked, if it was ticked on [logicalDate] itself (between its day
     *  start and the next one); null for back-filled or forward ticks. ROUGH: tick time, not
     *  when it was done. */
    fun tickTimeOnDay(completedAt: String?, logicalDate: String, settings: AppSettings): String? {
        if (completedAt.isNullOrBlank()) return null
        return runCatching {
            val zone = runCatching { ZoneId.of(settings.timezone) }.getOrDefault(ZoneId.systemDefault())
            val at = Instant.parse(completedAt).atZone(zone)
            val dayStart = LocalDate.parse(logicalDate).atTime(settings.dayStartHour, 0).atZone(zone)
            if (at.isBefore(dayStart) || !at.isBefore(dayStart.plusDays(1))) null
            else at.format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
        }.getOrNull()
    }

    /** Formats a minute count compactly: 25 -> "25m", 60 -> "1h", 75 -> "1h 15m". */
    fun formatDuration(minutes: Int): String = when {
        minutes <= 0 -> ""
        minutes < 60 -> "${minutes}m"
        minutes % 60 == 0 -> "${minutes / 60}h"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }

    /** Same as [formatDuration], but renders 0 as "0m". */
    fun formatDurationOrZero(minutes: Int): String =
        if (minutes <= 0) "0m" else formatDuration(minutes)

    /** Elapsed whole minutes since an ISO8601 UTC timestamp (clamped >= 0). */
    fun elapsedMinutesSince(isoUtc: String, nowInstant: Instant = Instant.now()): Int = runCatching {
        val sec = java.time.Duration.between(Instant.parse(isoUtc), nowInstant).seconds
        if (sec < 0) 0 else (sec / 60).toInt()
    }.getOrDefault(0)

    /** Formats an ISO8601 UTC timestamp into local HH:mm. */
    fun formatLocalTime(isoUtc: String, tzName: String): String = runCatching {
        val instant = Instant.parse(isoUtc)
        val zone = runCatching { ZoneId.of(tzName) }.getOrDefault(ZoneId.systemDefault())
        instant.atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
    }.getOrDefault("")
}
