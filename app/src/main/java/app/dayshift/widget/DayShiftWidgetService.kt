package app.dayshift.widget

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import app.dayshift.R
import app.dayshift.data.LocalStore
import app.dayshift.data.TaskItem

class DayShiftWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        DayShiftTaskListFactory(applicationContext)
}

private class DayShiftTaskListFactory(
    private val context: Context,
) : RemoteViewsService.RemoteViewsFactory {

    private var items: List<TaskItem> = emptyList()

    override fun onCreate() {
        reload()
    }

    override fun onDataSetChanged() {
        reload()
    }

    private fun reload() {
        val snapshot = LocalStore(context).loadCachedToday()
        val tasks = snapshot?.tasks.orEmpty()
        // Show incomplete tasks first (Before sleep prioritized cleanly), completed items at bottom
        items = tasks.sortedWith(
            compareBy<TaskItem>(
                { it.completed },
                { if (it.isBeforeSleep) 0 else 1 },
                { !it.isRecurring },
                { it.sortOrder },
            )
        )
    }

    override fun onDestroy() {
        items = emptyList()
    }

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_task_item)
        val item = items.getOrNull(position) ?: return rv

        rv.setImageViewResource(
            R.id.widget_item_check,
            if (item.completed) R.drawable.ic_check_on else R.drawable.ic_check_off,
        )
        rv.setTextViewText(R.id.widget_item_title, item.title)
        rv.setTextColor(
            R.id.widget_item_title,
            if (item.completed) 0xFF6B7280.toInt() else 0xFFF3F5FA.toInt(),
        )
        rv.setInt(
            R.id.widget_item_title,
            "setPaintFlags",
            if (item.completed) (Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG) else Paint.ANTI_ALIAS_FLAG,
        )

        val badge = buildString {
            if (item.isBeforeSleep) append("🌙")
            if (item.isRecurring) {
                if (isNotEmpty()) append(" ")
                append("↻")
            }
        }
        rv.setTextViewText(R.id.widget_item_badge, badge)

        val fillIn = Intent().apply {
            putExtra(DayShiftWidgetProvider.EXTRA_TASK_ID, item.id)
        }
        rv.setOnClickFillInIntent(R.id.widget_item_row, fillIn)
        return rv
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = items.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()

    override fun hasStableIds(): Boolean = true
}
