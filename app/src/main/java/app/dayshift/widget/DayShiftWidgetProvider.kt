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
import app.dayshift.data.CounterItem
import app.dayshift.data.DayShiftJson
import app.dayshift.data.LocalStore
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
            ACTION_QUICK_COUNTER -> {
                val counterId = intent.getStringExtra(EXTRA_COUNTER_ID) ?: return
                val amount = intent.getIntExtra(EXTRA_AMOUNT, 0)
                if (amount == 0) return
                val store = LocalStore(context)
                val date = shownOtherDate(store)
                store.optimisticallyAddCounterEntry(counterId, amount) ?: return
                keepShownDay(context, store)
                refreshWidgets(context)
                inBackground {
                    if (store.isConfigured) {
                        val api = ApiClient(store.serverUrl, store.apiToken)
                        runCatching { api.addCounterEntry(counterId, amount, "Quick +$amount", date = date) }
                        syncFromServer(context)
                    }
                }
            }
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

    /** A tap in the task list: the day banner goes back to today, a group header folds/unfolds,
     *  a task or subtask toggles on the shown day. */
    private fun onListClick(context: Context, intent: Intent) {
        val store = LocalStore(context)
        if (intent.getBooleanExtra(EXTRA_GO_TODAY, false)) {
            store.setWidgetDayOffset(0)
            scheduleDayReset(context, false)
            refreshWidgets(context)
            return
        }
        intent.getStringExtra(EXTRA_GROUP)?.let { group ->
            val date = store.widgetDate() ?: return
            store.flipWidgetGroup(date, group)
            keepShownDay(context, store)
            refreshWidgets(context)
            return
        }
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        val subtaskId = intent.getStringExtra(EXTRA_SUBTASK_ID)
        val shown = store.loadWidgetSnapshot() ?: return
        val date = shownOtherDate(store)
        // Send the state we want (not a blind toggle) so double taps can't flip it back
        val before = shown.tasks.firstOrNull { it.id == taskId }
        val wantDone = if (subtaskId != null) {
            before?.subtasks?.firstOrNull { it.id == subtaskId }?.done?.not()
        } else {
            before?.completed?.not()
        }
        if (subtaskId != null) {
            store.optimisticallyToggleSubtask(taskId, subtaskId)
        } else {
            store.optimisticallyToggleTask(taskId)
        }
        keepShownDay(context, store)
        refreshWidgets(context)
        inBackground {
            if (store.isConfigured) {
                val api = ApiClient(store.serverUrl, store.apiToken)
                runCatching {
                    if (subtaskId != null) api.toggleSubtask(subtaskId, date = date, done = wantDone)
                    else api.toggleTask(taskId, date = date, completed = wantDone)
                }
                syncFromServer(context)
            }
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
        const val ACTION_QUICK_COUNTER = "app.dayshift.widget.ACTION_QUICK_COUNTER"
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

        private const val MAX_WIDGET_COUNTERS = 4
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
            runCatching {
                val api = ApiClient(store.serverUrl, store.apiToken)
                val raw = api.getTodayRaw()
                store.saveTodayRaw(raw)
                val snap = DayShiftJson.parseDaySnapshot(raw)
                scheduleNextRollover(context, snap.nextResetAt)
                if (store.widgetDayOffset() != 0) {
                    store.widgetDate()?.let { store.saveWidgetDayRaw(api.getTodayRaw(it)) }
                }
            }
            refreshWidgets(context)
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

        private fun counterRow(context: Context, appWidgetId: Int, index: Int, counter: CounterItem): RemoteViews {
            val row = RemoteViews(context.packageName, R.layout.widget_counter_row)
            val summary = if (counter.hasTarget) {
                "${counter.name}: ${counter.total}/${counter.target}${counter.unitSuffix} · ${counter.statusLabel()}"
            } else {
                "${counter.name}: ${counter.total}${counter.unitSuffix}"
            }
            row.setTextViewText(R.id.counter_text, summary)
            if (counter.hasTarget) {
                row.setViewVisibility(R.id.counter_progress, View.VISIBLE)
                row.setProgressBar(R.id.counter_progress, 100, (counter.progressFraction() * 100).toInt(), false)
            } else {
                row.setViewVisibility(R.id.counter_progress, View.GONE)
            }

            // Request codes must differ per counter, or every row's button would share the
            // last counter's extras (FLAG_UPDATE_CURRENT). The actions differ from the
            // widget's other PendingIntents, so these codes can't collide with them.
            val requestCode = appWidgetId * 100 + index
            val quickAmt = counter.quickAdds.firstOrNull() ?: 1
            row.setTextViewText(R.id.counter_btn_quick, if (quickAmt > 0) "+$quickAmt" else "$quickAmt")
            val quickIntent = Intent(context, DayShiftWidgetProvider::class.java).apply {
                action = ACTION_QUICK_COUNTER
                putExtra(EXTRA_COUNTER_ID, counter.id)
                putExtra(EXTRA_AMOUNT, quickAmt)
            }
            row.setOnClickPendingIntent(
                R.id.counter_btn_quick,
                PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    quickIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            val logIntent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_LOG_COUNTER
                putExtra(MainActivity.EXTRA_COUNTER_ID, counter.id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            row.setOnClickPendingIntent(
                R.id.counter_btn_log,
                PendingIntent.getActivity(
                    context,
                    requestCode,
                    logIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            return row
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

                if (today != null && shownDate != null) {
                    val dateLabel = DayShiftJson.formatLogicalDate(shownDate)
                    val shortDate = dateLabel.substringAfter(", ")
                    val title = when {
                        offset < 0 -> "Yesterday, $shortDate"
                        offset > 0 -> "Tomorrow, $shortDate"
                        today.isLateNight -> "$dateLabel · 🌙"
                        else -> dateLabel
                    }
                    rv.setTextViewText(R.id.widget_date, title)
                    rv.setTextColor(R.id.widget_date, if (offset != 0) AMBER else TEXT)
                    rv.setTextColor(R.id.widget_btn_prev_day, if (offset > -1) MUTED else DIM)
                    rv.setTextColor(R.id.widget_btn_next_day, if (offset < 1) MUTED else DIM)

                    rv.removeAllViews(R.id.widget_counters)
                    if (snapshot != null) {
                        // Every pinned counter gets its own row with quick-add and log buttons
                        val pinned = snapshot.pinnedCounters.take(MAX_WIDGET_COUNTERS)
                        pinned.forEachIndexed { index, counter ->
                            rv.addView(R.id.widget_counters, counterRow(context, appWidgetId, index, counter))
                        }
                        rv.setViewVisibility(R.id.widget_counters, if (pinned.isEmpty()) View.GONE else View.VISIBLE)

                        // Tasks a limit doesn't allow yet stay out of the widget until they are
                        val hasTasks = snapshot.tasks.any { !it.isWaiting }
                        rv.setViewVisibility(R.id.widget_task_list, if (hasTasks) View.VISIBLE else View.GONE)
                        rv.setViewVisibility(R.id.widget_empty, if (hasTasks) View.GONE else View.VISIBLE)
                        if (!hasTasks) {
                            rv.setTextViewText(R.id.widget_empty, "All clear — tap + Task to add")
                        }
                    } else {
                        rv.setViewVisibility(R.id.widget_counters, View.GONE)
                        rv.setViewVisibility(R.id.widget_task_list, View.GONE)
                        rv.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                        rv.setTextViewText(R.id.widget_empty, "Loading $dateLabel…")
                    }
                } else {
                    rv.setTextViewText(R.id.widget_date, "DayShift")
                    rv.removeAllViews(R.id.widget_counters)
                    rv.setViewVisibility(R.id.widget_counters, View.GONE)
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
