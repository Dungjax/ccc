package dev.dungjax.ccc

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** Saves any uncaught crash to a file so the next launch can show it. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(filesDir, "crash.txt").writeText(stackTrace(e))
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
    }

    companion object {
        fun stackTrace(e: Throwable): String {
            val sw = StringWriter()
            e.printStackTrace(PrintWriter(sw))
            return "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), " +
                "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, ABI ${android.os.Build.SUPPORTED_ABIS.joinToString()}\n" +
                sw.toString()
        }
    }
}
