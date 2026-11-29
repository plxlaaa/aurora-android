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
import com.aurora.mobile.ui.SettingsScreen
import com.aurora.mobile.ui.theme.AuroraTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    enum class Stage { Chat, Settings }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.aurora.mobile.env.CrashStore.install(this)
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
        var stage by remember { mutableStateOf(Stage.Chat) }
        var serverReady by remember { mutableStateOf(false) }
        var bootMsg by remember { mutableStateOf("Preparing local environment…") }
        var bootPct by remember { mutableStateOf(-1) }

        // The UI comes up immediately; the Ubuntu environment materializes
        // and the backend starts in the background. Chat stays usable for
        // browsing/settings while boot runs.
        LaunchedEffect(Unit) {
            val activity = this@MainActivity
            lifecycleScope.launch {
                try {
                    EnvManager.ensureEnvironment(activity) { p ->
                        bootMsg = p.stage
                        bootPct = p.percent
                    }
                    bootMsg = "Starting local backend…"
                    bootPct = -1
                    AuroraService.start(activity)
                    var up = false
                    for (i in 1..90) { // up to ~90s
                        if (client.health()) {
                            up = true
                            break
                        }
                        delay(1_000)
                    }
                    serverReady = up
                    bootMsg = if (up) "" else "Backend did not come up in time — try ⋮ Environment log."
                } catch (e: Exception) {
                    serverReady = false
                    bootMsg = "Setup failed: ${e.javaClass.simpleName}: ${e.message}"
                }
            }
        }

        when (stage) {
            Stage.Chat -> ChatScreen(
                client = client,
                serverReady = serverReady,
                bootMsg = bootMsg,
                bootPct = bootPct,
                onOpenSettings = { stage = Stage.Settings },
            )
            Stage.Settings -> SettingsScreen(
                client = client,
                serverReady = serverReady,
                onBack = { stage = Stage.Chat },
            )
        }
    }
}
