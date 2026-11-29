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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.mobile.api.AuroraClient
import com.aurora.mobile.ui.theme.TextDim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(client: AuroraClient, serverReady: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var maxSteps by remember { mutableStateOf("16") }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // (Re)load once the backend is up; before that the form stays blank
    // with the "still starting" hint above.
    LaunchedEffect(serverReady) {
        if (!serverReady) return@LaunchedEffect
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            client.getConfig()
        }?.let { cfg ->
            baseUrl = cfg.baseUrl
            model = cfg.model
            apiKey = cfg.apiKey
            maxSteps = cfg.maxSteps.toString()
            loaded = true
        }
    }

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
        if (!serverReady) {
            Spacer(Modifier.height(8.dp))
            Text(
                "⚠ Local environment is still starting (or failed to start). The form below reads the last saved config; changes apply once the backend is up. Repair via ⋮ Environment log in the chat screen.",
                fontSize = 12.sp,
                color = TextDim,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Provider configuration is stored inside the local Ubuntu environment on this device.",
            fontSize = 12.sp, color = TextDim,
        )
        Spacer(Modifier.height(20.dp))

        if (!loaded) {
            CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
            return@Column
        }

        Field("API Base URL", baseUrl, { baseUrl = it }, placeholder = "https://api.openai.com/v1")
        Spacer(Modifier.height(12.dp))
        Field("Model", model, { model = it }, placeholder = "gpt-4o-mini")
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
                    scope.launch(Dispatchers.IO) {
                        val ok = client.saveConfig(
                            baseUrl.trim(), model.trim(), apiKey.trim(),
                            maxSteps.toIntOrNull() ?: 16,
                        )
                        launch(Dispatchers.Main) {
                            saving = false
                            message = if (ok) "Saved. New session will use the new settings." else "Save failed — check the backend is running."
                        }
                    }
                },
                enabled = !saving && baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank(),
            ) { Text("Save") }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(
                {
                    message = "Testing…"
                    scope.launch(Dispatchers.IO) {
                        val st = client.status()
                        launch(Dispatchers.Main) {
                            message = when {
                                st == null -> "Backend unreachable."
                                !st.ready -> "Backend up, but API key missing."
                                else -> "Backend OK · model ${st.model} · v${st.version}"
                            }
                        }
                    }
                },
                enabled = !saving,
            ) { Text("Test connection") }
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
