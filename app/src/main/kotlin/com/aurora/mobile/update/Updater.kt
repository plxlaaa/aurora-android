package com.aurora.mobile.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * In-app updater: checks GitHub Releases of the (public) aurora-android
 * repository, downloads the new APK into cacheDir and hands it to the
 * system package installer.
 */
object Updater {

    const val REPO = "plxlaaa/aurora-android"

    data class UpdateInfo(val version: String, val apkUrl: String, val notes: String)

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // APK download streams long
        .build()

    /** Returns an UpdateInfo when a release newer than [current] exists. */
    suspend fun check(current: String): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$REPO/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@use null
                val o = JSONObject(resp.body!!.string())
                val tag = o.optString("tag_name").removePrefix("v")
                if (!isNewer(tag, current)) return@use null
                val assets = o.optJSONArray("assets") ?: return@use null
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    if (name.endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url")
                        break
                    }
                }
                apkUrl?.let { UpdateInfo(tag, it, o.optString("body")) }
            }
        }.getOrNull()
    }

    /** Downloads the APK into cacheDir; returns the file for install(). */
    suspend fun download(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File? =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, "apk").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() } // keep cache clean
                val out = File(dir, "aurora-${info.version}.apk")
                val req = Request.Builder().url(info.apkUrl).build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code != 200) return@use null
                    val body = resp.body ?: return@use null
                    val total = body.contentLength()
                    body.byteStream().use { input ->
                        out.outputStream().use { output ->
                            val buf = ByteArray(64 shl 10)
                            var copied = 0L
                            var last = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                if (total > 0) {
                                    copied += n
                                    val pct = (copied * 100 / total).toInt()
                                    if (pct != last) {
                                        last = pct
                                        onProgress(pct)
                                    }
                                }
                            }
                        }
                    }
                }
                out.takeIf { it.length() > 0 }
            }.getOrNull()
        }

    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** Opens the system installer for the downloaded APK. */
    fun install(context: Context, apk: File) {
        val uri: Uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", apk
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /** Prompt the user to grant "install unknown apps" for this app. */
    fun requestInstallPermission(context: Context) {
        val intent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Segment-wise semver comparison; true when [candidate] > [current]. */
    fun isNewer(candidate: String, current: String): Boolean {
        val c = candidate.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val k = current.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(c.size, k.size)) {
            val a = c.getOrElse(i) { 0 }
            val b = k.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }
}
