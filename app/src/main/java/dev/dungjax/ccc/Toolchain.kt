package dev.dungjax.ccc

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.zip.ZipException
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
        val parsed = try {
            URL(url.trim())
        } catch (e: MalformedURLException) {
            throw IOException("The toolchain URL is not valid (${e.message}). Check Build settings.", e)
        }
        if (parsed.protocol != "https" && parsed.protocol != "http") {
            throw IOException("The toolchain URL must start with https:// (got \"${parsed.protocol}:\"). Check Build settings.")
        }

        val zip = File(ctx.cacheDir, "toolchain.zip")
        val staging = File(ctx.filesDir, "toolchain.new")
        try {
            staging.deleteRecursively()
            zip.delete()
            if (!staging.mkdirs() && !staging.isDirectory) {
                throw IOException("Could not create the staging folder ${staging.path}")
            }
            download(ctx, parsed, zip, log)
            extract(zip, staging, log)
            swapIn(ctx, staging)
            log("Toolchain installation complete.\n")
        } catch (e: UnknownHostException) {
            throw IOException("Could not reach ${e.message ?: parsed.host}. Check your Internet connection.", e)
        } catch (e: SocketTimeoutException) {
            throw IOException("The connection timed out. Check your Internet connection and try again.", e)
        } catch (e: ZipException) {
            throw IOException(
                "The downloaded file is not a valid ZIP archive (${e.message}). The download may be " +
                    "incomplete, or the URL may not point to a toolchain package.",
                e,
            )
        } finally {
            // Success or failure, never leave the archive or a half-extracted tree taking up space.
            zip.delete()
            staging.deleteRecursively()
        }
    }

    private fun download(ctx: Context, url: URL, zip: File, log: (String) -> Unit) {
        log("Downloading $url\n")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code != 200) {
                val hint = if (code == 404) " (have you run the GitHub 'Toolchain' workflow?)" else ""
                throw IOException("HTTP $code while downloading the toolchain$hint")
            }
            val total = conn.contentLengthLong
            if (total > 0) {
                // The archive is stored once as a zip and once extracted; extracted size is typically 2-3x.
                val needed = total * 3
                val free = ctx.filesDir.usableSpace
                if (free in 1 until needed) {
                    throw IOException(
                        "Not enough free storage: about ${needed shr 20} MB is needed, ${free shr 20} MB is available.",
                    )
                }
            }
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
            if (total > 0 && done != total) {
                throw IOException("The download was incomplete ($done of $total bytes). Try again.")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun extract(zip: File, staging: File, log: (String) -> Unit) {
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
        File(staging, "usr/bin").listFiles()?.forEach { it.setExecutable(true, false) }
        val clang = File(staging, "usr/bin/clang")
        if (!clang.isFile) throw IOException("Toolchain archive does not contain usr/bin/clang")
        if (!clang.canExecute()) throw IOException("The toolchain's clang binary could not be made executable")
    }

    /** Swaps [staging] in, keeping the previous toolchain until the new one is in place. */
    private fun swapIn(ctx: Context, staging: File) {
        val root = root(ctx)
        val backup = File(ctx.filesDir, "toolchain.old")
        backup.deleteRecursively()
        if (root.exists() && !root.renameTo(backup)) {
            throw IOException("Could not replace the existing toolchain (is it in use?)")
        }
        if (!staging.renameTo(root)) {
            if (backup.exists() && !backup.renameTo(root)) {
                throw IOException("Could not install the new toolchain, and could not restore the previous one")
            }
            throw IOException("Could not move the new toolchain into place; the previous one was kept")
        }
        backup.deleteRecursively()
    }
}
