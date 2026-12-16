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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.OffsetDateTime

class DayShiftWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        renderAll(context, appWidgetManager, appWidgetIds)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                syncFromServer(context)
            } finally {
                pending.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE_TASK -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
                val subtaskId = intent.getStringExtra(EXTRA_SUBTASK_ID)
                val store = LocalStore(context)
                // Send the state we want (not a blind toggle) so double taps can't flip it back
                val before = store.loadCachedToday()?.tasks?.firstOrNull { it.id == taskId }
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
                refreshWidgets(context)
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        if (store.isConfigured) {
                            val api = ApiClient(store.serverUrl, store.apiToken)
                            runCatching {
                                if (subtaskId != null) api.toggleSubtask(subtaskId, done = wantDone)
                                else api.toggleTask(taskId, completed = wantDone)
                            }
                            syncFromServer(context)
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_QUICK_COUNTER -> {
                val counterId = intent.getStringExtra(EXTRA_COUNTER_ID) ?: return
                val amount = intent.getIntExtra(EXTRA_AMOUNT, 0)
                if (amount == 0) return
                val store = LocalStore(context)
                store.optimisticallyAddCounterEntry(counterId, amount)
                refreshWidgets(context)
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        if (store.isConfigured) {
                            val api = ApiClient(store.serverUrl, store.apiToken)
                            runCatching { api.addCounterEntry(counterId, amount, "Quick +$amount") }
                            syncFromServer(context)
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_REFRESH -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        syncFromServer(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_TASK = "app.dayshift.widget.ACTION_TOGGLE_TASK"
        const val ACTION_QUICK_COUNTER = "app.dayshift.widget.ACTION_QUICK_COUNTER"
        const val ACTION_REFRESH = "app.dayshift.widget.ACTION_REFRESH"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_SUBTASK_ID = "subtask_id"
        const val EXTRA_COUNTER_ID = "counter_id"
        const val EXTRA_AMOUNT = "amount"

        fun refreshWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, DayShiftWidgetProvider::class.java))
            if (ids.isEmpty()) return
            renderAll(context, mgr, ids)
            @Suppress("DEPRECATION")
            mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_task_list)
        }

        private fun syncFromServer(context: Context) {
            val store = LocalStore(context)
            if (!store.isConfigured) {
                refreshWidgets(context)
                return
            }
            runCatching {
                val raw = ApiClient(store.serverUrl, store.apiToken).getTodayRaw()
                store.saveTodayRaw(raw)
                val snap = DayShiftJson.parseDaySnapshot(raw)
                scheduleNextRollover(context, snap.nextResetAt)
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

        private fun renderAll(context: Context, mgr: AppWidgetManager, ids: IntArray) {
            val store = LocalStore(context)
            val snapshot = store.loadCachedToday()

            for (appWidgetId in ids) {
                val rv = RemoteViews(context.packageName, R.layout.widget_dayshift)

                if (snapshot != null) {
                    val dateLabel = DayShiftJson.formatLogicalDate(snapshot.logicalDate)
                    val title = if (snapshot.isLateNight) "$dateLabel · 🌙" else dateLabel
                    rv.setTextViewText(R.id.widget_date, title)

                    val pinned = snapshot.pinnedCounters
                    val primary = pinned.firstOrNull()
                    if (primary != null) {
                        rv.setViewVisibility(R.id.widget_counter_row, View.VISIBLE)
                        val summaryText = if (primary.hasTarget) {
                            "${primary.name}: ${primary.total}/${primary.target}${primary.unitSuffix} · ${primary.statusLabel()}"
                        } else {
                            "${primary.name}: ${primary.total}${primary.unitSuffix}"
                        }
                        rv.setTextViewText(R.id.widget_counter_text, summaryText)

                        if (primary.hasTarget) {
                            rv.setViewVisibility(R.id.widget_counter_progress, View.VISIBLE)
                            rv.setProgressBar(
                                R.id.widget_counter_progress,
                                100,
                                (primary.progressFraction() * 100).toInt(),
                                false,
                            )
                        } else {
                            rv.setViewVisibility(R.id.widget_counter_progress, View.GONE)
                        }

                        val quickAmt = primary.quickAdds.firstOrNull() ?: 1
                        rv.setTextViewText(
                            R.id.widget_btn_quick_counter,
                            if (quickAmt > 0) "+$quickAmt" else "$quickAmt",
                        )
                        val quickIntent = Intent(context, DayShiftWidgetProvider::class.java).apply {
                            action = ACTION_QUICK_COUNTER
                            putExtra(EXTRA_COUNTER_ID, primary.id)
                            putExtra(EXTRA_AMOUNT, quickAmt)
                        }
                        rv.setOnClickPendingIntent(
                            R.id.widget_btn_quick_counter,
                            PendingIntent.getBroadcast(
                                context,
                                appWidgetId * 10 + 1,
                                quickIntent,
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                            ),
                        )

                        val logIntent = Intent(context, MainActivity::class.java).apply {
                            action = MainActivity.ACTION_LOG_COUNTER
                            putExtra(MainActivity.EXTRA_COUNTER_ID, primary.id)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        rv.setOnClickPendingIntent(
                            R.id.widget_btn_log_counter,
                            PendingIntent.getActivity(
                                context,
                                appWidgetId * 10 + 4,
                                logIntent,
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                            ),
                        )

                        val extras = pinned.drop(1)
                        if (extras.isNotEmpty()) {
                            val extraLine = extras.joinToString("  ·  ") { c ->
                                if (c.hasTarget) "${c.name} ${c.total}/${c.target}${c.unitSuffix}"
                                else "${c.name} ${c.total}${c.unitSuffix}"
                            }
                            rv.setTextViewText(R.id.widget_extra_counters, extraLine)
                            rv.setViewVisibility(R.id.widget_extra_counters, View.VISIBLE)
                        } else {
                            rv.setViewVisibility(R.id.widget_extra_counters, View.GONE)
                        }
                    } else {
                        rv.setViewVisibility(R.id.widget_counter_row, View.GONE)
                        rv.setViewVisibility(R.id.widget_counter_progress, View.GONE)
                        rv.setViewVisibility(R.id.widget_extra_counters, View.GONE)
                    }

                    val hasTasks = snapshot.tasks.isNotEmpty()
                    rv.setViewVisibility(R.id.widget_task_list, if (hasTasks) View.VISIBLE else View.GONE)
                    rv.setViewVisibility(R.id.widget_empty, if (hasTasks) View.GONE else View.VISIBLE)
                    if (!hasTasks) {
                        rv.setTextViewText(R.id.widget_empty, "All clear — tap + Task to add")
                    }
                } else {
                    rv.setTextViewText(R.id.widget_date, "DayShift")
                    rv.setViewVisibility(R.id.widget_counter_row, View.GONE)
                    rv.setViewVisibility(R.id.widget_counter_progress, View.GONE)
                    rv.setViewVisibility(R.id.widget_extra_counters, View.GONE)
                    rv.setViewVisibility(R.id.widget_task_list, View.GONE)
                    rv.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                    rv.setTextViewText(R.id.widget_empty, "Tap to configure server & API token")
                }

                // Header date opens main app
                val openMain = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val openMainPi = PendingIntent.getActivity(
                    context,
                    appWidgetId * 10 + 2,
                    openMain,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                rv.setOnClickPendingIntent(R.id.widget_date, openMainPi)
                rv.setOnClickPendingIntent(R.id.widget_empty, openMainPi)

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

                // Refresh button
                val refreshIntent = Intent(context, DayShiftWidgetProvider::class.java).apply {
                    action = ACTION_REFRESH
                }
                rv.setOnClickPendingIntent(
                    R.id.widget_btn_refresh,
                    PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 10 + 5,
                        refreshIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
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
                val toggleTemplate = Intent(context, DayShiftWidgetProvider::class.java).apply {
                    action = ACTION_TOGGLE_TASK
                }
                rv.setPendingIntentTemplate(
                    R.id.widget_task_list,
                    PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 10 + 6,
                        toggleTemplate,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    ),
                )

                mgr.updateAppWidget(appWidgetId, rv)
            }
        }
    }
}
