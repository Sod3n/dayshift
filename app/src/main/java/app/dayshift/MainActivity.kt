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
import app.dayshift.ui.QuickDialog

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var pendingQuickDialog by mutableStateOf(QuickDialog.NONE)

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
                initialQuickDialog = pendingQuickDialog,
                onQuickDialogConsumed = { pendingQuickDialog = QuickDialog.NONE },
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
            ACTION_ADD_TASK -> pendingQuickDialog = QuickDialog.ADD_TASK
            ACTION_ADD_CALORIE -> pendingQuickDialog = QuickDialog.ADD_CALORIE
        }
    }

    companion object {
        const val ACTION_ADD_TASK = "app.dayshift.ACTION_ADD_TASK"
        const val ACTION_ADD_CALORIE = "app.dayshift.ACTION_ADD_CALORIE"
    }
}
