package app.dayshift.widget

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import app.dayshift.R
import app.dayshift.data.DayShiftJson
import app.dayshift.data.LocalStore
import app.dayshift.data.Subtask
import app.dayshift.data.TaskGroup
import app.dayshift.data.TaskItem
import app.dayshift.data.groupTasks

class DayShiftWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        DayShiftTaskListFactory(applicationContext)
}

/** One widget list row: a time-of-day header, a task, or one of its subtasks (indented) below it. */
private sealed interface WidgetRow {
    /** Says which day the list is for when it isn't today; tap goes back to today. */
    data class DayBanner(val label: String) : WidgetRow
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
        val flipped = store.widgetFlippedGroups()
        // Tasks a limit doesn't allow yet are left out until they are; a group with nothing
        // left to do is folded (a tap on its header flips that for the day)
        val groups = groupTasks(snapshot.tasks.filter { !it.isWaiting })
        rows = banner + groups.flatMap { group ->
            val collapsed = group.allDone != ("${snapshot.logicalDate}|${group.part.name}" in flipped)
            val header = listOf<WidgetRow>(WidgetRow.Header(group, collapsed))
            if (collapsed) {
                header
            } else {
                header + group.tasks.flatMap { t ->
                    val doneTime = if (t.completed) {
                        DayShiftJson.doneTimeOnDay(t.completedAt, snapshot.logicalDate, snapshot.settings)
                    } else {
                        null
                    }
                    listOf(WidgetRow.Task(t, doneTime)) +
                        if (t.completed) emptyList() else t.subtasks.map { WidgetRow.Sub(t, it) }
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

        rv.setImageViewResource(
            R.id.widget_item_check,
            if (done) R.drawable.ic_check_on else R.drawable.ic_check_off,
        )
        rv.setTextViewText(R.id.widget_item_title, sub?.title ?: task.title)
        rv.setTextColor(
            R.id.widget_item_title,
            if (done) 0xFF6B7280.toInt() else if (sub != null) 0xFFC7CCDA.toInt() else 0xFFF3F5FA.toInt(),
        )
        rv.setFloat(R.id.widget_item_title, "setTextSize", if (sub != null) 12f else 13f)
        rv.setInt(
            R.id.widget_item_title,
            "setPaintFlags",
            if (done) (Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG) else Paint.ANTI_ALIAS_FLAG,
        )
        val indent = if (sub != null) (27 * density).toInt() else 0
        val vPad = ((if (sub != null) 5 else 7) * density).toInt()
        rv.setViewPadding(R.id.widget_item_row, indent, vPad, 0, vPad)

        val badge = when {
            sub != null -> ""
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

    override fun getViewTypeCount(): Int = 2

    override fun getItemId(position: Int): Long = when (val row = rows.getOrNull(position)) {
        is WidgetRow.Header -> "group_${row.group.part.name}".hashCode().toLong()
        is WidgetRow.DayBanner -> "day_banner".hashCode().toLong()
        is WidgetRow.Task -> row.task.id.hashCode().toLong()
        is WidgetRow.Sub -> row.subtask.id.hashCode().toLong()
        null -> position.toLong()
    }

    override fun hasStableIds(): Boolean = true
}
