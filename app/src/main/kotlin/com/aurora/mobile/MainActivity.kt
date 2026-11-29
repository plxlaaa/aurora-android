package com.aurora.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.aurora.mobile.api.AuroraClient
import com.aurora.mobile.env.AuroraService
import com.aurora.mobile.env.EnvManager
import com.aurora.mobile.ui.ChatScreen
import com.aurora.mobile.ui.BootScreen
import com.aurora.mobile.ui.SettingsScreen
import com.aurora.mobile.ui.theme.AuroraTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    enum class Stage { Boot, Chat, Settings }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = AuroraClient()

        setContent {
            AuroraTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppRoot(client)
                }
            }
        }
    }

    @Composable
    private fun AppRoot(client: AuroraClient) {
        var stage by remember { mutableStateOf(Stage.Boot) }
        var bootError by remember { mutableStateOf<String?>(null) }
        var serverReady by remember { mutableStateOf(false) }

        // Boot sequence: materialize env -> start service -> wait for health.
        LaunchedEffect(Unit) {
            val activity = this@MainActivity
            lifecycleScope.launch {
                try {
                    EnvManager.ensureEnvironment(activity) { }
                    AuroraService.start(activity)
                    var up = false
                    for (i in 1..60) { // up to ~60s on first run
                        if (client.health()) {
                            up = true
                            break
                        }
                        delay(1_000)
                    }
                    if (up) {
                        serverReady = true
                        stage = Stage.Chat
                    } else {
                        bootError = "Backend did not come up in time. Check environment log in menu."
                    }
                } catch (e: Exception) {
                    bootError = "Environment setup failed: ${e.javaClass.simpleName}: ${e.message}"
                }
            }
        }

        when (stage) {
            Stage.Boot -> BootScreen(bootError)
            Stage.Chat -> ChatScreen(
                client = client,
                serverReady = serverReady,
                onOpenSettings = { stage = Stage.Settings },
            )
            Stage.Settings -> SettingsScreen(
                client = client,
                onBack = { stage = Stage.Chat },
            )
        }
    }
}
