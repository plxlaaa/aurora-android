package com.aurora.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.mobile.MainActivity
import com.aurora.mobile.api.AuroraClient
import com.aurora.mobile.api.ChatEvent
import com.aurora.mobile.env.AuroraService
import com.aurora.mobile.env.EnvManager
import com.aurora.mobile.env.SettingsStorage
import com.aurora.mobile.ui.theme.Danger
import com.aurora.mobile.ui.theme.Ok
import com.aurora.mobile.ui.theme.Teal
import com.aurora.mobile.ui.theme.TextDim
import com.aurora.mobile.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Chat
// ---------------------------------------------------------------------------

data class UiMessage(
    val role: String, // user | assistant | tool | step | error
    val text: String,
    val toolName: String? = null,
    val streaming: Boolean = false,
)

@Composable
fun ChatScreen(
    client: AuroraClient,
    serverReady: Boolean,
    bootMsg: String,
    bootPct: Int,
    onOpenSettings: () -> Unit,
) {
    val activity = LocalContext.current as MainActivity
    val ioScope = rememberCoroutineScope()

    var messages by remember { mutableStateOf(listOf<UiMessage>()) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(SettingsStorage.load(activity).model) }
    var menuOpen by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<Updater.UpdateInfo?>(null) }
    var updateProgress by remember { mutableStateOf(-1) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var showLog by remember { mutableStateOf(false) }
    var updateChecking by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // Restore last conversation + status on entry.
    LaunchedEffect(serverReady) {
        if (!serverReady) return@LaunchedEffect
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val restored = client.loadSession()
            if (restored.isNotEmpty()) {
                messages = restored.map { (role, text) -> UiMessage(role, text) }
            }
            client.status()?.let { model = it.model }
        }
        if (!SettingsStorage.hasApiKey(activity)) {
            messages = messages + UiMessage(
                "error",
                "No API key yet — open Settings (⋮ menu) and fill in your provider details.",
            )
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || busy) return
        input = ""
        busy = true
        messages = messages + UiMessage("user", text) + UiMessage("assistant", "", streaming = true)
        ioScope.launch(Dispatchers.IO) {
            client.chat(text) { event ->
                when (event) {
                    is ChatEvent.Delta -> {
                        val idx = messages.indexOfLast { it.streaming }
                        if (idx >= 0) {
                            val m = messages[idx]
                            messages = messages.toMutableList().also {
                                it[idx] = m.copy(text = m.text + event.text)
                            }
                        }
                    }
                    is ChatEvent.ToolCall ->
                        messages = messages + UiMessage("tool", event.text.ifBlank { "called" }, toolName = event.name)
                    is ChatEvent.Step -> {}
                    is ChatEvent.Done -> {
                        val idx = messages.indexOfLast { it.streaming }
                        if (idx >= 0) {
                            val m = messages[idx]
                            messages = messages.toMutableList().also {
                                it[idx] = m.copy(text = event.text.ifBlank { m.text }, streaming = false)
                            }
                        }
                        busy = false
                    }
                    is ChatEvent.Failure -> {
                        val idx = messages.indexOfLast { it.streaming }
                        if (idx >= 0) {
                            val m = messages[idx]
                            messages = messages.toMutableList().also {
                                it[idx] = UiMessage("error", event.message)
                            }
                        } else {
                            messages = messages + UiMessage("error", event.message)
                        }
                        busy = false
                    }
                }
            }
        }
    }

    // Keep the newest message in view while streaming.
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (serverReady && !busy) Ok else TextDim)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Aurora", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(
                    if (busy) "working…" else model.ifBlank { "local ubuntu" },
                    fontSize = 11.sp, color = TextDim,
                )
            }
            Box {
                IconButton({ menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, "menu")
                }
                DropdownMenu(menuOpen, { menuOpen = false }) {
                    DropdownMenuItem({ Text("New session") }, {
                        menuOpen = false
                        messages = emptyList()
                        ioScope.launch(Dispatchers.IO) { client.newSession() }
                    })
                    DropdownMenuItem({ Text("Restore session") }, {
                        menuOpen = false
                        ioScope.launch(Dispatchers.IO) {
                            val restored = client.loadSession()
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                messages = restored.map { (role, text) -> UiMessage(role, text) }
                            }
                        }
                    })
                    DropdownMenuItem({ Text("Settings") }, {
                        menuOpen = false
                        onOpenSettings()
                    })
                    DropdownMenuItem({ Text("Check updates") }, {
                        menuOpen = false
                        updateChecking = true
                        ioScope.launch(Dispatchers.IO) {
                            val ctx = activity
                            val current = ctx.packageManager
                                .getPackageInfo(ctx.packageName, 0).versionName ?: "0"
                            val info = Updater.check(current)
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                updateChecking = false
                                updateInfo = info
                                if (info == null) updateMsg = "Already on the latest version."
                            }
                        }
                    })
                    DropdownMenuItem({ Text("Environment log") }, {
                        menuOpen = false
                        showLog = true
                    })
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, thickness = 0.7.dp)

        // Boot status strip: shown until the local backend is ready.
        if (bootMsg.isNotEmpty()) {
            val isFailure = bootMsg.startsWith("Setup failed") || bootMsg.startsWith("Backend did not")
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isFailure) {
                        Text("⚠ ", color = Danger, fontSize = 12.sp)
                    }
                    Text(
                        bootMsg,
                        fontSize = 12.sp,
                        color = if (isFailure) Danger else TextDim,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                if (!isFailure) {
                    if (bootPct >= 0) {
                        LinearProgressIndicator(
                            { bootPct / 100f },
                            Modifier.fillMaxWidth().height(3.dp),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
                    }
                } else {
                    Text(
                        "You can still configure settings — apply after repair via ⋮ Environment log.",
                        fontSize = 11.sp,
                        color = TextDim,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, thickness = 0.7.dp)
        }

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(messages) { m ->
                when (m.role) {
                    "user" -> UserBubble(m.text)
                    "assistant" -> AssistantBlock(m.text, m.streaming)
                    "tool" -> ToolCard(m.toolName ?: "tool", m.text)
                    "error" -> ErrorLine(m.text)
                }
            }
        }

        // Composer
        Row(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        if (serverReady) "Ask Aurora anything…" else "Local environment starting…",
                        color = TextDim,
                    )
                },
                maxLines = 5,
                enabled = serverReady && !busy,
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            val enabled = input.isNotBlank() && !busy && serverReady
            Button(
                { send() },
                enabled = enabled,
                modifier = Modifier.size(52.dp, 52.dp),
                contentPadding = PaddingValues(0.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Icon(Icons.Filled.Send, "send")
                }
            }
        }
    }

    // Update dialog
    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { updateInfo = null; updateProgress = -1 },
            title = { Text("Update to v${info.version}") },
            text = {
                Column {
                    if (updateProgress >= 0) {
                        Text("Downloading… $updateProgress%")
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            { updateProgress / 100f },
                            Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(info.notes.take(400).ifBlank { "A new version is available." })
                    }
                }
            },
            confirmButton = {
                if (updateProgress < 0) TextButton({
                    if (!Updater.canInstall(activity)) {
                        Updater.requestInstallPermission(activity)
                        return@TextButton
                    }
                    ioScope.launch(Dispatchers.IO) {
                        val file = Updater.download(activity, info) { p -> updateProgress = p }
                        kotlinx.coroutines.withContext(Dispatchers.Main) {
                            updateProgress = -1
                            updateInfo = null
                            if (file != null) Updater.install(activity, file)
                            else updateMsg = "Download failed. Try again later."
                        }
                    }
                }) { Text("Download & install") }
            },
            dismissButton = { TextButton({ updateInfo = null }) { Text("Later") } },
        )
    }

    if (updateChecking) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Check updates") },
            text = { Text("Contacting server…") },
            confirmButton = {},
        )
    }

    updateMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { updateMsg = null },
            title = { Text("Updates") },
            text = { Text(msg) },
            confirmButton = { TextButton({ updateMsg = null }) { Text("OK") } },
        )
    }

    if (showLog) {
        AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text("Environment log") },
            text = {
                val log = AuroraService.snapshotLog().takeLast(300)
                val crash = com.aurora.mobile.env.CrashStore.snapshot(activity)
                Column(
                    Modifier
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (crash.isNotEmpty()) {
                        Text("Last crash:", fontSize = 11.sp, color = Danger, fontWeight = FontWeight.SemiBold)
                        crash.forEach { line ->
                            Text(
                                line,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Danger,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        Spacer(Modifier.height(10.dp))
                    }
                    Text("Process log:", fontSize = 11.sp, color = TextDim)
                    log.forEach { line ->
                        Text(
                            line,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (line.contains("ERROR", true)) Danger else TextDim,
                        )
                    }
                    if (log.isEmpty() && crash.isEmpty()) Text("(empty)", color = TextDim)
                }
            },
            confirmButton = {
                Row {
                    TextButton({
                        // One-tap copy: crash + process log, exactly what's
                        // shown — makes bug reports one paste away.
                        val log = AuroraService.snapshotLog().takeLast(300)
                        val crash = com.aurora.mobile.env.CrashStore.snapshot(activity)
                        val text = buildString {
                            if (crash.isNotEmpty()) {
                                append("Last crash:\n")
                                crash.forEach { append(it).append('\n') }
                                append("\n")
                            }
                            append("Process log:\n")
                            log.forEach { append(it).append('\n') }
                        }
                        val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("aurora-log", text))
                        android.widget.Toast.makeText(activity, "Log copied", android.widget.Toast.LENGTH_SHORT).show()
                    }) { Text("Copy log") }
                    TextButton({
                        showLog = false
                        ioScope.launch(Dispatchers.IO) {
                            // Repair: re-materialize environment and restart service.
                            EnvManager.reset(activity)
                            AuroraService.stop(activity)
                            EnvManager.ensureEnvironment(activity) {}
                            AuroraService.start(activity)
                        }
                    }) { Text("Repair env") }
                }
            },
            dismissButton = { TextButton({ showLog = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun UserBubble(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Box(
            Modifier
                .weight(0.85f, fill = false)
                .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                .background(MaterialTheme.colorScheme.primary)
                .padding(12.dp)
        ) {
            Text(text, color = MaterialTheme.colorScheme.onPrimary, fontSize = 14.sp)
        }
    }
}

@Composable
fun AssistantBlock(text: String, streaming: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        CodeAwareText(text)
        if (streaming) {
            Text("▍", color = Teal, fontSize = 14.sp)
        }
    }
}

/** Splits ```code fences``` into monospace blocks; plain text elsewhere. */
@Composable
fun CodeAwareText(text: String) {
    val parts = text.split("```")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        parts.forEachIndexed { i, part ->
            if (part.isBlank()) return@forEachIndexed
            if (i % 2 == 1) {
                // Code block: drop a leading language tag line (no spaces).
                val body = part.lines().let { lines ->
                    val first = lines.firstOrNull()?.trim() ?: ""
                    if (first.isNotEmpty() && !first.contains(' ') && lines.size > 1) {
                        lines.drop(1)
                    } else lines
                }.joinToString("\n")
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        body.trim(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                    )
                }
            } else {
                Text(part.trim(), fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}

@Composable
fun ToolCard(name: String, detail: String) {
    var open by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { open = !open },
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⚙ ", color = Teal, fontSize = 12.sp)
                Text(name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                Text(if (open) "▾" else "▸", color = TextDim, fontSize = 12.sp)
            }
            if (open && detail.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    detail.take(2000),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = TextDim,
                )
            }
        }
    }
}

@Composable
fun ErrorLine(text: String) {
    Text(
        "✕ $text",
        color = Danger,
        fontSize = 13.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    )
}
