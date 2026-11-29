package com.aurora.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.mobile.api.AuroraClient
import com.aurora.mobile.env.AuroraService
import com.aurora.mobile.env.SettingsStorage
import com.aurora.mobile.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Settings live on the Android side (SharedPreferences) — fully usable
 * before the backend environment exists. Saving persists locally and
 * restarts the backend so the new values are injected as env vars.
 */
@Composable
fun SettingsScreen(client: AuroraClient, serverReady: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val saved = remember { SettingsStorage.load(context) }
    var baseUrl by remember { mutableStateOf(saved.baseUrl) }
    var model by remember { mutableStateOf(saved.model) }
    var apiKey by remember { mutableStateOf(saved.apiKey) }
    var maxSteps by remember { mutableStateOf(saved.maxSteps.toString()) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.Filled.ArrowBack, "back") }
            Text("Settings", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Settings are stored on this device. They take effect the moment " +
                "you save — the local environment is restarted with the new values.",
            fontSize = 12.sp, color = TextDim,
        )
        Spacer(Modifier.height(20.dp))

        Field("API Base URL", baseUrl, { baseUrl = it }, placeholder = SettingsStorage.DEFAULT_BASE_URL)
        Spacer(Modifier.height(12.dp))
        Field("Model", model, { model = it }, placeholder = SettingsStorage.DEFAULT_MODEL)
        Spacer(Modifier.height(12.dp))
        Field("API Key", apiKey, { apiKey = it }, placeholder = "sk-…")
        Spacer(Modifier.height(12.dp))
        Field("Max steps", maxSteps, { maxSteps = it }, placeholder = "16")
        Spacer(Modifier.height(20.dp))

        Row {
            Button(
                {
                    saving = true
                    message = null
                    SettingsStorage.save(
                        context,
                        SettingsStorage.LlmSettings(
                            baseUrl = baseUrl,
                            model = model,
                            apiKey = apiKey,
                            maxSteps = maxSteps.toIntOrNull() ?: 16,
                        )
                    )
                    // Restart the backend to inject the new settings.
                    AuroraService.restart(context)
                    message = "Saved. The backend is restarting with the new settings."
                    saving = false
                },
                enabled = !saving && baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank(),
            ) { Text("Save") }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(
                {
                    message = "Checking backend…"
                    scope.launch(Dispatchers.IO) {
                        val st = client.status()
                        launch(Dispatchers.Main) {
                            message = when {
                                st == null -> "Backend unreachable (still starting?)."
                                !st.ready -> "Backend up, but no API key found — save settings first."
                                else -> "Backend OK · model ${st.model} · v${st.version}"
                            }
                        }
                    }
                },
                enabled = !saving,
            ) { Text("Check backend") }
        }

        message?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, fontSize = 13.sp, color = TextDim)
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
) {
    Column {
        Text(label, fontSize = 12.sp, color = TextDim)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(placeholder, color = TextDim) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
        )
    }
}
