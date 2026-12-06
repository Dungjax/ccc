package dev.dungjax.ccc

import org.libsdl.app.SDLActivity

/**
 * Hosts a user program compiled by the IDE as a shared library.
 * Runs in its own process (":sdl") so a crash or exit never takes the IDE down.
 * Extras: "lib" = absolute path of the compiled .so, "cxx" = libc++_shared.so from the toolchain.
 */
class SDLAppActivity : SDLActivity() {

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
        super.onDestroy()
        // Fresh process for every run (the compiled library may have changed).
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
