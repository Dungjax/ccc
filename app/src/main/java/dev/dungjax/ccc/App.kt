package dev.dungjax.ccc

import android.app.Application
import android.os.Build
import android.os.Process
import java.io.PrintWriter
import java.io.StringWriter

/** Persists app-process exceptions without hiding them from Android's normal crash handling. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val report = ErrorReportStore.newReport(
                    context = this,
                    category = ErrorCategory.APP_CRASH,
                    program = "CCC Android process (pid ${Process.myPid()})",
                    stage = if (Build.VERSION.SDK_INT >= 28) "uncaught Java/Kotlin exception" else "uncaught exception",
                    message = error.message ?: error.javaClass.name,
                    stackTrace = stackTrace(error),
                )
                ErrorReportStore(this).save(report)
            } catch (_: Throwable) {
                // Crash reporting must never replace the original fatal exception.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        fun stackTrace(error: Throwable): String {
            val writer = StringWriter()
            error.printStackTrace(PrintWriter(writer))
            return writer.toString()
        }
    }
}
