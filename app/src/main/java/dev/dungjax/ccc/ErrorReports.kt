package dev.dungjax.ccc

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class ErrorCategory(val title: String, val beginnerHint: String) {
    COMPILATION_ERROR("Compile Error", "Clang could not build this source file. Check the highlighted file, line and column."),
    RUNTIME_ERROR("Runtime Error", "The program started but exited with a non-zero status."),
    UNHANDLED_EXCEPTION("Unhandled C++ Exception", "A C++ exception escaped without being caught. Check the exception message and the call path."),
    TERMINATE("std::terminate()", "The program called std::terminate(), or a termination handler was invoked."),
    NATIVE_CRASH("Native Crash", "The process received a fatal native signal. The report may not contain a stack trace."),
    TIMEOUT("Timeout", "The compiler or program exceeded its configured time limit and was stopped."),
    STOPPED("Manually Stopped", "The program was stopped by the user."),
    SDL_PROCESS_LOST("SDL Process Ended Unexpectedly", "The separate SDL process ended without reporting a normal Back-button exit."),
    APP_CRASH("CCC Runtime Error", "An Android/Kotlin exception occurred inside CCC.")
}

data class ErrorReport(
    val id: String,
    val category: ErrorCategory,
    val timestampMillis: Long,
    val program: String,
    val stage: String,
    val message: String,
    val exitCode: Int? = null,
    val signal: Int? = null,
    val stackTrace: String = "",
    val logs: String = "",
    val environment: String = "",
) {
    fun toText(): String = buildString {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)
            .format(Date(timestampMillis))
        append("CCC ERROR REPORT\n")
        append("Category: ").append(category.title).append('\n')
        append("Time: ").append(date).append('\n')
        append("Program: ").append(program).append('\n')
        append("Stage: ").append(stage).append('\n')
        append("Message: ").append(message).append('\n')
        append("Explanation: ").append(category.beginnerHint).append('\n')
        if (exitCode != null) append("Exit code: ").append(exitCode).append('\n')
        if (signal != null) append("Signal: ").append(signal).append(" (")
            .append(signalName(signal)).append(")\n")
        append("\nEnvironment\n").append(environment.ifBlank { "Not available" }).append('\n')
        if (stackTrace.isNotBlank()) {
            append("\nBacktrace / Java stack trace\n").append(stackTrace).append('\n')
        } else {
            append("\nBacktrace\nNot available. Android may have produced a debuggerd tombstone, ")
            append("but ordinary apps generally cannot read /data/tombstones.\n")
        }
        append("\nLogs\n").append(logs.ifBlank { "No additional logs captured." })
    }
}

class ErrorReportStore(context: Context) {
    private val directory = File(context.applicationContext.filesDir, "error-reports")

    /** Persists [report]. Throws [IOException] if it cannot be written; callers decide how to surface that. */
    @Throws(IOException::class)
    fun save(report: ErrorReport): ErrorReport {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create ${directory.path}")
        }
        val bounded = report.copy(
            logs = report.logs.takeLast(MAX_LOG_CHARS),
            stackTrace = report.stackTrace.takeLast(MAX_STACK_CHARS),
        )
        val json = JSONObject()
            .put("id", bounded.id)
            .put("category", bounded.category.name)
            .put("timestampMillis", bounded.timestampMillis)
            .put("program", bounded.program)
            .put("stage", bounded.stage)
            .put("message", bounded.message)
            .put("exitCode", bounded.exitCode ?: JSONObject.NULL)
            .put("signal", bounded.signal ?: JSONObject.NULL)
            .put("stackTrace", bounded.stackTrace)
            .put("logs", bounded.logs)
            .put("environment", bounded.environment)

        val target = File(directory, "${bounded.id}.json")
        val temporary = File(directory, "${bounded.id}.tmp")
        try {
            temporary.writeText(json.toString(2), Charsets.UTF_8)
            if (!temporary.renameTo(target)) temporary.copyTo(target, overwrite = true)
        } finally {
            // Never leave a half-written temp file behind (no-op after a successful rename).
            temporary.delete()
        }
        // The report is already stored; a housekeeping failure must not make the save look failed.
        runCatching { cleanup() }
        return bounded
    }

    fun list(): List<ErrorReport> {
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles()
            ?.filter { it.isFile && it.extension == "json" }
            ?.mapNotNull { file ->
                try {
                    val j = JSONObject(file.readText(Charsets.UTF_8))
                    val category = runCatching {
                        ErrorCategory.valueOf(j.optString("category"))
                    }.getOrNull() ?: return@mapNotNull null
                    ErrorReport(
                        id = j.optString("id", file.nameWithoutExtension),
                        category = category,
                        timestampMillis = j.optLong("timestampMillis", file.lastModified()),
                        program = j.optString("program", "unknown"),
                        stage = j.optString("stage", "unknown"),
                        message = j.optString("message", ""),
                        exitCode = j.opt("exitCode")?.let { if (it == JSONObject.NULL) null else (it as? Number)?.toInt() },
                        signal = j.opt("signal")?.let { if (it == JSONObject.NULL) null else (it as? Number)?.toInt() },
                        stackTrace = j.optString("stackTrace", ""),
                        logs = j.optString("logs", ""),
                        environment = j.optString("environment", ""),
                    )
                } catch (_: Exception) {
                    null
                }
            }
            ?.sortedByDescending { it.timestampMillis }
            ?: emptyList()
    }

    fun delete(report: ErrorReport) {
        File(directory, "${report.id}.json").delete()
    }

    fun deleteAll() {
        directory.listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    fun cleanup() {
        val all = directory.listFiles() ?: return
        val now = System.currentTimeMillis()
        // Temp files left by a save that was interrupted. Recent ones may belong to a save that is
        // still running in the other CCC process, so only old ones are removed.
        all.filter { it.isFile && it.extension == "tmp" && now - it.lastModified() > STALE_TMP_MILLIS }
            .forEach { it.delete() }
        val files = all
            .filter { it.isFile && it.extension == "json" }
            .sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for ((index, file) in files.withIndex()) {
            val expired = now - file.lastModified() > MAX_AGE_MILLIS
            val overCount = files.size - index > MAX_REPORTS
            val overBytes = total > MAX_TOTAL_BYTES
            if (expired || overCount || overBytes) {
                total -= file.length()
                file.delete()
            }
        }
    }

    companion object {
        private const val MAX_REPORTS = 40
        private const val MAX_TOTAL_BYTES = 8L * 1024L * 1024L
        private const val STALE_TMP_MILLIS = 10L * 60L * 1000L
        private const val MAX_AGE_MILLIS = 30L * 24L * 60L * 60L * 1000L
        private const val MAX_LOG_CHARS = 1024 * 1024
        private const val MAX_STACK_CHARS = 32 * 1024

        fun newReport(
            context: Context,
            category: ErrorCategory,
            program: String,
            stage: String,
            message: String,
            exitCode: Int? = null,
            signal: Int? = null,
            stackTrace: String = "",
            logs: String = "",
        ) = ErrorReport(
            id = "${System.currentTimeMillis()}-${UUID.randomUUID()}",
            category = category,
            timestampMillis = System.currentTimeMillis(),
            program = program,
            stage = stage,
            message = message,
            exitCode = exitCode,
            signal = signal,
            stackTrace = stackTrace,
            logs = logs,
            environment = environment(context),
        )

        fun environment(context: Context): String = listOf(
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "${Build.MANUFACTURER} ${Build.MODEL}",
            "ABI: ${Build.SUPPORTED_ABIS.joinToString()}",
            "App ID: ${context.packageName}",
        ).joinToString("\n")
    }
}

data class CrashMarker(
    val kind: String,
    val detail: String,
    val signal: Int? = null,
) {
    companion object {
        fun read(file: File): CrashMarker? {
            if (!file.isFile || file.length() <= 0L) return null
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            return parseText(text)
        }

        fun parseText(text: String): CrashMarker? {
            val lines = text.lineSequence().toList()
            val records = lines.filter { it.startsWith("CCC_CRASH|") }.mapNotNull { line ->
                val parts = line.split('|', limit = 3)
                if (parts.size < 2) null else CrashMarker(
                    kind = parts[1],
                    detail = parts.getOrNull(2).orEmpty(),
                    signal = if (parts[1] == "SIGNAL") parts.getOrNull(2)?.toIntOrNull() else null,
                )
            }
            // terminate() records its C++ exception before abort() raises SIGABRT.
            // Prefer the more informative C++ record over the follow-up fatal signal.
            val signalRecord = records.lastOrNull { it.kind == "SIGNAL" }
            val primary = records.firstOrNull { it.kind == "UNHANDLED_EXCEPTION" }
                ?: records.firstOrNull { it.kind == "TERMINATE" }
                ?: records.lastOrNull()
            return if (primary != null && primary.kind != "SIGNAL") {
                primary.copy(signal = signalRecord?.signal)
            } else {
                primary
            }
        }
    }
}

fun signalName(signal: Int): String = when (signal) {
    4 -> "SIGILL"
    6 -> "SIGABRT"
    7 -> "SIGBUS"
    8 -> "SIGFPE"
    9 -> "SIGKILL"
    13 -> "SIGPIPE"
    15 -> "SIGTERM"
    11 -> "SIGSEGV"
    else -> "signal $signal"
}
