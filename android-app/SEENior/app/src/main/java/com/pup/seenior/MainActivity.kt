package com.pup.seenior

import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.pup.seenior.alerts.PendingAlertNavigation
import com.pup.seenior.sensors.SensorCollectionService
import com.pup.seenior.ui.navigation.SeniorNavGraph
import com.pup.seenior.ui.theme.SEENiorTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Cold start from a notification tap: the alert id rides in on the launch Intent.
        PendingAlertNavigation.captureFrom(intent)
        enableEdgeToEdge()
        setContent {
            SEENiorTheme {
                SeniorNavGraph()
            }
        }
    }

    /**
     * A touch or scroll anywhere in SEENior means the senior is awake, even with the phone flat on
     * a table, so it ends the stillness streak the way moving the phone does. Does nothing on a
     * family phone, where the monitoring service does not run.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        SensorCollectionService.noteTouch()
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Warm path: the Activity is already running (singleTop), so Android delivers a notification
     * tap here instead of onCreate. Without this the tapped alert would be ignored.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        PendingAlertNavigation.captureFrom(intent)
    }
}
