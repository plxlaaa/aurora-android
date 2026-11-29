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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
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
        if (!proot.exists() || !aurora.exists()) {
            appendLog("ERROR: environment binaries missing; run repair")
            return
        }
        // The app owns the settings (SharedPreferences); the backend gets
        // them injected as env vars on every start. Also remove any stale
        // keystore left inside the rootfs by older app versions — the
        // keystore takes precedence over env in aurora's config lookup.
        val staleEnv = File(rootfs, "root/.config/aurora/.env")
        if (staleEnv.exists()) staleEnv.delete()
        val cfg = SettingsStorage.load(this)

        appendLog("spawning aurora serve via proot…")
        process = ProcessBuilder()
            .apply {
                environment().apply {
                    put("HOME", "/root")
                    put("PATH", "/usr/local/bin:/usr/local/sbin:/usr/bin:/bin:/usr/sbin:/sbin")
                    put("TMPDIR", "/tmp")
                    put("PROOT_NO_SECCOMP", "1")
                    put("PROOT_TMP_DIR", filesDir.absolutePath)
                    put("AURORA_VERSION", versionName())
                    // proot (bionic build) resolves its .so deps from the
                    // app-private bin dir.
                    put("LD_LIBRARY_PATH", EnvManager.binDir(this@AuroraService).absolutePath)
                    // App-owned settings injected into the backend.
                    put("AURORA_API_KEY", cfg.apiKey)
                    put("AURORA_BASE_URL", cfg.baseUrl)
                    put("AURORA_MODEL", cfg.model)
                }
                command(
                    listOf(
                        proot.absolutePath,
                        // -r (plain rootfs) instead of -R: old static proot
                        // builds reject -R; binds are passed explicitly.
                        "-r", rootfs.absolutePath,
                        "-b", "/dev",
                        "-b", "/proc",
                        "-b", "/sys",
                        // aurora lives beside proot in the app bin dir
                        // (proven execable — proot itself runs from there)
                        // and is bind-mounted to its canonical guest path.
                        "-b", "${aurora.absolutePath}:/usr/local/bin/aurora",
                        // Guest-side path! proot resolves the program inside
                        // the rootfs; a host absolute path would not exist
                        // in the guest namespace.
                        "/usr/local/bin/aurora",
                        "serve",
                        "--addr", "127.0.0.1:${EnvManager.AURORA_PORT}",
                        "--work", "/root/workspace",
                    )
                )
                redirectErrorStream(true)
            }
            // CWD inside the rootfs so proot can map it (no chdir warning).
            .directory(File(rootfs, "root/workspace"))
            .start()

        // Drain stdout/stderr so the pipe never blocks, keep a ring buffer.
        scope.launch {
            val input = process?.inputStream ?: return@launch
            input.bufferedReader().forEachLine { line -> appendLog(line) }
        }
    }

    private fun startWatchdog() {
        watchdog?.cancel()
        watchdog = scope.launch {
            while (isActive) {
                delay(5_000)
                val p = process
                if (p == null || !p.isAlive) {
                    restarts++
                    if (restarts > MAX_RESTARTS) {
                        appendLog("watchdog: giving up after $MAX_RESTARTS restarts")
                        break
                    }
                    appendLog("watchdog: process died, restarting ($restarts/$MAX_RESTARTS)")
                    spawnAurora()
                }
            }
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
