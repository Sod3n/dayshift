package app.dayshift.widget

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import app.dayshift.R
import app.dayshift.data.CounterItem
import app.dayshift.data.DayShiftJson
import app.dayshift.data.LocalStore
import app.dayshift.data.Subtask
import app.dayshift.data.TaskGroup
import app.dayshift.data.TaskItem
import app.dayshift.data.foldedCountersSummary
import app.dayshift.data.formatCompactCount
import app.dayshift.data.groupTasks

class DayShiftWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        DayShiftTaskListFactory(applicationContext)
}

/** One widget list row: a time-of-day header, a task, a subtask, or a 2-column counter pair. */
private sealed interface WidgetRow {
    /** Says which day the list is for when it isn't today; tap goes back to today. */
    data class DayBanner(val label: String) : WidgetRow
    /** Pinned counters fold into this compact header + wrapping summary until opened. */
    data class CountersHeader(val summary: String, val loggedCount: Int, val totalCount: Int, val folded: Boolean) : WidgetRow
    /** Two pinned counters rendered side by side in a compact 2-column grid. */
    data class CounterPair(val left: CounterItem, val right: CounterItem?) : WidgetRow
    data class Header(val group: TaskGroup, val collapsed: Boolean) : WidgetRow
    data class Task(val task: TaskItem, val doneTime: String?) : WidgetRow
    data class Sub(val task: TaskItem, val subtask: Subtask) : WidgetRow
}

private class DayShiftTaskListFactory(
    private val context: Context,
) : RemoteViewsService.RemoteViewsFactory {

    private var rows: List<WidgetRow> = emptyList()

    override fun onCreate() {
        reload()
    }

    override fun onDataSetChanged() {
        reload()
    }

    private fun reload() {
        val store = LocalStore(context)
        val snapshot = store.loadWidgetSnapshot()
        if (snapshot == null) {
            rows = emptyList()
            return
        }
        val offset = store.widgetDayOffset()
        // The list redraws reliably even where a launcher is slow to redraw the header, so the
        // shown day is repeated here: ticks never land on yesterday/tomorrow unnoticed
        val banner = if (offset == 0) emptyList() else listOf<WidgetRow>(
            WidgetRow.DayBanner(
                "${if (offset < 0) "Yesterday" else "Tomorrow"} · " +
                    DayShiftJson.formatLogicalDate(snapshot.logicalDate) + " — tap for today"
            )
        )
        val counters = snapshot.pinnedCounters
        val countersFolded = store.widgetCountersFolded
        val counterRows: List<WidgetRow> = if (counters.isEmpty()) emptyList() else {
            val header = WidgetRow.CountersHeader(
                summary = foldedCountersSummary(counters),
                loggedCount = counters.count { it.total > 0 },
                totalCount = counters.size,
                folded = countersFolded,
            )
            val pairs = if (countersFolded) {
                emptyList()
            } else {
                counters.chunked(2).map { chunk -> WidgetRow.CounterPair(chunk[0], chunk.getOrNull(1)) }
            }
            listOf<WidgetRow>(header) + pairs
        }
        val flipped = store.widgetFlippedGroups()
        // Tasks a limit doesn't allow yet are left out until they are; a group with nothing
        // left to do is folded (a tap on its header flips that for the day)
        val groups = groupTasks(snapshot.tasks.filter { !it.isWaiting })
        rows = banner + counterRows + groups.flatMap { group ->
            val collapsed = group.allDone != ("${snapshot.logicalDate}|${group.part.name}" in flipped)
            val header = listOf<WidgetRow>(WidgetRow.Header(group, collapsed))
            if (collapsed) {
                header
            } else {
                header + group.tasks.flatMap { t ->
                    val doneTime = if (t.completed) {
                        DayShiftJson.tickTimeOnDay(t.completedAt, snapshot.logicalDate, snapshot.settings)
                    } else {
                        null
                    }
                    listOf(WidgetRow.Task(t, doneTime)) +
                        if (t.completed || t.skipped) emptyList() else t.subtasks.map { WidgetRow.Sub(t, it) }
                }
            }
        }
    }

    override fun onDestroy() {
        rows = emptyList()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews = when (val row = rows.getOrNull(position)) {
        is WidgetRow.Header -> headerView(row)
        is WidgetRow.DayBanner -> bannerView(row)
        is WidgetRow.CountersHeader -> countersHeaderView(row)
        is WidgetRow.CounterPair -> counterPairView(row.left, row.right)
        is WidgetRow.Task -> itemView(row.task, null, row.doneTime)
        is WidgetRow.Sub -> itemView(row.task, row.subtask, null)
        null -> RemoteViews(context.packageName, R.layout.widget_task_item)
    }

    private fun bannerView(row: WidgetRow.DayBanner): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_group_header)
        rv.setTextViewText(R.id.widget_group_label, row.label.uppercase())
        rv.setTextColor(R.id.widget_group_label, 0xFFFBBF24.toInt())
        rv.setTextViewText(R.id.widget_group_count, "")
        rv.setOnClickFillInIntent(
            R.id.widget_group_row,
            Intent().putExtra(DayShiftWidgetProvider.EXTRA_GO_TODAY, true),
        )
        return rv
    }

    private fun countersHeaderView(row: WidgetRow.CountersHeader): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_counters_header)
        rv.setTextViewText(
            R.id.widget_counters_label,
            if (row.folded) "▸ COUNTERS" else "▾ COUNTERS",
        )
        rv.setTextViewText(R.id.widget_counters_count, "${row.loggedCount}/${row.totalCount}")
        rv.setTextColor(
            R.id.widget_counters_count,
            if (row.loggedCount == row.totalCount) 0xFF34D399.toInt() else 0xFF818CF8.toInt(),
        )
        if (row.folded) {
            rv.setViewVisibility(R.id.widget_counters_summary, View.VISIBLE)
            rv.setTextViewText(R.id.widget_counters_summary, row.summary)
        } else {
            rv.setViewVisibility(R.id.widget_counters_summary, View.GONE)
        }
        rv.setOnClickFillInIntent(
            R.id.widget_counters_header_row,
            Intent().putExtra(DayShiftWidgetProvider.EXTRA_GROUP, DayShiftWidgetProvider.GROUP_COUNTERS),
        )
        return rv
    }

    private fun counterPairView(left: CounterItem, right: CounterItem?): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_counter_pair)
        bindCounterTile(
            rv = rv,
            counter = left,
            cardId = R.id.counter_left_card,
            bodyId = R.id.counter_left_body,
            nameId = R.id.counter_left_name,
            valueId = R.id.counter_left_value,
            quickId = R.id.counter_left_quick,
            progressId = R.id.counter_left_progress,
        )
        if (right != null) {
            rv.setViewVisibility(R.id.counter_right_card, View.VISIBLE)
            bindCounterTile(
                rv = rv,
                counter = right,
                cardId = R.id.counter_right_card,
                bodyId = R.id.counter_right_body,
                nameId = R.id.counter_right_name,
                valueId = R.id.counter_right_value,
                quickId = R.id.counter_right_quick,
                progressId = R.id.counter_right_progress,
            )
        } else {
            rv.setViewVisibility(R.id.counter_right_card, View.INVISIBLE)
        }
        return rv
    }

    private fun bindCounterTile(
        rv: RemoteViews,
        counter: CounterItem,
        cardId: Int,
        bodyId: Int,
        nameId: Int,
        valueId: Int,
        quickId: Int,
        progressId: Int,
    ) {
        rv.setViewVisibility(cardId, View.VISIBLE)
        rv.setTextViewText(nameId, counter.shortName)
        rv.setTextViewText(valueId, counter.compactWidgetValue())
        val valueColor = when {
            counter.hasTarget && counter.isMaxLimit && counter.remaining < 0 -> 0xFFF87171.toInt()
            counter.hasTarget && !counter.isMaxLimit && counter.remaining <= 0 -> 0xFF34D399.toInt()
            counter.total > 0 -> 0xFFF3F5FA.toInt()
            else -> 0xFFC7CCDA.toInt()
        }
        rv.setTextColor(valueId, valueColor)
        if (counter.hasTarget) {
            rv.setViewVisibility(progressId, View.VISIBLE)
            rv.setProgressBar(progressId, 100, (counter.progressFraction() * 100).toInt(), false)
        } else {
            rv.setViewVisibility(progressId, View.GONE)
        }
        val quickAmt = counter.quickAdds.firstOrNull() ?: 1
        val quickLabel = (if (quickAmt > 0) "+" else "") + formatCompactCount(quickAmt)
        rv.setTextViewText(quickId, quickLabel)
        rv.setOnClickFillInIntent(
            quickId,
            Intent()
                .putExtra(DayShiftWidgetProvider.EXTRA_COUNTER_ID, counter.id)
                .putExtra(DayShiftWidgetProvider.EXTRA_AMOUNT, quickAmt),
        )
        rv.setOnClickFillInIntent(
            bodyId,
            Intent()
                .putExtra(DayShiftWidgetProvider.EXTRA_COUNTER_ID, counter.id)
                .putExtra(DayShiftWidgetProvider.EXTRA_LOG_COUNTER, true),
        )
    }

    private fun headerView(row: WidgetRow.Header): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_group_header)
        val g = row.group
        rv.setTextViewText(
            R.id.widget_group_label,
            "${if (row.collapsed) "▸" else "▾"} ${g.part.label.uppercase()}",
        )
        rv.setTextColor(R.id.widget_group_label, 0xFF9BA4BC.toInt())
        rv.setTextViewText(R.id.widget_group_count, "${g.doneCount}/${g.activeCount}${if (g.allDone) " ✓" else ""}")
        rv.setTextColor(R.id.widget_group_count, if (g.allDone) 0xFF34D399.toInt() else 0xFF818CF8.toInt())
        rv.setOnClickFillInIntent(
            R.id.widget_group_row,
            Intent().putExtra(DayShiftWidgetProvider.EXTRA_GROUP, g.part.name),
        )
        return rv
    }

    private fun itemView(task: TaskItem, sub: Subtask?, doneTime: String?): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_task_item)
        val density = context.resources.displayMetrics.density
        val done = sub?.done ?: task.completed
        val skipped = sub == null && task.skipped
        val muted = done || skipped

        rv.setImageViewResource(
            R.id.widget_item_check,
            if (done) R.drawable.ic_check_on else R.drawable.ic_check_off,
        )
        rv.setTextViewText(R.id.widget_item_title, sub?.title ?: task.title)
        rv.setTextColor(
            R.id.widget_item_title,
            if (muted) 0xFF6B7280.toInt() else if (sub != null) 0xFFC7CCDA.toInt() else 0xFFF3F5FA.toInt(),
        )
        rv.setFloat(R.id.widget_item_title, "setTextSize", if (sub != null) 12f else 13f)
        rv.setInt(
            R.id.widget_item_title,
            "setPaintFlags",
            if (muted) (Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG) else Paint.ANTI_ALIAS_FLAG,
        )
        val indent = if (sub != null) (27 * density).toInt() else 0
        val vPad = ((if (sub != null) 5 else 7) * density).toInt()
        rv.setViewPadding(R.id.widget_item_row, indent, vPad, 0, vPad)

        val badge = when {
            sub != null -> ""
            skipped -> "✕"
            task.completed && task.durationMin > 0 -> DayShiftJson.formatDuration(task.durationMin)
            task.completed && doneTime != null -> doneTime
            task.subtasks.isNotEmpty() && !task.completed -> "${task.subtasksDone}/${task.subtasks.size}"
            task.isRecurring && task.streak >= 2 -> "🔥${task.streak}"
            task.isRecurring -> "↻"
            else -> ""
        }
        rv.setTextViewText(R.id.widget_item_badge, badge)

        val fillIn = Intent().apply {
            putExtra(DayShiftWidgetProvider.EXTRA_TASK_ID, task.id)
            if (sub != null) putExtra(DayShiftWidgetProvider.EXTRA_SUBTASK_ID, sub.id)
        }
        rv.setOnClickFillInIntent(R.id.widget_item_row, fillIn)
        return rv
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 4

    override fun getItemId(position: Int): Long = when (val row = rows.getOrNull(position)) {
        is WidgetRow.Header -> "group_${row.group.part.name}".hashCode().toLong()
        is WidgetRow.DayBanner -> "day_banner".hashCode().toLong()
        is WidgetRow.CountersHeader -> "counters_header".hashCode().toLong()
        is WidgetRow.CounterPair -> "counter_pair_${row.left.id}_${row.right?.id ?: ""}".hashCode().toLong()
        is WidgetRow.Task -> row.task.id.hashCode().toLong()
        is WidgetRow.Sub -> row.subtask.id.hashCode().toLong()
        null -> position.toLong()
    }

    override fun hasStableIds(): Boolean = true
}
