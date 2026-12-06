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

    /** Copies the SDL3 headers from the APK assets into app storage (once per APK update). */
    fun ensureHeaders(ctx: Context) {
        val stamp = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        val dir = includeDir(ctx)
        val marker = File(dir, ".stamp")
        if (marker.isFile && marker.readText() == stamp) return
        dir.deleteRecursively()
        dir.mkdirs()
        copyAssets(ctx, "sdl-include", dir)
        marker.writeText(stamp)
    }

    private fun copyAssets(ctx: Context, path: String, dest: File) {
        val children = ctx.assets.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            ctx.assets.open(path).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
        } else {
            dest.mkdirs()
            for (n in children) copyAssets(ctx, "$path/$n", File(dest, n))
        }
    }
}
