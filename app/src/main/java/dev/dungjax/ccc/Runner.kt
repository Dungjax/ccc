package dev.dungjax.ccc

import android.content.Context
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/** Compiles a .cpp with the bundled clang and runs the result. Call from a background thread. */
class Runner(private val ctx: Context) {
    @Volatile
    private var current: Process? = null

    @Volatile
    var stopped = false
        private set

    private fun prepareEnv(pb: ProcessBuilder) {
        val usr = Toolchain.usr(ctx)
        val env = pb.environment()
        env["LD_LIBRARY_PATH"] = File(usr, "lib").path
        env["PATH"] = File(usr, "bin").path + ":" + (env["PATH"] ?: "/system/bin")
        env["TMPDIR"] = ctx.cacheDir.path
        env["HOME"] = ctx.filesDir.path
    }

    fun stop() {
        stopped = true
        current?.destroyForcibly()
    }

    /**
     * Compiles [src]. Normal mode builds an executable; [sdl] mode builds a shared library
     * linked against libSDL3.so, to be hosted by SDLAppActivity.
     * Returns the output file, or null if compilation failed.
     */
    fun build(src: File, flags: String, sdl: Boolean, emit: (String) -> Unit): File? {
        val usr = Toolchain.usr(ctx)
        val extra = ArrayList<String>()
        val out: File
        if (sdl) {
            emit(Sdl.ensureHeaders(ctx))
            val outDir = File(ctx.filesDir, "sdl").apply { mkdirs() }
            outDir.listFiles()?.forEach { it.delete() }
            out = File(outDir, "libapp" + System.currentTimeMillis() + ".so")
            extra += listOf("-shared", "-fPIC", "-isystem", Sdl.includeDir(ctx).path)
        } else {
            val outDir = File(ctx.filesDir, "build").apply { mkdirs() }
            out = File(outDir, src.nameWithoutExtension.ifEmpty { "a" } + ".out")
            out.delete()
        }

        val cmd = ArrayList<String>()
        cmd += File(usr, "bin/clang").path
        cmd += "--driver-mode=g++"
        cmd += "--target=aarch64-linux-android24"
        cmd += "--sysroot=" + Toolchain.root(ctx).path
        // The Termux sysroot has no libc/libm/libdl stubs; link against the device's own bionic.
        cmd += "-L/system/lib64"
        cmd += "-L" + File(usr, "lib").path
        cmd += "-isystem"
        cmd += File(usr, "include/c++/v1").path
        cmd += extra
        cmd += flags.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        cmd += src.path
        if (sdl) {
            cmd += "-L" + Sdl.libDir(ctx)
            cmd += "-lSDL3"
        }
        cmd += "-o"
        cmd += out.path

        emit("$ " + cmd.joinToString(" ") { if (it.startsWith(ctx.filesDir.path)) it.removePrefix(ctx.filesDir.path + "/") else it } + "\n")
        val t0 = System.currentTimeMillis()
        val code = exec(cmd, null, 120, src.parentFile, emit)
        val ms = System.currentTimeMillis() - t0
        return if (code == 0 && out.isFile) {
            out.setExecutable(true, false)
            emit("[Biên dịch xong, $ms ms]\n")
            out
        } else {
            emit("[Biên dịch thất bại, mã $code]\n")
            null
        }
    }

    fun run(bin: File, stdin: String, timeoutSec: Long, emit: (String) -> Unit) {
        emit("--- chạy ---\n")
        val t0 = System.currentTimeMillis()
        val code = exec(listOf(bin.path), stdin, timeoutSec, bin.parentFile, emit)
        val ms = System.currentTimeMillis() - t0
        emit("\n[Kết thúc, mã $code, $ms ms]\n")
    }

    private fun exec(
        cmd: List<String>,
        stdin: String?,
        timeoutSec: Long,
        dir: File?,
        emit: (String) -> Unit,
    ): Int {
        stopped = false
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        dir?.let { pb.directory(it) }
        prepareEnv(pb)
        val p = try {
            pb.start()
        } catch (e: Exception) {
            emit("Không chạy được tiến trình: ${e.message}\n")
            return -1
        }
        current = p

        val reader = Thread {
            try {
                val r = InputStreamReader(p.inputStream, Charsets.UTF_8)
                val buf = CharArray(2048)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    emit(String(buf, 0, n))
                }
            } catch (_: Exception) {
            }
        }
        reader.start()

        try {
            p.outputStream.use { os -> if (stdin != null) os.write(stdin.toByteArray()) }
        } catch (_: Exception) {
        }

        val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            p.destroyForcibly()
            emit("\n[Quá thời gian $timeoutSec giây, đã dừng]\n")
        }
        reader.join(2000)
        current = null
        return if (stopped) -2 else if (finished) p.exitValue() else -3
    }
}
