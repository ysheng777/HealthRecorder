package com.healthmanager.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import com.healthmanager.app.ui.AppNav
import com.healthmanager.app.ui.theme.HealthManagerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleReminderIntent(intent)
        setContent {
            HealthManagerTheme {
                AppNav()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleReminderIntent(intent)
    }

    private fun handleReminderIntent(intent: Intent?) {
        val route = intent?.getStringExtra(com.healthmanager.app.reminder.ReminderContract.EXTRA_ROUTE)
        if (!route.isNullOrBlank()) {
            HealthApp.instance.navigationBus.open(route)
            intent.removeExtra(com.healthmanager.app.reminder.ReminderContract.EXTRA_ROUTE)
        }
    }
}
