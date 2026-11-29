package com.aurora.mobile.api

import com.aurora.mobile.env.EnvManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Events streamed by POST /api/chat. */
sealed class ChatEvent {
    data class Step(val text: String) : ChatEvent()
    data class Delta(val text: String) : ChatEvent()
    data class ToolCall(val name: String, val text: String) : ChatEvent()
    data class Done(val text: String) : ChatEvent()
    data class Failure(val message: String) : ChatEvent()
}

data class ServerStatus(
    val ready: Boolean,
    val busy: Boolean,
    val model: String,
    val version: String,
    val error: String?,
)

data class SessionInfo(
    val file: String,
    val workspace: String,
    val model: String,
    val savedAt: String,
    val messageCount: Int,
)

/**
 * Thin HTTP client for the aurora serve API on loopback.
 * Uses org.json (bundled with Android) — no extra serialization deps.
 */
class AuroraClient(private val base: String = EnvManager.AURORA_BASE_URL) {

    private val json = "application/json".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // SSE streams stay open
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url("$base/health").build())
                .execute().use { it.code == 200 }
        }.getOrDefault(false)
    }

    suspend fun status(): ServerStatus? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url("$base/api/status").build())
                .execute().use { resp ->
                    if (resp.code != 200) return@use null
                    val o = JSONObject(resp.body!!.string())
                    ServerStatus(
                        ready = o.optBoolean("ready"),
                        busy = o.optBoolean("busy"),
                        model = o.optString("model"),
                        version = o.optString("version"),
                        error = o.optString("error").takeIf { it.isNotBlank() },
                    )
                }
        }.getOrNull()
    }

    data class FullConfig(
        val baseUrl: String,
        val model: String,
        val apiKey: String,
        val maxSteps: Int,
        val keyEnv: String,
    )

    suspend fun getConfig(): FullConfig? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url("$base/api/config").build())
                .execute().use { resp ->
                    if (resp.code != 200) return@use null
                    val o = JSONObject(resp.body!!.string())
                    val cfg = o.getJSONObject("config")
                    val llm = cfg.getJSONObject("llm")
                    val agent = cfg.getJSONObject("agent")
                    FullConfig(
                        baseUrl = llm.optString("base_url"),
                        model = llm.optString("model"),
                        apiKey = o.optString("api_key"),
                        maxSteps = agent.optInt("max_steps", 16),
                        keyEnv = llm.optString("api_key_env", "AURORA_API_KEY"),
                    )
                }
        }.getOrNull()
    }

    suspend fun saveConfig(baseUrl: String, model: String, apiKey: String, maxSteps: Int): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                // Fetch current config, mutate fields, PUT it back.
                val current = http.newCall(Request.Builder().url("$base/api/config").build())
                    .execute().use { JSONObject(it.body!!.string()) }
                val cfg = current.getJSONObject("config")
                val llm = cfg.getJSONObject("llm")
                llm.put("base_url", baseUrl)
                llm.put("model", model)
                cfg.getJSONObject("agent").put("max_steps", maxSteps)
                val payload = JSONObject()
                    .put("config", cfg)
                    .put("keys", JSONObject().put(llm.optString("api_key_env", "AURORA_API_KEY"), apiKey))
                val req = Request.Builder().url("$base/api/config")
                    .put(payload.toString().toRequestBody(json))
                    .build()
                http.newCall(req).execute().use { it.code == 200 }
            }.getOrDefault(false)
        }

    /** Streams one agent turn. Blocks until the SSE stream ends. */
    fun chat(message: String, onEvent: (ChatEvent) -> Unit) {
        val payload = JSONObject().put("message", message)
        val req = Request.Builder().url("$base/api/chat")
            .post(payload.toString().toRequestBody(json))
            .header("Accept", "text/event-stream")
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.code != 200) {
                    val err = runCatching {
                        JSONObject(resp.body?.string() ?: "{}").optString("error")
                    }.getOrDefault("HTTP ${resp.code}")
                    onEvent(ChatEvent.Failure(err))
                    return
                }
                val source = resp.body?.source() ?: return
                var eventName = ""
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.startsWith("event: ") -> eventName = line.removePrefix("event: ").trim()
                        line.startsWith("data: ") && eventName.isNotEmpty() -> {
                            val data = runCatching { JSONObject(line.removePrefix("data: ")) }.getOrNull()
                            if (data != null) dispatch(eventName, data, onEvent)
                        }
                    }
                }
            }
        }.onFailure { onEvent(ChatEvent.Failure(it.message ?: "connection lost")) }
    }

    private fun dispatch(event: String, data: JSONObject, onEvent: (ChatEvent) -> Unit) {
        when (event) {
            "step" -> onEvent(ChatEvent.Step(data.optString("text")))
            "delta" -> onEvent(ChatEvent.Delta(data.optString("text")))
            "tool" -> onEvent(ChatEvent.ToolCall(data.optString("name"), data.optString("text")))
            "done" -> onEvent(ChatEvent.Done(data.optString("text")))
            "error" -> onEvent(ChatEvent.Failure(data.optString("text").ifBlank { "turn failed" }))
        }
    }

    suspend fun sessions(): List<SessionInfo> = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url("$base/api/sessions").build())
                .execute().use { resp ->
                    if (resp.code != 200) return@use emptyList()
                    val arr = JSONObject(resp.body!!.string()).optJSONArray("sessions") ?: JSONArray()
                    (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        SessionInfo(
                            file = o.optString("file"),
                            workspace = o.optString("workspace"),
                            model = o.optString("model"),
                            savedAt = o.optString("saved_at"),
                            messageCount = o.optInt("message_count", 0),
                        )
                    }
                }
        }.getOrDefault(emptyList())
    }

    /** Restores the last saved conversation; returns messages for the UI. */
    suspend fun loadSession(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$base/api/sessions/load")
                .post("{}".toRequestBody(json)).build()
            http.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@use emptyList()
                val arr = JSONObject(resp.body!!.string()).optJSONArray("messages") ?: JSONArray()
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.optJSONObject(i) ?: return@mapNotNull null
                    val role = m.optString("role")
                    val content = m.optString("content")
                    if (role == "user" || role == "assistant") role to content else null
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun newSession(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$base/api/sessions/new")
                .post("{}".toRequestBody(json)).build()
            http.newCall(req).execute().use { it.code == 200 }
        }.getOrDefault(false)
    }

    companion object {
        private val jsonMediaType = "application/json".toMediaType()
    }
}
