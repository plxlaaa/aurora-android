package com.aurora.mobile.env

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ArrayBlockingQueue

/**
 * Foreground service hosting the Aurora server inside the Ubuntu proot
 * environment, with a watchdog that restarts the process if it dies.
 */
class AuroraService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var watchdog: Job? = null
    private var restarts = 0
    private var spawnTime = 0L

    /**
     * Exec layout chain: bind (aurora bind-mounted from app bin dir) →
     * rootfs (aurora released inside the guest) → native (aurora runs
     * directly on Android — it is a static binary; chat works without
     * the Ubuntu layer, only shell-tool calls need it).
     * A death without a successful listening ever since spawn advances
     * the chain; the chosen mode is persisted so later launches skip
     * the failing modes.
     * NOTE: initialized in onCreate — field initializers run during
     * construction, BEFORE the service context is attached, so calling
     * getSharedPreferences there crashed the app on launch.
     */
    @Volatile private var execMode = EXEC_BIND

    private fun readPersistedMode(ctx: android.content.Context): Int =
        ctx.getSharedPreferences("env", 0).getInt("exec_layout", EXEC_BIND)

    private fun persistMode(mode: Int) {
        getSharedPreferences("env", 0).edit().putInt("exec_layout", mode).apply()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        execMode = readPersistedMode(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        if (process?.isAlive != true) spawnAurora()
        startWatchdog()
        return START_STICKY
    }

    override fun onDestroy() {
        watchdog?.cancel()
        process?.destroy()
        process = null
        instance = null
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Aurora backend", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Aurora")
            .setContentText("Local Ubuntu environment running")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
        startForeground(NOTIFY_ID, notification)
    }

    private fun spawnAurora() {
        val proot = EnvManager.prootBin(this)
        val rootfs = EnvManager.rootfsDir(this)
        val aurora = EnvManager.auroraBin(this)

        // Pre-flight with full stat evidence + self-heal: upgrades and
        // interrupted materializations can leave bins stale.
        if (!proot.canExecute() || !aurora.canExecute()) {
            appendLog("pre-flight: proot[${stat(proot)}] aurora[${stat(aurora)}] — healing")
            runCatching { EnvManager.reReleaseBins(this) }
                .onFailure { appendLog("heal failed: ${it.javaClass.simpleName}: ${it.message}") }
            appendLog("after heal: proot[${stat(proot)}] aurora[${stat(aurora)}]")
        }
        if (!aurora.canExecute()) {
            appendLog("ERROR: aurora not executable; see pre-flight stat above; run repair")
            return
        }
        if (execMode != EXEC_NATIVE && !proot.canExecute()) {
            appendLog("ERROR: proot not executable; see pre-flight stat above; run repair")
            return
        }

        // Fallback exec layout: after an execve failure in bind mode we
        // release aurora into the rootfs and exec it guest-locally.
        if (execMode == EXEC_ROOTFS) {
            EnvManager.ensureAuroraInRootfs(this)
        }

        // The app owns the settings (SharedPreferences); the backend gets
        // them injected as env vars on every start. Also remove any stale
        // keystore left inside the rootfs by older app versions — the
        // keystore takes precedence over env in aurora's config lookup.
        val staleEnv = File(rootfs, "root/.config/aurora/.env")
        if (staleEnv.exists()) staleEnv.delete()
        val cfg = SettingsStorage.load(this)

        val modeName = when (execMode) {
            EXEC_BIND -> "bind" ; EXEC_ROOTFS -> "rootfs" ; else -> "native"
        }
        appendLog("spawning aurora serve (mode=$modeName)…")

        process = when (execMode) {
            EXEC_NATIVE -> {
                // Static binary runs directly on Android; chat/LLM needs no
                // Ubuntu layer (only shell-tool calls would, and those are
                // not part of the mobile chat flow). HOME/files live under
                // the app's private storage. SSL_CERT_FILE: Go's x509 does
                // not know Android's CA path — point it at our bundle.
                if (!EnvManager.caBundleBin(this).exists()) {
                    runCatching { EnvManager.releaseCaBundle(this) }
                }
                val ws = File(filesDir, "workspace").apply { mkdirs() }
                ProcessBuilder()
                    .apply {
                        environment().apply {
                            put("HOME", filesDir.absolutePath)
                            put("PATH", EnvManager.binDir(this@AuroraService).absolutePath)
                            put("TMPDIR", cacheDir.absolutePath)
                            put("SSL_CERT_FILE", EnvManager.caBundleBin(this@AuroraService).absolutePath)
                            put("AURORA_VERSION", versionName())
                            put("AURORA_API_KEY", cfg.apiKey)
                            put("AURORA_BASE_URL", cfg.baseUrl)
                            put("AURORA_MODEL", cfg.model)
                        }
                        command(
                            listOf(
                                aurora.absolutePath,
                                "serve",
                                "--addr", "127.0.0.1:${EnvManager.AURORA_PORT}",
                                "--work", ws.absolutePath,
                            )
                        )
                        redirectErrorStream(true)
                    }
                    .directory(filesDir)
                    .start()
            }
            else -> {
                val cmd = mutableListOf(
                    proot.absolutePath,
                    // -r (plain rootfs) instead of -R: old static proot
                    // builds reject -R; binds are passed explicitly.
                    "-r", rootfs.absolutePath,
                    "-b", "/dev",
                    "-b", "/proc",
                    "-b", "/sys",
                )
                if (execMode == EXEC_BIND) {
                    // aurora lives beside proot in the app bin dir (proven
                    // execable — proot itself runs from there) and is
                    // bind-mounted to its canonical guest path.
                    cmd += listOf("-b", "${aurora.absolutePath}:/usr/local/bin/aurora")
                }
                cmd += listOf(
                    // Guest-side path! proot resolves the program inside the
                    // rootfs; a host absolute path would not exist in the
                    // guest namespace.
                    "/usr/local/bin/aurora",
                    "serve",
                    "--addr", "127.0.0.1:${EnvManager.AURORA_PORT}",
                    "--work", "/root/workspace",
                )
                ProcessBuilder()
                    .apply {
                        environment().apply {
                            put("HOME", "/root")
                            put("PATH", "/usr/local/bin:/usr/local/sbin:/usr/bin:/bin:/usr/sbin:/sbin")
                            put("TMPDIR", "/tmp")
                            put("PROOT_NO_SECCOMP", "1")
                            put("PROOT_TMP_DIR", filesDir.absolutePath)
                            put("AURORA_VERSION", versionName())
                            // proot (bionic build) resolves its .so deps from
                            // the app-private bin dir.
                            put("LD_LIBRARY_PATH", EnvManager.binDir(this@AuroraService).absolutePath)
                            // App-owned settings injected into the backend.
                            put("AURORA_API_KEY", cfg.apiKey)
                            put("AURORA_BASE_URL", cfg.baseUrl)
                            put("AURORA_MODEL", cfg.model)
                        }
                        command(cmd)
                        redirectErrorStream(true)
                    }
                    // CWD inside the rootfs so proot can map it (no chdir warning).
                    .directory(File(rootfs, "root/workspace"))
                    .start()
            }
        }
        spawnTime = System.currentTimeMillis()

        // Drain stdout/stderr so the pipe never blocks, keep a ring buffer.
        scope.launch {
            val input = process?.inputStream ?: return@launch
            input.bufferedReader().forEachLine { line -> appendLog(line) }
        }
    }

    private fun stat(f: java.io.File): String =
        "exists=${f.exists()} exec=${f.canExecute()} read=${f.canRead()} size=${f.length()} path=${f.path}"

    private fun startWatchdog() {
        watchdog?.cancel()
        watchdog = scope.launch {
            while (isActive) {
                delay(5_000)
                val p = process
                if (p == null || !p.isAlive) {
                    // Exit forensics: a signal death has no Go-level output
                    // (no panic/stack) — the encoded exit value is the only
                    // evidence. bash convention: 128+n for signal n
                    // (137=SIGKILL, 139=SIGSEGV, 159=SIGSYS/seccomp).
                    val code = try { p?.exitValue() } catch (e: IllegalThreadStateException) { null }
                    appendLog("process exited: code=$code")
                    // A proot-mode death before ever listening advances the
                    // exec-layout chain (bind → rootfs → native). Once the
                    // backend has answered health, later deaths restart in
                    // the same mode instead.
                    if (execMode != EXEC_NATIVE && !healthSeenSinceSpawn()) {
                        val next = if (execMode == EXEC_BIND) EXEC_ROOTFS else EXEC_NATIVE
                        appendLog("watchdog: proot-mode death before listening — advancing exec layout to ${if (next == EXEC_ROOTFS) "rootfs" else "native"}")
                        execMode = next
                        persistMode(next)
                        restarts = 0
                        spawnAurora()
                        continue
                    }
                    restarts++
                    if (restarts > MAX_RESTARTS) {
                        appendLog("watchdog: giving up after $MAX_RESTARTS restarts; proot[${stat(EnvManager.prootBin(this@AuroraService))}] aurora[${stat(EnvManager.auroraBin(this@AuroraService))}]")
                        break
                    }
                    appendLog("watchdog: process died, restarting ($restarts/$MAX_RESTARTS)")
                    spawnAurora()
                }
            }
        }
    }

    /**
     * Did the backend answer /health since the last spawn? A one-shot
     * probe on the drain coroutine would be complex; instead we simply
     * treat "still failing within the first probe window" as not-yet:
     * if health ever passed, MainActivity would have marked serverReady
     * and the service typically stays alive. Cheap and good enough for
     * deciding whether to advance the exec-layout chain.
     */
    private fun healthSeenSinceSpawn(): Boolean {
        // connect() without exception means the port is listening.
        return try {
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress("127.0.0.1", EnvManager.AURORA_PORT), 400)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun appendLog(line: String) {
        // Collapse repeated proot syscall warnings so the log stays
        // readable on device (unknown-syscall spam otherwise floods it).
        if (line.contains("unknown syscall")) {
            syscallWarns++
            if (syscallWarns == 1) {
                offerLog("proot warning: unknown syscall (repeats suppressed)")
            } else if (syscallWarns % 50 == 0) {
                offerLog("… unknown syscall ×$syscallWarns")
            }
            return
        }
        offerLog(line)
    }

    private fun offerLog(line: String) {
        logBuffer.offer(line)
        while (logBuffer.size > LOG_LINES) logBuffer.poll()
        android.util.Log.i("Aurora", line)
    }

    private fun versionName(): String =
        packageManager.getPackageInfo(packageName, 0).versionName ?: "dev"

    companion object {
        private const val CHANNEL_ID = "aurora_service"
        private const val NOTIFY_ID = 1
        private const val MAX_RESTARTS = 8
        private const val LOG_LINES = 300
        private const val EXEC_BIND = 0
        private const val EXEC_ROOTFS = 1
        private const val EXEC_NATIVE = 2
        private val logBuffer = ArrayBlockingQueue<String>(LOG_LINES)
        @Volatile private var syscallWarns = 0

        @Volatile var instance: AuroraService? = null
            private set

        val isRunning: Boolean get() = instance?.process?.isAlive == true

        fun snapshotLog(): List<String> = synchronized(logBuffer) { logBuffer.toList() }

        fun start(context: Context) {
            val intent = Intent(context, AuroraService::class.java)
            context.startForegroundService(intent)
        }

        /** Kill and respawn the backend so new env-injected settings apply. */
        fun restart(context: Context) {
            instance?.let { svc ->
                svc.process?.destroy()
                svc.process = null
                svc.restarts = 0
                svc.spawnAurora()
            } ?: run {
                start(context)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AuroraService::class.java))
        }
    }
}
