package app.dayshift.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Durable offline/retry mutation stored on disk before any network call so a tap in the widget
 * or app can never be silently dropped on VPN drops, Doze, or rapid consecutive taps.
 */
data class PendingAction(
    val id: String = UUID.randomUUID().toString(),
    val kind: String, // "toggle_task", "skip_task", "toggle_subtask", "add_counter"
    val logicalDate: String,
    val targetId: String, // taskId or counterId
    val subtaskId: String = "",
    val boolVal: Boolean = true,
    val intVal: Int? = null,
    val label: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    companion object {
        const val KIND_TOGGLE_TASK = "toggle_task"
        const val KIND_SKIP_TASK = "skip_task"
        const val KIND_TOGGLE_SUBTASK = "toggle_subtask"
        const val KIND_ADD_COUNTER = "add_counter"
    }
}

object PendingOutboxLogic {

    fun parse(raw: String?): List<PendingAction> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val kind = o.optString("kind", "")
                val date = o.optString("logical_date", "")
                val targetId = o.optString("target_id", "")
                if (kind.isBlank() || date.isBlank() || targetId.isBlank()) return@mapNotNull null
                val intVal = if (o.has("int_val") && !o.isNull("int_val")) o.optInt("int_val") else null
                PendingAction(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    kind = kind,
                    logicalDate = date,
                    targetId = targetId,
                    subtaskId = o.optString("subtask_id", ""),
                    boolVal = o.optBoolean("bool_val", true),
                    intVal = intVal,
                    label = o.optString("label", ""),
                    createdAtMs = o.optLong("created_at_ms", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun serialize(actions: List<PendingAction>): String {
        val arr = JSONArray()
        actions.forEach { a ->
            val o = JSONObject()
                .put("id", a.id)
                .put("kind", a.kind)
                .put("logical_date", a.logicalDate)
                .put("target_id", a.targetId)
                .put("subtask_id", a.subtaskId)
                .put("bool_val", a.boolVal)
                .put("label", a.label)
                .put("created_at_ms", a.createdAtMs)
            if (a.intVal != null) o.put("int_val", a.intVal) else o.put("int_val", JSONObject.NULL)
            arr.put(o)
        }
        return arr.toString()
    }

    /** Coalesces redundant state toggles on the same item+day while preserving every counter add. */
    fun enqueue(existing: List<PendingAction>, next: PendingAction): List<PendingAction> {
        val filtered = when (next.kind) {
            PendingAction.KIND_TOGGLE_TASK, PendingAction.KIND_SKIP_TASK -> existing.filterNot { a ->
                val sameTaskDay = a.targetId == next.targetId && a.logicalDate == next.logicalDate
                val supersededSub = sameTaskDay && a.kind == PendingAction.KIND_TOGGLE_SUBTASK &&
                    ((next.kind == PendingAction.KIND_TOGGLE_TASK && !next.boolVal) ||
                        (next.kind == PendingAction.KIND_SKIP_TASK && next.boolVal))
                (sameTaskDay && (a.kind == PendingAction.KIND_TOGGLE_TASK || a.kind == PendingAction.KIND_SKIP_TASK)) ||
                    supersededSub
            }
            PendingAction.KIND_TOGGLE_SUBTASK -> existing.filterNot { a ->
                a.kind == PendingAction.KIND_TOGGLE_SUBTASK &&
                    a.subtaskId == next.subtaskId &&
                    a.logicalDate == next.logicalDate
            }
            else -> existing
        }
        return filtered + next
    }

    /** Re-applies queued local mutations onto a freshly fetched snapshot so sync never reverts them. */
    fun applyToSnapshot(snapshot: DaySnapshot, pending: List<PendingAction>): DaySnapshot {
        val matching = pending.filter { it.logicalDate == snapshot.logicalDate }
        if (matching.isEmpty()) return snapshot
        var cur = snapshot
        matching.forEach { action ->
            cur = when (action.kind) {
                PendingAction.KIND_TOGGLE_TASK -> cur.copy(
                    tasks = cur.tasks.map { t ->
                        if (t.id == action.targetId) {
                            val nextDone = action.boolVal
                            val dur = if (nextDone) {
                                action.intVal ?: (if (t.durationMin > 0) t.durationMin else t.defaultDurationMin)
                            } else {
                                0
                            }
                            t.copy(
                                completed = nextDone,
                                skipped = if (nextDone) false else t.skipped,
                                durationMin = dur,
                                subtasks = if (!nextDone) t.subtasks.map { s -> s.copy(done = false) } else t.subtasks,
                            )
                        } else {
                            t
                        }
                    },
                )
                PendingAction.KIND_SKIP_TASK -> cur.copy(
                    tasks = cur.tasks.map { t ->
                        if (t.id == action.targetId) {
                            val nextSkipped = action.boolVal
                            t.copy(
                                skipped = nextSkipped,
                                completed = if (nextSkipped) false else t.completed,
                                durationMin = if (nextSkipped) 0 else t.durationMin,
                                subtasks = if (nextSkipped) t.subtasks.map { s -> s.copy(done = false) } else t.subtasks,
                            )
                        } else {
                            t
                        }
                    },
                )
                PendingAction.KIND_TOGGLE_SUBTASK -> cur.copy(
                    tasks = cur.tasks.map { t ->
                        if (t.id == action.targetId) {
                            val nextSubs = t.subtasks.map { s ->
                                if (s.id == action.subtaskId) s.copy(done = action.boolVal) else s
                            }
                            t.copy(
                                subtasks = nextSubs,
                                completed = nextSubs.isNotEmpty() && nextSubs.all { it.done },
                            )
                        } else {
                            t
                        }
                    },
                )
                PendingAction.KIND_ADD_COUNTER -> {
                    val amt = action.intVal ?: 0
                    cur.copy(
                        counters = cur.counters.map { c ->
                            if (c.id == action.targetId) {
                                val newTotal = c.total + amt
                                c.copy(total = newTotal, remaining = if (c.target > 0) c.target - newTotal else 0)
                            } else {
                                c
                            }
                        },
                    )
                }
                else -> cur
            }
        }
        return cur
    }
}

data class FlushResult(
    val remaining: Int,
    val lastError: String? = null,
)

/**
 * Single-flight synchronized outbox drainer shared by both the widget and the main app so rapid
 * taps execute strictly in order and never race with snapshot refreshes.
 */
object SyncOutbox {
    private val lock = Any()

    fun flush(store: LocalStore): FlushResult = synchronized(lock) {
        if (!store.isConfigured) {
            return FlushResult(store.loadPendingActions().size, "Not configured")
        }
        val api = ApiClient(store.serverUrl, store.apiToken)
        var lastErr: String? = null
        while (true) {
            val pending = store.loadPendingActions()
            val next = pending.firstOrNull() ?: break
            val res = runCatching {
                when (next.kind) {
                    PendingAction.KIND_TOGGLE_TASK -> api.toggleTask(
                        id = next.targetId,
                        date = next.logicalDate,
                        completed = next.boolVal,
                        durationMin = next.intVal,
                    )
                    PendingAction.KIND_SKIP_TASK -> api.skipTask(
                        id = next.targetId,
                        date = next.logicalDate,
                        skipped = next.boolVal,
                    )
                    PendingAction.KIND_TOGGLE_SUBTASK -> api.toggleSubtask(
                        id = next.subtaskId,
                        date = next.logicalDate,
                        done = next.boolVal,
                    )
                    PendingAction.KIND_ADD_COUNTER -> api.addCounterEntry(
                        counterId = next.targetId,
                        amount = next.intVal ?: 0,
                        label = next.label,
                        date = next.logicalDate,
                    )
                }
            }
            if (res.isSuccess) {
                store.removePendingAction(next.id)
            } else {
                val err = res.exceptionOrNull()
                if (err is ApiException && (err.code == 400 || err.code == 404)) {
                    // Permanent error (e.g. task deleted on server) — drop so queue doesn't stall forever
                    store.removePendingAction(next.id)
                } else {
                    lastErr = err?.message ?: "Network error"
                    break
                }
            }
        }
        FlushResult(store.loadPendingActions().size, lastErr)
    }

    /**
     * Flushes pending actions first, then fetches the latest snapshot from server and overlays any
     * still-pending actions so queued ticks are never visually reverted.
     */
    fun flushAndFetchSnapshot(store: LocalStore, date: String? = null): Result<DaySnapshot> = synchronized(lock) {
        val flushRes = flush(store)
        if (!store.isConfigured) {
            return Result.failure(IllegalStateException("Not configured"))
        }
        val api = ApiClient(store.serverUrl, store.apiToken)
        val fetched = runCatching {
            val raw = api.getTodayRaw(date)
            val parsed = DayShiftJson.parseDaySnapshot(raw)
            val overlaid = PendingOutboxLogic.applyToSnapshot(parsed, store.loadPendingActions())
            if (date == null && overlaid.isToday) {
                store.saveTodaySnapshot(overlaid)
            }
            overlaid
        }
        if (fetched.isFailure && flushRes.lastError != null) {
            return Result.failure(fetched.exceptionOrNull() ?: IllegalStateException(flushRes.lastError))
        }
        fetched
    }
}
