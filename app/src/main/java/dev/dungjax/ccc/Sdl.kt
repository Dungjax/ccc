package dev.dungjax.ccc

import android.content.Context
import java.io.File

/** Helpers for SDL3 support: headers shipped in assets, native lib dir, source detection. */
object Sdl {
    private val includeRegex = Regex("""#\s*include\s*[<"]SDL3/""")

    fun isSdlSource(text: String) = includeRegex.containsMatchIn(text)

    fun includeDir(ctx: Context) = File(ctx.filesDir, "sdl-include")

    /** Directory containing libSDL3.so (extracted because useLegacyPackaging = true). */
    fun libDir(ctx: Context): String = ctx.applicationInfo.nativeLibraryDir

    fun hasLib(ctx: Context) = File(libDir(ctx), "libSDL3.so").isFile

    /**
     * Copies the SDL3 headers from the APK assets into app storage. Done on every SDL build
     * (a few hundred KB) so a stale or partial copy can never be used. Verifies each file and
     * returns a one-line summary for the build log.
     */
    fun ensureHeaders(ctx: Context): String {
        val dir = includeDir(ctx)
        dir.deleteRecursively()
        dir.mkdirs()
        val bad = ArrayList<String>()
        copyAssets(ctx, "sdl-include", dir, bad)
        val headers = File(dir, "SDL3").listFiles()?.filter { it.name.endsWith(".h") } ?: emptyList()
        fun size(n: String) = File(dir, "SDL3/$n").length()
        val ver = File(dir, "VERSION").takeIf { it.isFile }?.readText()?.trim() ?: "?"
        return "[SDL3 $ver: ${headers.size} header, render=${size("SDL_render.h")}B log=${size("SDL_log.h")}B " +
            "timer=${size("SDL_timer.h")}B" + (if (bad.isEmpty()) "" else ", ERROR: " + bad.joinToString()) + "]\n"
    }

    private fun copyAssets(ctx: Context, path: String, dest: File, bad: MutableList<String>) {
        val children = ctx.assets.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            val n = ctx.assets.open(path).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
            if (n <= 0L || dest.length() != n) bad += path
        } else {
            dest.mkdirs()
            for (n in children) copyAssets(ctx, "$path/$n", File(dest, n), bad)
        }
    }
}
