package dev.dungjax.ccc

import android.content.Context
import java.io.File
import java.io.IOException

/** Helpers for SDL3 support: headers shipped in assets, native lib dir, source detection. */
object Sdl {
    private val includeRegex = Regex("""#\s*include\s*[<"]SDL3/""")

    fun isSdlSource(text: String) = includeRegex.containsMatchIn(text)

    fun includeDir(ctx: Context) = File(ctx.filesDir, "sdl-include")

    /** Directory containing libSDL3.so (extracted because useLegacyPackaging = true). */
    fun libDir(ctx: Context): String = ctx.applicationInfo.nativeLibraryDir

    fun hasLib(ctx: Context) = File(libDir(ctx), "libSDL3.so").isFile

    class HeaderResult(val summary: String, val errors: List<String>)

    /**
     * Copies the SDL3 headers from the APK assets into app storage. Done on every SDL build
     * (a few hundred KB) so a stale or partial copy can never be used. Verifies each file and
     * returns a one-line summary for the build log plus any problems found; callers must not
     * compile against the headers when [HeaderResult.errors] is non-empty.
     */
    fun ensureHeaders(ctx: Context): HeaderResult {
        val dir = includeDir(ctx)
        val bad = ArrayList<String>()
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.isDirectory) bad += "cannot create ${dir.path}"
        if (bad.isEmpty()) {
            try {
                copyAssets(ctx, "sdl-include", dir, bad)
            } catch (e: IOException) {
                bad += "sdl-include (${e.message ?: e.javaClass.simpleName})"
            }
        }
        val headers = File(dir, "SDL3").listFiles()?.filter { it.name.endsWith(".h") } ?: emptyList()
        if (bad.isEmpty() && headers.isEmpty()) bad += "no SDL3 headers found in the APK"
        fun size(n: String) = File(dir, "SDL3/$n").length()
        val ver = runCatching { File(dir, "VERSION").takeIf { it.isFile }?.readText()?.trim() }.getOrNull() ?: "?"
        val summary = "[SDL3 $ver: ${headers.size} header, render=${size("SDL_render.h")}B log=${size("SDL_log.h")}B " +
            "timer=${size("SDL_timer.h")}B" + (if (bad.isEmpty()) "" else ", ERROR: " + bad.joinToString()) + "]\n"
        return HeaderResult(summary, bad)
    }

    private fun copyAssets(ctx: Context, path: String, dest: File, bad: MutableList<String>) {
        val children = ctx.assets.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            try {
                val n = ctx.assets.open(path).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                if (n <= 0L || dest.length() != n) bad += path
            } catch (e: IOException) {
                // Keep going so the log lists every file that failed, not just the first.
                bad += "$path (${e.message ?: e.javaClass.simpleName})"
            }
        } else {
            dest.mkdirs()
            for (n in children) copyAssets(ctx, "$path/$n", File(dest, n), bad)
        }
    }
}
