package dev.dungjax.ccc

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * Downloads and unpacks the clang toolchain pack (see scripts/build_toolchain.py).
 * Layout after install:  <filesDir>/toolchain/usr/{bin,lib,include,...}
 * The compiler sysroot is <filesDir>/toolchain (so sysroot/usr/... resolves).
 */
object Toolchain {
    const val DEFAULT_URL =
        "https://github.com/Dungjax/ccc/releases/download/toolchain/toolchain-aarch64.zip"

    fun root(ctx: Context) = File(ctx.filesDir, "toolchain")
    fun usr(ctx: Context) = File(root(ctx), "usr")
    fun clang(ctx: Context) = File(usr(ctx), "bin/clang")

    fun isInstalled(ctx: Context) = clang(ctx).let { it.isFile && it.canExecute() }

    @Throws(IOException::class)
    fun install(ctx: Context, url: String, log: (String) -> Unit) {
        val zip = File(ctx.cacheDir, "toolchain.zip")
        val staging = File(ctx.filesDir, "toolchain.new")
        staging.deleteRecursively()
        staging.mkdirs()

        log("Downloading $url\n")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        if (conn.responseCode != 200) {
            throw IOException("HTTP ${conn.responseCode} while downloading the toolchain (have you run the GitHub 'Toolchain' workflow?)")
        }
        val total = conn.contentLengthLong
        var done = 0L
        var lastPct = -1
        conn.inputStream.use { input ->
            zip.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct / 5 != lastPct / 5) {
                            lastPct = pct
                            log("  $pct% (${done shr 20} MB)\n")
                        }
                    }
                }
            }
        }

        log("Extracting archive...\n")
        val stagingCanon = staging.canonicalPath + File.separator
        ZipFile(zip).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                val target = File(staging, e.name)
                if (!target.canonicalPath.startsWith(stagingCanon)) {
                    throw IOException("Invalid path in ZIP archive: ${e.name}")
                }
                if (e.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    zf.getInputStream(e).use { i -> target.outputStream().use { o -> i.copyTo(o) } }
                }
            }
        }
        zip.delete()

        File(staging, "usr/bin").listFiles()?.forEach { it.setExecutable(true, false) }
        if (!File(staging, "usr/bin/clang").isFile) {
            staging.deleteRecursively()
            throw IOException("Toolchain archive does not contain usr/bin/clang")
        }

        root(ctx).deleteRecursively()
        if (!staging.renameTo(root(ctx))) throw IOException("Could not rename the toolchain directory")
        log("Toolchain installation complete.\n")
    }
}
