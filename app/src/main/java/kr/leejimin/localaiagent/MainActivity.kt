package kr.leejimin.localaiagent

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kr.leejimin.localaiagent.server.Bridge
import kr.leejimin.localaiagent.ui.AgentTheme
import kr.leejimin.localaiagent.ui.AgentViewModel
import kr.leejimin.localaiagent.ui.AppRoot

class MainActivity : ComponentActivity() {
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AgentTheme {
                Surface(Modifier.fillMaxSize()) {
                    val viewModel: AgentViewModel = viewModel()
                    AppRoot(viewModel)
                }
            }
        }
        askForNotifications()
        val app = application as AgentApplication
        if (app.prefs.bridgeEnabled && !Bridge.status.value.running) {
            runCatching { Bridge.start(this) }
        }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
