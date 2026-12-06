package dev.dungjax.ccc

import android.os.Build
import android.view.KeyEvent
import android.os.Bundle
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import org.libsdl.app.SDLActivity

/**
 * Hosts a user program compiled by the IDE as a shared library.
 * Runs in its own process (":sdl") so a crash or exit never takes the IDE down.
 * Extras: "lib" = absolute path of the compiled .so, "cxx" = libc++_shared.so from the toolchain.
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

    override fun getLibraries(): Array<String> = arrayOf("SDL3")

    override fun getMainSharedObject(): String = intent.getStringExtra("lib") ?: ""

    override fun loadLibraries() {
        // The user's .so depends on libc++_shared.so, which the APK does not ship.
        // Loading the toolchain's copy first satisfies that dependency by soname.
        intent.getStringExtra("cxx")?.let {
            try {
                System.load(it)
            } catch (_: Throwable) {
            }
        }
        super.loadLibraries()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        super.onDestroy()
        // Fresh process for every run (the compiled library may have changed).
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
