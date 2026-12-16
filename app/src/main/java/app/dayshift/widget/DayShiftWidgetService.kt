package app.dayshift.widget

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import app.dayshift.R
import app.dayshift.data.LocalStore
import app.dayshift.data.Subtask
import app.dayshift.data.TaskItem

class DayShiftWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        DayShiftTaskListFactory(applicationContext)
}

/** One widget row: a task, or one of its subtasks (indented) right below it. */
private data class WidgetRow(val task: TaskItem, val subtask: Subtask? = null)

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
        val snapshot = LocalStore(context).loadCachedToday()
        val tasks = snapshot?.tasks.orEmpty()
        // Open tasks first (with their subtasks underneath), completed tasks folded at the bottom
        val sorted = tasks.sortedWith(
            compareBy<TaskItem>(
                { it.completed },
                { -it.priority },
                { !it.isRecurring },
                { it.sortOrder },
            )
        )
        rows = sorted.flatMap { t ->
            listOf(WidgetRow(t)) + if (t.completed) emptyList() else t.subtasks.map { WidgetRow(t, it) }
        }
    }

    override fun onDestroy() {
        rows = emptyList()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_task_item)
        val row = rows.getOrNull(position) ?: return rv
        val density = context.resources.displayMetrics.density
        val sub = row.subtask
        val done = sub?.done ?: row.task.completed

        rv.setImageViewResource(
            R.id.widget_item_check,
            if (done) R.drawable.ic_check_on else R.drawable.ic_check_off,
        )
        rv.setTextViewText(R.id.widget_item_title, sub?.title ?: row.task.title)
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
            row.task.subtasks.isNotEmpty() && !row.task.completed -> "${row.task.subtasksDone}/${row.task.subtasks.size}"
            row.task.isRecurring && row.task.streak >= 2 -> "🔥${row.task.streak}"
            row.task.isRecurring -> "↻"
            else -> ""
        }
        rv.setTextViewText(R.id.widget_item_badge, badge)

        val fillIn = Intent().apply {
            putExtra(DayShiftWidgetProvider.EXTRA_TASK_ID, row.task.id)
            if (sub != null) putExtra(DayShiftWidgetProvider.EXTRA_SUBTASK_ID, sub.id)
        }
        rv.setOnClickFillInIntent(R.id.widget_item_row, fillIn)
        return rv
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long {
        val row = rows.getOrNull(position) ?: return position.toLong()
        return (row.subtask?.id ?: row.task.id).hashCode().toLong()
    }

    override fun hasStableIds(): Boolean = true
}
