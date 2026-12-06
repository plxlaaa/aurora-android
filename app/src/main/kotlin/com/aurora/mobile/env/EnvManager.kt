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
    const val ENV_VERSION = "5"

    const val AURORA_PORT = 8718
    const val AURORA_BASE_URL = "http://127.0.0.1:$AURORA_PORT"

    fun rootfsDir(ctx: Context): File = File(ctx.filesDir, "rootfs")
    fun binDir(ctx: Context): File = File(ctx.filesDir, "bin")
    fun prootBin(ctx: Context): File = File(binDir(ctx), "proot")

    /**
     * The aurora binary lives next to proot in the app-private bin dir
     * (exec semantics identical to proot itself) and is bind-mounted into
     * the guest at /usr/local/bin/aurora at spawn time — files deep inside
     * the extracted rootfs have shown Permission denied on execve on
     * some devices.
     */
    fun auroraBin(ctx: Context): File = File(binDir(ctx), "aurora")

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
        extractStream(openRootfsStream(ctx), rootfs, onProgress, 5, 75)

        // 2. Release proot (Termux-maintained 5.1.107, built for Android
        // bionic) plus its runtime libraries into the private bin dir.
        onProgress(Progress("Installing proot", 80))
        releaseAsset(ctx, "proot-arm64", prootBin(ctx))
        releaseAsset(ctx, "libtalloc.so.2", File(binDir(ctx), "libtalloc.so.2"))
        releaseAsset(ctx, "libandroid-shmem.so", File(binDir(ctx), "libandroid-shmem.so"))
        releaseCaBundle(ctx)

        // 3. Release the aurora server binary next to proot; it is bind
        // mounted into the guest at spawn time.
        onProgress(Progress("Installing aurora", 88))
        releaseAsset(ctx, "aurora-arm64", auroraBin(ctx))

        // 4. Workspace dir + root defaults.
        File(rootfs, "root/workspace").mkdirs()
        File(rootfs, "tmp").mkdirs()

        // 5. DNS + CA certificates: Android has no /etc/resolv.conf for
        // proot to bind, and ubuntu-base ships no CA bundle — without
        // both, the guest can neither resolve nor trust API domains.
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/resolv.conf").writeText(
            "nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 8.8.8.8\n"
        )
        val caDir = File(rootfs, "etc/ssl/certs")
        caDir.mkdirs()
        releaseAsset(ctx, "ca-bundle.pem", File(caDir, "ca-certificates.crt"))

        prefs.edit().putString("env_version", ENV_VERSION).apply()
        onProgress(Progress("Environment ready", 100))
    }

    /** Force re-materialization (used by "repair environment" in menu). */
    fun reset(ctx: Context) {
        ctx.getSharedPreferences("env", Context.MODE_PRIVATE).edit().clear().apply()
        rootfsDir(ctx).deleteRecursively()
        binDir(ctx).deleteRecursively()
    }

    /**
     * Re-release the bin-dir binaries without touching the rootfs (fast
     * self-heal path for upgrades / interrupted materializations).
     */
    fun reReleaseBins(ctx: Context) {
        binDir(ctx).mkdirs()
        releaseAsset(ctx, "proot-arm64", prootBin(ctx))
        releaseAsset(ctx, "aurora-arm64", auroraBin(ctx))
        releaseAsset(ctx, "libtalloc.so.2", File(binDir(ctx), "libtalloc.so.2"))
        releaseAsset(ctx, "libandroid-shmem.so", File(binDir(ctx), "libandroid-shmem.so"))
        releaseCaBundle(ctx)
    }

    /**
     * CA bundle for the native exec mode: Go's crypto/x509 does not know
     * Android's /system/etc/security/cacerts path, so a bare static binary
     * would fail every TLS handshake with "certificate signed by unknown
     * authority". The service points SSL_CERT_FILE at this copy.
     */
    fun caBundleBin(ctx: Context): File = File(binDir(ctx), "ca-bundle.pem")

    fun releaseCaBundle(ctx: Context) {
        releaseAsset(ctx, "ca-bundle.pem", caBundleBin(ctx))
    }

    /** Fallback exec layout: aurora inside the rootfs (guest-local path). */
    fun ensureAuroraInRootfs(ctx: Context) {
        val f = File(rootfsDir(ctx), "usr/local/bin/aurora")
        f.parentFile?.mkdirs()
        releaseAsset(ctx, "aurora-arm64", f)
    }

    private fun releaseAsset(ctx: Context, assetPath: String, target: File) {
        ctx.assets.open(assetPath).use { input ->
            target.outputStream().use { out -> input.copyTo(out) }
        }
        target.setExecutable(true, true)
        target.setReadable(true, true)
    }

    /**
     * Rootfs is shipped as split chunks (rootfs.bin.00, .01, …) at the
     * assets root: single 75MB APK entries have shown AssetManager.open()
     * failures on some OEM ROMs; chunks of ~48MB are safe everywhere.
     * NOTE: AssetManager paths are relative to the assets root — no
     * "assets/" prefix (that's the APK zip folder name, not the namespace).
     */
    private fun openRootfsStream(ctx: Context): java.io.InputStream {
        val names = ctx.assets.list("")
            ?.filter { it.startsWith("rootfs.bin.") }
            ?.sorted()
            ?: emptyList()
        if (names.isEmpty()) {
            val listing = ctx.assets.list("")?.joinToString(",")
            throw java.io.FileNotFoundException(
                "no rootfs.bin.* chunks found (root: ${listing?.take(300) ?: "none"})"
            )
        }
        val streams = names.map { ctx.assets.open(it) }
        return java.io.SequenceInputStream(java.util.Collections.enumeration(streams))
    }

    private fun extractStream(
        source: java.io.InputStream,
        targetDir: File,
        onProgress: (Progress) -> Unit,
        fromPercent: Int,
        toPercent: Int,
    ) {
        var copied = 0L
        var lastReported = -1

        source.use { stream0 ->
            // The concatenated stream is the original gzip payload; sniff
            // magic bytes to stay robust if it ships as plain tar.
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
                        // Coarse progress: +1% per 1.2MB of tar payload.
                        copied += entry.size
                        val pct = fromPercent + (copied / 1_200_000L).toInt()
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
