package app.dayshift.data

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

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
        val parsed = runCatching { DayShiftJson.parseDaySnapshot(raw) }.getOrNull() ?: return null
        return PendingOutboxLogic.applyToSnapshot(parsed, loadPendingActions())
    }

    // --- Durable pending mutation outbox (serialized with commit() so taps survive process death) ---

    fun loadPendingActions(): List<PendingAction> = synchronized(outboxLock) {
        PendingOutboxLogic.parse(prefs.getString(KEY_PENDING_OUTBOX, null))
    }

    fun pendingCount(): Int = loadPendingActions().size

    fun enqueuePendingAction(action: PendingAction): Int = synchronized(outboxLock) {
        val updated = PendingOutboxLogic.enqueue(loadPendingActions(), action)
        prefs.edit().putString(KEY_PENDING_OUTBOX, PendingOutboxLogic.serialize(updated)).commit()
        updated.size
    }

    fun removePendingAction(id: String): Int = synchronized(outboxLock) {
        val updated = loadPendingActions().filterNot { it.id == id }
        prefs.edit().putString(KEY_PENDING_OUTBOX, PendingOutboxLogic.serialize(updated)).commit()
        updated.size
    }

    // --- The widget's shown day: today, or yesterday/tomorrow for ticking a day late or early.

    /** -1, 0 or +1 days from today. Falls back to today [WIDGET_DAY_RESET_MS] after the last
     *  tap on the widget, so a forgotten "yesterday" doesn't take the next tick. */
    fun widgetDayOffset(nowMs: Long = System.currentTimeMillis()): Int {
        val offset = prefs.getInt(KEY_WIDGET_OFFSET, 0)
        if (offset == 0) return 0
        val setAt = prefs.getLong(KEY_WIDGET_OFFSET_AT, 0L)
        return if (nowMs - setAt > WIDGET_DAY_RESET_MS) 0 else offset
    }

    /** Sets the shown day and restarts the fall-back-to-today countdown. */
    fun setWidgetDayOffset(offset: Int, nowMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putInt(KEY_WIDGET_OFFSET, offset.coerceIn(-1, 1))
            .putLong(KEY_WIDGET_OFFSET_AT, nowMs)
            .apply()
    }

    /** The logical date the widget shows, or null before the first sync. */
    fun widgetDate(): String? {
        val today = loadCachedToday() ?: return null
        val offset = widgetDayOffset()
        if (offset == 0) return today.logicalDate
        return runCatching { LocalDate.parse(today.logicalDate).plusDays(offset.toLong()).toString() }.getOrNull()
    }

    fun saveWidgetDayRaw(rawJson: String) {
        prefs.edit().putString(KEY_WIDGET_DAY_JSON, rawJson).apply()
    }

    /** The snapshot of the widget's shown day; null while another day is still loading. */
    fun loadWidgetSnapshot(): DaySnapshot? {
        if (widgetDayOffset() == 0) return loadCachedToday()
        val want = widgetDate() ?: return null
        val raw = prefs.getString(KEY_WIDGET_DAY_JSON, null) ?: return null
        val parsed = runCatching { DayShiftJson.parseDaySnapshot(raw) }.getOrNull()?.takeIf { it.logicalDate == want }
            ?: return null
        return PendingOutboxLogic.applyToSnapshot(parsed, loadPendingActions())
    }

    /** Applies [change] to the widget's shown day (today's cache or the other day's). */
    private fun updateWidgetSnapshot(change: (DaySnapshot) -> DaySnapshot): DaySnapshot? {
        if (widgetDayOffset() == 0) {
            val snap = loadCachedToday() ?: return null
            return change(snap).also { saveTodaySnapshot(it) }
        }
        val snap = loadWidgetSnapshot() ?: return null
        return change(snap).also { saveWidgetDayRaw(DayShiftJson.toJson(it)) }
    }

    /** Groups the user folded or unfolded by hand on the widget, as "date|PART" keys. */
    fun widgetFlippedGroups(): Set<String> = prefs.getStringSet(KEY_WIDGET_FLIPPED, emptySet()).orEmpty()

    fun flipWidgetGroup(date: String, part: String) {
        val key = "$date|$part"
        // Keep only the last few days' keys
        val oldest = runCatching { LocalDate.parse(date).minusDays(2).toString() }.getOrDefault("")
        val kept = widgetFlippedGroups().filter { it.substringBefore('|') >= oldest }.toMutableSet()
        if (!kept.add(key)) kept.remove(key)
        prefs.edit().putStringSet(KEY_WIDGET_FLIPPED, kept).apply()
    }

    /** The widget's COUNTERS group: folded to a one-line summary until opened; stays as left. */
    var widgetCountersFolded: Boolean
        get() = prefs.getBoolean(KEY_WIDGET_COUNTERS_FOLDED, true)
        set(value) = prefs.edit().putBoolean(KEY_WIDGET_COUNTERS_FOLDED, value).apply()

    fun optimisticallyToggleTask(taskId: String): DaySnapshot? = updateWidgetSnapshot { snap ->
        snap.copy(
            tasks = snap.tasks.map { t ->
                if (t.id == taskId) {
                    val nextDone = !t.completed
                    t.copy(
                        completed = nextDone,
                        skipped = if (nextDone) false else t.skipped,
                        durationMin = if (nextDone) (if (t.durationMin > 0) t.durationMin else t.defaultDurationMin) else 0,
                        subtasks = if (!nextDone) t.subtasks.map { it.copy(done = false) } else t.subtasks,
                    )
                } else {
                    t
                }
            }
        )
    }

    fun optimisticallyToggleSubtask(taskId: String, subtaskId: String): DaySnapshot? = updateWidgetSnapshot { snap ->
        snap.copy(tasks = snap.tasks.map { t -> if (t.id == taskId) t.withSubtaskToggled(subtaskId) else t })
    }

    fun optimisticallyAddCounterEntry(counterId: String, amount: Int): DaySnapshot? = updateWidgetSnapshot { snap ->
        snap.copy(
            counters = snap.counters.map { c ->
                if (c.id == counterId) {
                    val newTotal = c.total + amount
                    c.copy(total = newTotal, remaining = if (c.target > 0) c.target - newTotal else 0)
                } else {
                    c
                }
            }
        )
    }

    companion object {
        private val outboxLock = Any()
        private const val PREFS_NAME = "dayshift_prefs"
        private const val KEY_URL = "server_url"
        private const val KEY_TOKEN = "api_token"
        private const val KEY_TODAY_JSON = "today_snapshot_json"
        private const val KEY_TODAY_UPDATED = "today_snapshot_updated_ms"
        private const val KEY_WIDGET_OFFSET = "widget_day_offset"
        private const val KEY_WIDGET_OFFSET_AT = "widget_day_offset_at_ms"
        private const val KEY_WIDGET_DAY_JSON = "widget_day_snapshot_json"
        private const val KEY_WIDGET_FLIPPED = "widget_flipped_groups"
        private const val KEY_WIDGET_COUNTERS_FOLDED = "widget_counters_folded"
        private const val KEY_PENDING_OUTBOX = "pending_outbox_json"
        const val WIDGET_DAY_RESET_MS = 5 * 60 * 1000L
    }
}
