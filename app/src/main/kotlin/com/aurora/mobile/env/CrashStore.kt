package com.aurora.mobile.env

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date

/**
 * Persists uncaught crash stack traces into filesDir/crash.log so a crash
 * on the device can be triaged from the in-app Environment log after the
 * app restarts (no adb/logcat needed).
 */
object CrashStore {

    private const val MAX_LINES = 120
    private const val FILE = "crash.log"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date())
                val block = buildString {
                    appendLine("--- CRASH $ts (${thread.name}) ---")
                    appendLine("${e.javaClass.name}: ${e.message}")
                    appendLine(e.stackTraceToString().take(2500))
                }
                synchronized(FILE) {
                    val f = File(appContext.filesDir, FILE)
                    val old = if (f.exists()) f.readText() else ""
                    val combined = (old + "\n" + block).lines().takeLast(MAX_LINES).joinToString("\n")
                    f.writeText(combined)
                }
            }
            previous?.uncaughtException(thread, e)
        }
    }

    fun snapshot(context: Context): List<String> {
        val f = File(context.filesDir, FILE)
        return if (f.exists()) f.readLines().takeLast(100) else emptyList()
    }
}
