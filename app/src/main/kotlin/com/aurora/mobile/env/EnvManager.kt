package com.aurora.mobile.env

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Materializes the bundled Ubuntu environment from APK assets into the
 * app-private directory. Everything lives under filesDir, so uninstalling
 * the app removes the whole environment — nothing leaks into the system.
 */
object EnvManager {

    /** Bump when bundled assets change to force re-materialization. */
    const val ENV_VERSION = "1"

    const val AURORA_PORT = 8718
    const val AURORA_BASE_URL = "http://127.0.0.1:$AURORA_PORT"

    fun rootfsDir(ctx: Context): File = File(ctx.filesDir, "rootfs")
    fun binDir(ctx: Context): File = File(ctx.filesDir, "bin")
    fun prootBin(ctx: Context): File = File(binDir(ctx), "proot")
    fun auroraBin(ctx: Context): File = File(rootfsDir(ctx), "usr/local/bin/aurora")

    data class Progress(val stage: String, val percent: Int)

    /**
     * Ensures the environment is materialized. Safe to call on every launch:
     * a version marker short-circuits when the env is current.
     */
    fun ensureEnvironment(ctx: Context, onProgress: (Progress) -> Unit) {
        val prefs = ctx.getSharedPreferences("env", Context.MODE_PRIVATE)
        val current = prefs.getString("env_version", null)
        val rootfs = rootfsDir(ctx)
        if (current == ENV_VERSION && prootBin(ctx).exists() && auroraBin(ctx).exists()) {
            onProgress(Progress("Environment ready", 100))
            return
        }

        onProgress(Progress("Preparing directories", 5))
        binDir(ctx).deleteRecursively()
        binDir(ctx).mkdirs()
        rootfs.mkdirs()

        // 1. Extract Ubuntu rootfs (the heavy step).
        extractAsset(ctx, "assets/rootfs.tar.gz", rootfs, onProgress, 5, 75)

        // 2. Release proot (static binary) into the private bin dir.
        onProgress(Progress("Installing proot", 80))
        releaseAsset(ctx, "assets/proot-arm64", prootBin(ctx))

        // 3. Release the aurora server binary inside the rootfs.
        onProgress(Progress("Installing aurora", 88))
        releaseAsset(ctx, "assets/aurora-arm64", auroraBin(ctx))

        // 4. Workspace dir + root defaults.
        File(rootfs, "root/workspace").mkdirs()
        File(rootfs, "tmp").mkdirs()

        prefs.edit().putString("env_version", ENV_VERSION).apply()
        onProgress(Progress("Environment ready", 100))
    }

    /** Force re-materialization (used by "repair environment" in menu). */
    fun reset(ctx: Context) {
        ctx.getSharedPreferences("env", Context.MODE_PRIVATE).edit().clear().apply()
        rootfsDir(ctx).deleteRecursively()
        binDir(ctx).deleteRecursively()
    }

    private fun releaseAsset(ctx: Context, assetPath: String, target: File) {
        ctx.assets.open(assetPath).use { input ->
            target.outputStream().use { out -> input.copyTo(out) }
        }
        target.setExecutable(true, false)
        target.setReadable(true, false)
    }

    private fun extractAsset(
        ctx: Context,
        assetPath: String,
        targetDir: File,
        onProgress: (Progress) -> Unit,
        fromPercent: Int,
        toPercent: Int,
    ) {
        // Size hint for progress reporting.
        var totalBytes = -1L
        runCatching {
            ctx.assets.openFd(assetPath).use { totalBytes = it.length }
        }
        var copied = 0L
        var lastReported = -1

        // AGP decompresses .gz assets and renames foo.tar.gz -> foo.tar,
        // so the asset may exist under either name depending on the
        // build chain — try the exact name first, then without .gz.
        val raw = try {
            ctx.assets.open(assetPath)
        } catch (e: Exception) {
            ctx.assets.open(assetPath.removeSuffix(".gz"))
        }
        raw.use { stream0 ->
            // Sniff the gzip magic bytes and adapt.
            val buffered = stream0.buffered(1 shl 16)
            buffered.mark(2)
            val isGzip = buffered.read() == 0x1f && buffered.read() == 0x8b
            buffered.reset()
            val stream = if (isGzip) GZIPInputStream(buffered) else buffered
            stream.use { src ->
                TarArchiveInputStream(src).use { tar ->
                    while (true) {
                        val entry: TarArchiveEntry = tar.nextTarEntry ?: break
                        val outFile = File(targetDir, entry.name)
                        // Path traversal guard.
                        if (!outFile.canonicalPath.startsWith(targetDir.canonicalPath)) {
                            continue
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out -> tar.copyTo(out) }
                            // Preserve exec bits for binaries inside rootfs.
                            if (entry.mode and 0b001000000 != 0) {
                                outFile.setExecutable(true, false)
                            }
                        }
                        if (totalBytes > 0) {
                            copied += entry.size
                            val pct = (fromPercent + (copied * (toPercent - fromPercent) / totalBytes)).toInt()
                            if (pct != lastReported) {
                                lastReported = pct
                                onProgress(Progress("Extracting Ubuntu base", pct.coerceIn(fromPercent, toPercent)))
                            }
                        }
                    }
                }
            }
        }
    }
}
