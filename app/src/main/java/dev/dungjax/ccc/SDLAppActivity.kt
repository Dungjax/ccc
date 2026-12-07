package dev.dungjax.ccc

import android.os.Build
import android.view.KeyEvent
import android.os.Bundle
import android.content.Intent
import android.system.Os
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import org.libsdl.app.SDLActivity

/**
 * Hosts a user program compiled as a shared library.
 *
 * IMPORTANT: this Activity remains in the dedicated ":sdl" process. The IDE process
 * observes its Activity result and the native runtime's shared crash-marker file.
 */
class SDLAppActivity : SDLActivity() {

    private var backCallback: OnBackInvokedCallback? = null
    private var exitRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Android 13+ predictive-back gestures use OnBackInvokedDispatcher
        // and may bypass SDLActivity.onBackPressed().
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = OnBackInvokedCallback { exitSdl() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                backCallback!!,
            )
        }
    }

    private fun exitSdl() {
        if (exitRequested) return
        exitRequested = true
        setResult(RESULT_OK, Intent().putExtra("ccc_sdl_exit", "back"))
        finish()
    }

    // Android 12 and earlier, and compatibility back dispatch.
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        exitSdl()
    }

    // SDL's native key handler can consume KEYCODE_BACK before Android gets
    // a chance to call onBackPressed(). Intercept it at the Activity boundary.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) exitSdl()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // SDL calls finish() itself when SDL_main returns. Set the Activity result here,
    // before Android snapshots the result for the caller (onDestroy may be too late).
    override fun finish() {
        if (!exitRequested) {
            setResult(RESULT_OK, Intent().putExtra("ccc_sdl_exit", "normal"))
        }
        super.finish()
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL3")

    override fun getMainSharedObject(): String = intent.getStringExtra("lib") ?: ""

    override fun loadLibraries() {
        // The user's shared library registers its native handlers in a constructor.
        // Set the marker path before SDL loads that library.
        intent.getStringExtra("crashMarker")?.let { path ->
            try {
                Os.setenv("CCC_CRASH_FILE", path, true)
            } catch (_: Exception) {
                // Marker reporting is best-effort; the :sdl process remains isolated.
            }
        }

        // Load libc++ before the user's .so, which depends on libc++_shared.so.
        intent.getStringExtra("cxx")?.let {
            try {
                System.load(it)
            } catch (t: Throwable) {
                // The user's library will probably fail to load next; remember why.
                recordLoadError("libc++_shared.so: ${t.message}")
            }
        }
        try {
            super.loadLibraries()
        } catch (t: Throwable) {
            // SDL shows its own dialog and then finishes, which would otherwise look like a
            // normal exit. Record the cause for the IDE process, then let SDL handle it as before.
            recordLoadError(t.message ?: t.javaClass.simpleName)
            throw t
        }
    }

    /** Appends a load-failure record to the shared crash marker (best effort). */
    private fun recordLoadError(message: String) {
        val path = intent.getStringExtra("crashMarker") ?: return
        try {
            java.io.File(path).appendText("CCC_CRASH|LOAD_ERROR|" + message.replace('\n', ' ') + "\n")
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        // A normal SDL main return is different from a process death caused by a
        // fatal signal. Back is identified separately above. A crash skips onDestroy.
        if (!exitRequested) {
            setResult(RESULT_OK, Intent().putExtra("ccc_sdl_exit", "normal"))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        super.onDestroy()
        // Preserve the existing fresh-process-per-run behavior.
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
