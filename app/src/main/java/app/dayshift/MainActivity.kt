package app.dayshift

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.dayshift.ui.DayShiftRoot
import app.dayshift.ui.MainViewModel
import app.dayshift.ui.QuickAction

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var pendingQuickAction by mutableStateOf<QuickAction?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        consumeIntent(intent)
        setContent {
            DayShiftRoot(
                vm = vm,
                initialQuickAction = pendingQuickAction,
                onQuickActionConsumed = { pendingQuickAction = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (vm.isConfigured) {
            vm.refresh()
        }
    }

    private fun consumeIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_ADD_TASK -> pendingQuickAction = QuickAction.AddTask
            ACTION_ADD_LOG -> {
                val date = intent.getStringExtra(EXTRA_DATE)
                pendingQuickAction = QuickAction.AddLog(date)
            }
            ACTION_LOG_COUNTER -> {
                val cid = intent.getStringExtra(EXTRA_COUNTER_ID)
                pendingQuickAction = QuickAction.LogCounter(cid)
            }
        }
    }

    companion object {
        const val ACTION_ADD_TASK = "app.dayshift.ACTION_ADD_TASK"
        const val ACTION_ADD_LOG = "app.dayshift.ACTION_ADD_LOG"
        const val ACTION_LOG_COUNTER = "app.dayshift.ACTION_LOG_COUNTER"
        const val EXTRA_COUNTER_ID = "counter_id"
        const val EXTRA_DATE = "date"
    }
}
