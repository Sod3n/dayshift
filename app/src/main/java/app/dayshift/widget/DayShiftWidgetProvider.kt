package app.dayshift.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import app.dayshift.MainActivity
import app.dayshift.R
import app.dayshift.data.ApiClient
import app.dayshift.data.DayShiftJson
import app.dayshift.data.LocalStore
import app.dayshift.data.PendingAction
import app.dayshift.data.PendingOutboxLogic
import app.dayshift.data.SyncOutbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.OffsetDateTime

class DayShiftWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        renderAll(context, appWidgetManager, appWidgetIds)
        inBackground { syncFromServer(context) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_LIST_CLICK -> onListClick(context, intent)
            ACTION_DAY_PREV, ACTION_DAY_NEXT -> {
                val store = LocalStore(context)
                if (store.loadCachedToday() == null) return
                val delta = if (intent.action == ACTION_DAY_PREV) -1 else 1
                val next = (store.widgetDayOffset() + delta).coerceIn(-1, 1)
                store.setWidgetDayOffset(next)
                scheduleDayReset(context, next != 0)
                refreshWidgets(context)
                inBackground { syncFromServer(context) }
            }
            ACTION_DAY_RESET -> {
                LocalStore(context).setWidgetDayOffset(0)
                scheduleDayReset(context, false)
                refreshWidgets(context)
            }
            ACTION_REFRESH -> inBackground { syncFromServer(context) }
        }
    }

    /** A tap in the list: the day banner goes back to today, a group header (COUNTERS too)
     *  folds/unfolds, a counter button adds or opens the log, a task or subtask toggles on the
     *  shown day. */
    private fun onListClick(context: Context, intent: Intent) {
        val store = LocalStore(context)
        if (intent.getBooleanExtra(EXTRA_GO_TODAY, false)) {
            store.setWidgetDayOffset(0)
            scheduleDayReset(context, false)
            refreshWidgets(context)
            return
        }
        intent.getStringExtra(EXTRA_COUNTER_ID)?.let { counterId ->
            if (intent.getBooleanExtra(EXTRA_LOG_COUNTER, false)) {
                // The list can only send broadcasts, so open the app's log dialog from here
                context.startActivity(
                    Intent(context, MainActivity::class.java).apply {
                        action = MainActivity.ACTION_LOG_COUNTER
                        putExtra(MainActivity.EXTRA_COUNTER_ID, counterId)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                )
            } else {
                quickAddCounter(context, store, counterId, intent.getIntExtra(EXTRA_AMOUNT, 0))
            }
            return
        }
        intent.getStringExtra(EXTRA_GROUP)?.let { group ->
            if (group == GROUP_COUNTERS) {
                store.widgetCountersFolded = !store.widgetCountersFolded
                keepShownDay(context, store)
                refreshWidgets(context)
                return
            }
            val date = store.widgetDate() ?: return
            store.flipWidgetGroup(date, group)
            keepShownDay(context, store)
            refreshWidgets(context)
            return
        }
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        val subtaskId = intent.getStringExtra(EXTRA_SUBTASK_ID)
        val shown = store.loadWidgetSnapshot() ?: return
        val logicalDate = shown.logicalDate
        // Send the exact desired state + explicit logicalDate so double taps or late retries after 6am can't flip/misplace it
        val before = shown.tasks.firstOrNull { it.id == taskId }
        val wantDone = if (subtaskId != null) {
            before?.subtasks?.firstOrNull { it.id == subtaskId }?.done?.not() ?: true
        } else {
            before?.completed?.not() ?: true
        }
        // Persist synchronously to disk BEFORE returning from onReceive so screen lock / Doze can never drop it
        if (subtaskId != null) {
            store.enqueuePendingAction(
                PendingAction(
                    kind = PendingAction.KIND_TOGGLE_SUBTASK,
                    logicalDate = logicalDate,
                    targetId = taskId,
                    subtaskId = subtaskId,
                    boolVal = wantDone,
                ),
            )
            store.optimisticallyToggleSubtask(taskId, subtaskId)
        } else {
            store.enqueuePendingAction(
                PendingAction(
                    kind = PendingAction.KIND_TOGGLE_TASK,
                    logicalDate = logicalDate,
                    targetId = taskId,
                    boolVal = wantDone,
                ),
            )
            store.optimisticallyToggleTask(taskId)
        }
        keepShownDay(context, store)
        refreshWidgets(context)
        inBackground {
            syncFromServer(context)
        }
    }

    private fun quickAddCounter(context: Context, store: LocalStore, counterId: String, amount: Int) {
        if (amount == 0) return
        val shown = store.loadWidgetSnapshot() ?: return
        val logicalDate = shown.logicalDate
        store.enqueuePendingAction(
            PendingAction(
                kind = PendingAction.KIND_ADD_COUNTER,
                logicalDate = logicalDate,
                targetId = counterId,
                intVal = amount,
                label = "Quick +$amount",
            ),
        )
        store.optimisticallyAddCounterEntry(counterId, amount) ?: return
        keepShownDay(context, store)
        refreshWidgets(context)
        inBackground {
            syncFromServer(context)
        }
    }

    private fun inBackground(block: suspend () -> Unit) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                block()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_LIST_CLICK = "app.dayshift.widget.ACTION_LIST_CLICK"
        const val ACTION_REFRESH = "app.dayshift.widget.ACTION_REFRESH"
        const val ACTION_DAY_PREV = "app.dayshift.widget.ACTION_DAY_PREV"
        const val ACTION_DAY_NEXT = "app.dayshift.widget.ACTION_DAY_NEXT"
        const val ACTION_DAY_RESET = "app.dayshift.widget.ACTION_DAY_RESET"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_SUBTASK_ID = "subtask_id"
        const val EXTRA_GROUP = "group"
        const val EXTRA_GO_TODAY = "go_today"
        const val EXTRA_COUNTER_ID = "counter_id"
        const val EXTRA_AMOUNT = "amount"
        const val EXTRA_LOG_COUNTER = "log_counter"
        /** EXTRA_GROUP value of the COUNTERS header (time-of-day groups use DayPart names). */
        const val GROUP_COUNTERS = "COUNTERS"

        private const val AMBER = 0xFFFBBF24.toInt()
        private const val TEXT = 0xFFF3F5FA.toInt()
        private const val MUTED = 0xFF9BA4BC.toInt()
        private const val DIM = 0xFF4B5263.toInt()

        fun refreshWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, DayShiftWidgetProvider::class.java))
            if (ids.isEmpty()) return
            renderAll(context, mgr, ids)
            @Suppress("DEPRECATION")
            mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_task_list)
        }

        /** The shown day's date when it isn't today; null sends the tap to the server's today. */
        private fun shownOtherDate(store: LocalStore): String? =
            if (store.widgetDayOffset() != 0) store.widgetDate() else null

        /** Any tap while yesterday/tomorrow is shown restarts its countdown back to today. */
        private fun keepShownDay(context: Context, store: LocalStore) {
            val offset = store.widgetDayOffset()
            if (offset == 0) return
            store.setWidgetDayOffset(offset)
            scheduleDayReset(context, true)
        }

        private fun syncFromServer(context: Context) {
            val store = LocalStore(context)
            if (!store.isConfigured) {
                refreshWidgets(context)
                return
            }
            val res = SyncOutbox.flushAndFetchSnapshot(store, date = null)
            res.onSuccess { snap ->
                scheduleNextRollover(context, snap.nextResetAt)
                if (store.widgetDayOffset() != 0) {
                    store.widgetDate()?.let { otherDate ->
                        runCatching {
                            val api = ApiClient(store.serverUrl, store.apiToken)
                            val otherParsed = DayShiftJson.parseDaySnapshot(api.getTodayRaw(otherDate))
                            val overlaid = PendingOutboxLogic.applyToSnapshot(otherParsed, store.loadPendingActions())
                            store.saveWidgetDayRaw(DayShiftJson.toJson(overlaid))
                        }
                    }
                }
            }
            scheduleOutboxRetry(context, store.pendingCount() > 0)
            refreshWidgets(context)
        }

        /** Retries queued taps automatically if VPN/network was briefly unavailable. */
        fun scheduleOutboxRetry(context: Context, hasPending: Boolean) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, DayShiftWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val pi = PendingIntent.getBroadcast(
                context,
                9003,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            if (hasPending) {
                am.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 60_000L,
                    pi,
                )
            } else {
                am.cancel(pi)
            }
        }

        fun scheduleNextRollover(context: Context, nextResetIso: String) {
            if (nextResetIso.isBlank()) return
            val triggerMs = runCatching {
                OffsetDateTime.parse(nextResetIso).toInstant().toEpochMilli() + 5_000L
            }.getOrNull() ?: return
            if (triggerMs <= Instant.now().toEpochMilli()) return
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, DayShiftWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val pi = PendingIntent.getBroadcast(
                context,
                9001,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            am.setAndAllowWhileIdle(AlarmManager.RTC, triggerMs, pi)
        }

        /** Brings the widget back to today a while after the last tap on another day. */
        private fun scheduleDayReset(context: Context, on: Boolean) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, DayShiftWidgetProvider::class.java).apply {
                action = ACTION_DAY_RESET
            }
            val pi = PendingIntent.getBroadcast(
                context,
                9002,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            if (on) {
                am.setAndAllowWhileIdle(
                    AlarmManager.RTC,
                    System.currentTimeMillis() + LocalStore.WIDGET_DAY_RESET_MS + 1_000L,
                    pi,
                )
            } else {
                am.cancel(pi)
            }
        }

        private fun broadcast(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, DayShiftWidgetProvider::class.java).apply { this.action = action },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        private fun renderAll(context: Context, mgr: AppWidgetManager, ids: IntArray) {
            val store = LocalStore(context)
            val today = store.loadCachedToday()
            val offset = store.widgetDayOffset()
            val shownDate = store.widgetDate()
            val snapshot = store.loadWidgetSnapshot()

            for (appWidgetId in ids) {
                val rv = RemoteViews(context.packageName, R.layout.widget_dayshift)

                val pendingCount = store.pendingCount()
                if (today != null && shownDate != null) {
                    val dateLabel = DayShiftJson.formatLogicalDate(shownDate)
                    val shortDate = dateLabel.substringAfter(", ")
                    val baseTitle = when {
                        offset < 0 -> "Yesterday, $shortDate"
                        offset > 0 -> "Tomorrow, $shortDate"
                        today.isLateNight -> "$dateLabel · 🌙"
                        else -> dateLabel
                    }
                    val title = if (pendingCount > 0) "$baseTitle · ⏳$pendingCount" else baseTitle
                    rv.setTextViewText(R.id.widget_date, title)
                    rv.setTextColor(R.id.widget_date, if (offset != 0 || pendingCount > 0) AMBER else TEXT)
                    rv.setTextColor(R.id.widget_btn_prev_day, if (offset > -1) MUTED else DIM)
                    rv.setTextColor(R.id.widget_btn_next_day, if (offset < 1) MUTED else DIM)

                    if (snapshot != null) {
                        // Counters and tasks are all in the list; tasks a limit doesn't allow
                        // yet stay out of it until they are
                        val hasRows = snapshot.pinnedCounters.isNotEmpty() || snapshot.tasks.any { !it.isWaiting }
                        rv.setViewVisibility(R.id.widget_task_list, if (hasRows) View.VISIBLE else View.GONE)
                        rv.setViewVisibility(R.id.widget_empty, if (hasRows) View.GONE else View.VISIBLE)
                        if (!hasRows) {
                            rv.setTextViewText(R.id.widget_empty, "All clear — tap + Task to add")
                        }
                    } else {
                        rv.setViewVisibility(R.id.widget_task_list, View.GONE)
                        rv.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                        rv.setTextViewText(R.id.widget_empty, "Loading $dateLabel…")
                    }
                } else {
                    rv.setTextViewText(R.id.widget_date, "DayShift")
                    rv.setViewVisibility(R.id.widget_task_list, View.GONE)
                    rv.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                    rv.setTextViewText(R.id.widget_empty, "Tap to configure server & API token")
                }

                val openMain = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val openMainPi = PendingIntent.getActivity(
                    context,
                    appWidgetId * 10 + 2,
                    openMain,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                // The date opens the app; on yesterday/tomorrow it goes back to today instead
                rv.setOnClickPendingIntent(
                    R.id.widget_date,
                    if (offset != 0) broadcast(context, ACTION_DAY_RESET, appWidgetId * 10 + 7) else openMainPi,
                )
                rv.setOnClickPendingIntent(R.id.widget_empty, openMainPi)
                rv.setOnClickPendingIntent(
                    R.id.widget_btn_prev_day,
                    broadcast(context, ACTION_DAY_PREV, appWidgetId * 10 + 8),
                )
                rv.setOnClickPendingIntent(
                    R.id.widget_btn_next_day,
                    broadcast(context, ACTION_DAY_NEXT, appWidgetId * 10 + 9),
                )

                // + Log opens MainActivity directly into Quick Log dialog (for the shown day)
                val addLogIntent = Intent(context, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_ADD_LOG
                    if (offset != 0 && shownDate != null) {
                        putExtra(MainActivity.EXTRA_DATE, shownDate)
                    }
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                rv.setOnClickPendingIntent(
                    R.id.widget_btn_add_log,
                    PendingIntent.getActivity(
                        context,
                        appWidgetId * 10 + 4,
                        addLogIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )

                // + Task opens MainActivity directly into Add Task dialog
                val addTaskIntent = Intent(context, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_ADD_TASK
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                rv.setOnClickPendingIntent(
                    R.id.widget_btn_add_task,
                    PendingIntent.getActivity(
                        context,
                        appWidgetId * 10 + 3,
                        addTaskIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )

                rv.setOnClickPendingIntent(
                    R.id.widget_btn_refresh,
                    broadcast(context, ACTION_REFRESH, appWidgetId * 10 + 5),
                )

                // Bind scrollable ListView adapter
                val serviceIntent = Intent(context, DayShiftWidgetService::class.java).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
                }
                @Suppress("DEPRECATION")
                rv.setRemoteAdapter(R.id.widget_task_list, serviceIntent)
                rv.setEmptyView(R.id.widget_task_list, R.id.widget_empty)

                // Explicit Intent + FLAG_MUTABLE required on Android 14+ for collection item fillInIntent
                val listTemplate = Intent(context, DayShiftWidgetProvider::class.java).apply {
                    action = ACTION_LIST_CLICK
                }
                rv.setPendingIntentTemplate(
                    R.id.widget_task_list,
                    PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 10 + 6,
                        listTemplate,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    ),
                )

                mgr.updateAppWidget(appWidgetId, rv)
            }
        }
    }
}
