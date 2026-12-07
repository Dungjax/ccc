package dev.dungjax.ccc

import android.content.Context
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class CompilerDiagnostic(
    val file: String,
    val line: Int,
    val column: Int,
    val severity: String,
    val message: String,
) {
    val isError: Boolean get() = severity == "error" || severity == "fatal error"
}

data class BuildOutcome(
    val binary: File?,
    val command: CommandOutcome,
    val diagnostics: List<CompilerDiagnostic>,
    val elapsedMillis: Long,
    val crashRuntimeEnabled: Boolean,
) {
    val succeeded: Boolean get() = binary != null && command.exitCode == 0
}

data class RunOutcome(
    val command: CommandOutcome,
    val marker: CrashMarker?,
    val category: ErrorCategory?,
    val elapsedMillis: Long,
)

data class CommandOutcome(
    val exitCode: Int?,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val manuallyStopped: Boolean = false,
    val launchError: String? = null,
) {
    fun logs(): String = buildString {
        append("=== stdout ===\n")
        append(stdout.ifBlank { "(empty)\n" })
        append("\n=== stderr ===\n")
        append(stderr.ifBlank { "(empty)\n" })
        if (launchError != null) append("\n=== launch error ===\n").append(launchError)
    }
}

/** Compiles a .cpp with the bundled clang and runs the result. Call from a background thread. */
class Runner(private val ctx: Context) {
    @Volatile
    private var current: Process? = null

    @Volatile
    var stopped = false
        private set

    private fun prepareEnv(pb: ProcessBuilder, extra: Map<String, String> = emptyMap()) {
        val usr = Toolchain.usr(ctx)
        val env = pb.environment()
        env["LD_LIBRARY_PATH"] = File(usr, "lib").path
        env["PATH"] = File(usr, "bin").path + ":" + (env["PATH"] ?: "/system/bin")
        env["TMPDIR"] = ctx.cacheDir.path
        env["HOME"] = ctx.filesDir.path
        for ((key, value) in extra) env[key] = value
    }

    fun stop() {
        stopped = true
        current?.destroyForcibly()
    }

    /**
     * Compiles the user source plus a small, cached crash-reporting object. The helper is
     * compiled separately as C++11, so a user's selected -std flag is not changed.
     */
    fun build(src: File, flags: String, sdl: Boolean, emit: (String) -> Unit): BuildOutcome {
        stopped = false
        val usr = Toolchain.usr(ctx)
        val runtimeObject = ensureCrashRuntime(emit)
        if (stopped) {
            return BuildOutcome(
                null,
                CommandOutcome(null, "", "", manuallyStopped = true),
                emptyList(),
                0L,
                false,
            )
        }
        val crashEnabled = runtimeObject != null
        if (!crashEnabled) {
            emit("[CCC: Could not compile the crash-reporting runtime; the program will still be compiled normally.]\n")
        }

        val extra = ArrayList<String>()
        val out: File
        if (sdl) {
            val headers = Sdl.ensureHeaders(ctx)
            emit(headers.summary)
            if (headers.errors.isNotEmpty()) {
                val reason = "SDL3 headers could not be prepared: " + headers.errors.joinToString("; ")
                emit("[Compilation not started: $reason]\n")
                return BuildOutcome(null, CommandOutcome(null, "", "", launchError = reason), emptyList(), 0L, crashEnabled)
            }
            val outDir = File(ctx.filesDir, "sdl").apply { mkdirs() }
            outDir.listFiles()?.forEach { it.delete() }
            out = File(outDir, "libapp" + System.currentTimeMillis() + ".so")
            extra += listOf("-shared", "-fPIC", "-isystem", Sdl.includeDir(ctx).path)
            // SDL3 no longer includes SDL_main.h from SDL.h. Without it, main() is not renamed to
            // SDL_main and Android cannot start the program, so add it when the source did not.
            val srcText = runCatching { src.readText() }.getOrDefault("")
            if (!Regex("""SDL_main\.h|SDL_MAIN_HANDLED|SDL_MAIN_USE_CALLBACKS""").containsMatchIn(srcText)) {
                extra += listOf("-include", "SDL3/SDL_main.h")
                emit("[CCC: added #include <SDL3/SDL_main.h> automatically so Android can find SDL_main]\n")
            }
        } else {
            val outDir = File(ctx.filesDir, "build").apply { mkdirs() }
            out = File(outDir, src.nameWithoutExtension.ifEmpty { "a" } + ".out")
            out.delete()
        }

        val cmd = compilerBase(usr)
        if (crashEnabled) {
            // Include minimal debug line tables and frame pointers for debuggerd where available.
            cmd += listOf("-g1", "-fno-omit-frame-pointer")
        }
        cmd += extra
        cmd += flags.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        cmd += src.path
        if (runtimeObject != null) cmd += runtimeObject.path
        if (sdl) {
            cmd += "-L" + Sdl.libDir(ctx)
            cmd += "-lSDL3"
        }
        cmd += "-o"
        cmd += out.path

        emit("$ " + cmd.joinToString(" ") {
            if (it.startsWith(ctx.filesDir.path)) it.removePrefix(ctx.filesDir.path + "/") else it
        } + "\n")

        val t0 = System.currentTimeMillis()
        val result = execute(cmd, null, 120, src.parentFile, emptyMap(), emit)
        val elapsed = System.currentTimeMillis() - t0
        if (result.timedOut) emit("\n[Compiler timeout: timed out after 120 seconds and was stopped]\n")
        if (result.manuallyStopped) emit("\n[Compilation stopped by user]\n")
        if (result.launchError != null) emit("[Could not launch clang: ${result.launchError}]\n")

        val diagnostics = parseDiagnostics(result.stdout + "\n" + result.stderr)
        val errorCount = diagnostics.count { it.isError }
        val warningCount = diagnostics.count { it.severity == "warning" }
        if (errorCount > 0 || warningCount > 0) {
            emit("[Clang diagnostics: $errorCount error(s), $warningCount warning(s)]\n")
        }
        var finalResult = result
        val binary = if (result.exitCode == 0 && !result.timedOut && !result.manuallyStopped && out.isFile &&
            sdl && !exportsSdlMain(out)
        ) {
            val reason = "The library does not export SDL_main, so Android cannot start it. " +
                "Add #include <SDL3/SDL_main.h> to the file that defines main() (and keep main's " +
                "signature as int main(int argc, char* argv[]))."
            emit("[Compilation failed: $reason]\n")
            out.delete()
            finalResult = result.copy(launchError = reason)
            null
        } else if (result.exitCode == 0 && !result.timedOut && !result.manuallyStopped && out.isFile) {
            out.setExecutable(true, false)
            emit("[Compilation succeeded, $elapsed ms]\n")
            out
        } else {
            if (result.exitCode == 0 && !result.timedOut && !result.manuallyStopped) {
                emit("[Compilation failed: Clang exited normally but did not produce ${out.name}]\n")
            } else {
                emit("[Compilation failed, exit code ${result.exitCode ?: "unknown"}]\n")
            }
            null
        }
        return BuildOutcome(binary, finalResult, diagnostics, elapsed, crashEnabled)
    }

    /** True if the shared library's dynamic symbol names include SDL_main (the entry SDL's Java side looks up). */
    private fun exportsSdlMain(lib: File): Boolean {
        val bytes = try { lib.readBytes() } catch (_: java.io.IOException) { return true } // can't tell: don't block
        val needle = "\u0000SDL_main\u0000".toByteArray(Charsets.ISO_8859_1)
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun compilerBase(usr: File): ArrayList<String> {
        val cmd = ArrayList<String>()
        cmd += File(usr, "bin/clang").path
        cmd += "--driver-mode=g++"
        cmd += "--target=aarch64-linux-android24"
        cmd += "--sysroot=" + Toolchain.root(ctx).path
        // The Termux sysroot has no libc/libm/libdl stubs; link against the device's bionic.
        cmd += "-L/system/lib64"
        cmd += "-L" + File(usr, "lib").path
        cmd += "-isystem"
        cmd += File(usr, "include/c++/v1").path
        return cmd
    }

    private fun ensureCrashRuntime(emit: (String) -> Unit): File? {
        val usr = Toolchain.usr(ctx)
        val dir = File(ctx.cacheDir, "ccc-crash-runtime").apply { mkdirs() }
        val source = File(dir, "ccc_crash_runtime.cpp")
        val objectFile = File(dir, "ccc_crash_runtime.o")
        val version = File(dir, "runtime-version")
        try {
            if (version.takeIf { it.isFile }?.readText() != CRASH_RUNTIME_VERSION) {
                source.delete()
                objectFile.delete()
                version.writeText(CRASH_RUNTIME_VERSION)
            }
            if (!source.isFile || source.length() == 0L) {
                ctx.assets.open("ccc_crash_runtime.cpp").use { input ->
                    source.outputStream().use { output -> input.copyTo(output) }
                }
            }
            if (objectFile.isFile && objectFile.length() > 0L) return objectFile

            emit("[CCC: Preparing the crash-reporting runtime...]\n")
            val cmd = compilerBase(usr)
            cmd += listOf(
                "-std=c++11",
                "-O1",
                "-g1",
                "-fPIC",
                "-fno-omit-frame-pointer",
                "-c",
                source.path,
                "-o",
                objectFile.path,
            )
            val result = execute(cmd, null, 60, dir, emptyMap(), emit)
            if (result.exitCode == 0 && objectFile.isFile && objectFile.length() > 0L) {
                emit("[CCC: Crash-reporting runtime is ready]\n")
                return objectFile
            }
            emit("[CCC: Crash-reporting runtime unavailable: ${result.stderr.ifBlank { result.stdout }.take(2000)}]\n")
            objectFile.delete()
            return null
        } catch (e: Exception) {
            emit("[CCC: Could not prepare the crash-reporting runtime: ${e.message}]\n")
            return null
        }
    }

    fun run(bin: File, stdin: String, timeoutSec: Long, emit: (String) -> Unit): RunOutcome {
        stopped = false
        emit("--- run ---\n")
        val markerFile = File(
            ctx.cacheDir,
            "ccc-run-${System.currentTimeMillis()}-${Thread.currentThread().id}.marker",
        )
        markerFile.delete()
        val t0 = System.currentTimeMillis()
        val result = execute(
            listOf(bin.path),
            stdin,
            timeoutSec,
            bin.parentFile,
            mapOf("CCC_CRASH_FILE" to markerFile.absolutePath),
            emit,
        )
        val elapsed = System.currentTimeMillis() - t0
        val marker = CrashMarker.read(markerFile) ?: CrashMarker.parseText(result.stderr)
        markerFile.delete()

        val category = when {
            marker?.kind == "UNHANDLED_EXCEPTION" -> ErrorCategory.UNHANDLED_EXCEPTION
            marker?.kind == "TERMINATE" -> ErrorCategory.TERMINATE
            marker?.kind == "SIGNAL" -> ErrorCategory.NATIVE_CRASH
            result.timedOut -> ErrorCategory.TIMEOUT
            result.manuallyStopped -> ErrorCategory.STOPPED
            result.exitCode != null && result.exitCode != 0 -> ErrorCategory.RUNTIME_ERROR
            result.launchError != null -> ErrorCategory.RUNTIME_ERROR
            else -> null
        }

        when (category) {
            ErrorCategory.TIMEOUT -> emit("\n[Timeout: the program exceeded the $timeoutSec-second limit and was stopped]\n")
            ErrorCategory.STOPPED -> emit("\n[Program stopped by user]\n")
            ErrorCategory.NATIVE_CRASH -> emit("\n[Native crash: ${signalName(marker?.signal ?: -1)}]\n")
            ErrorCategory.UNHANDLED_EXCEPTION -> emit("\n[Unhandled C++ exception: ${marker?.detail.orEmpty()}]\n")
            ErrorCategory.TERMINATE -> emit("\n[std::terminate(): ${marker?.detail.orEmpty()}]\n")
            ErrorCategory.RUNTIME_ERROR -> {
                val code = result.exitCode
                if (result.launchError != null) {
                    emit("\n[Could not start the program: ${result.launchError}]\n")
                } else {
                    emit("\n[Runtime error: exit code ${code ?: "unknown"}]\n")
                    // The JVM reports death-by-signal as 128 + signal. Without a marker this is a
                    // signal CCC does not hook (e.g. SIGKILL from the low-memory killer).
                    if (code != null && code in 129..159) {
                        val sig = code - 128
                        emit("[The process was probably terminated by ${signalName(sig)}" +
                            (if (sig == 9) ", possibly killed by Android because of memory pressure" else "") + "]\n")
                    }
                }
            }
            else -> Unit
        }
        emit("[Finished, exit code ${result.exitCode ?: "unknown"}, $elapsed ms]\n")
        return RunOutcome(result, marker, category, elapsed)
    }

    private fun execute(
        cmd: List<String>,
        stdin: String?,
        timeoutSec: Long,
        dir: File?,
        extraEnv: Map<String, String>,
        emit: (String) -> Unit,
    ): CommandOutcome {
        // `stopped` is reset by build()/run(), not here, so a Stop pressed before this process
        // starts (for example while the crash runtime is compiling) is not lost.
        val pb = ProcessBuilder(cmd).redirectErrorStream(false)
        dir?.let { pb.directory(it) }
        prepareEnv(pb, extraEnv)
        val process = try {
            pb.start()
        } catch (e: Exception) {
            return CommandOutcome(null, "", "", launchError = e.message ?: e.javaClass.simpleName)
        }
        current = process
        if (stopped) process.destroyForcibly()

        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val outReader = readerThread(process.inputStream, stdout, "ccc-stdout", emit)
        val errReader = readerThread(process.errorStream, stderr, "ccc-stderr", emit)
        outReader.start()
        errReader.start()

        // Written on a separate thread: a program that never reads stdin would otherwise block
        // this thread once the pipe buffer fills, and the timeout below would never be reached.
        Thread({
            try {
                process.outputStream.use { stream ->
                    if (stdin != null) stream.write(stdin.toByteArray(Charsets.UTF_8))
                }
            } catch (_: java.io.IOException) {
                // Programs that do not read stdin may close the pipe; execution continues normally.
            }
        }, "ccc-stdin").apply { isDaemon = true }.start()

        val finished = try {
            process.waitFor(timeoutSec.coerceAtLeast(1L), TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished && !stopped) {
            process.destroyForcibly()
            try {
                process.waitFor(2, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        if (stopped && process.isAlive) process.destroyForcibly()

        try { outReader.join(2000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        try { errReader.join(2000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        current = null

        val timedOut = !finished && !stopped
        return CommandOutcome(
            exitCode = if (process.isAlive) null else runCatching { process.exitValue() }.getOrNull(),
            stdout = stdout.toString(),
            stderr = stderr.toString(),
            timedOut = timedOut,
            manuallyStopped = stopped,
        )
    }

    private fun readerThread(
        input: java.io.InputStream,
        target: StringBuilder,
        name: String,
        emit: (String) -> Unit,
    ) = Thread({
        try {
            InputStreamReader(input, Charsets.UTF_8).use { reader ->
                val buffer = CharArray(2048)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    val chunk = String(buffer, 0, count)
                    emit(chunk)
                    synchronized(target) {
                        if (target.length < MAX_CAPTURE_CHARS) {
                            val available = MAX_CAPTURE_CHARS - target.length
                            target.append(chunk.take(available))
                            if (chunk.length > available) target.append("\n[CCC: captured output truncated]\n")
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }, name).apply { isDaemon = true }

    private fun parseDiagnostics(text: String): List<CompilerDiagnostic> {
        val pattern = Regex("""^(.+?):(\d+):(\d+):\s+(fatal error|error|warning|note):\s+(.*)$""")
        return text.lineSequence().mapNotNull { line ->
            val match = pattern.find(line.trimEnd()) ?: return@mapNotNull null
            CompilerDiagnostic(
                file = match.groupValues[1],
                line = match.groupValues[2].toIntOrNull() ?: 0,
                column = match.groupValues[3].toIntOrNull() ?: 0,
                severity = match.groupValues[4],
                message = match.groupValues[5],
            )
        }.toList()
    }

    companion object {
        private const val MAX_CAPTURE_CHARS = 256 * 1024
        private const val CRASH_RUNTIME_VERSION = "1"
    }
}
