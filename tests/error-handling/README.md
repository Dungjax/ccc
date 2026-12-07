# CCC error-handling tests

These programs are intentionally small. The crash programs must only be run as child processes in an isolated test environment; do not run them from an interactive shell session that contains unsaved work.

## Automated host tests

From the repository root, run:

```bash
bash scripts/test_crash_runtime.sh
```

The script compiles the same native runtime object used by CCC and checks:

- successful execution;
- a Clang/G++ syntax error;
- a normal non-zero return code (not a signal);
- `std::abort()` / `SIGABRT`;
- an uncaught `std::runtime_error`;
- `std::terminate()`;
- `SIGSEGV`, `SIGBUS`, `SIGILL` and `SIGFPE` marker writes;
- a time-limited infinite loop.

These host tests verify the portable C++ helper and the classification marker format. They do not prove Android debuggerd/tombstone behavior or SDL lifecycle behavior.

## Manual Android device tests

Install a CI-built APK, install the toolchain, and test the programs using CCC:

1. Open `success.cpp`; it should compile, print output and finish with code 0.
2. Open `compile_error.cpp`; the output should show a Compile Error and a file/line/column diagnostic, while retaining Clang output.
3. Run `abort.cpp`; expect Native Crash / SIGABRT.
4. Run `uncaught_exception.cpp`; expect Unhandled C++ Exception and its `what()` text.
5. Run `segv.cpp`; expect Native Crash / SIGSEGV. This intentionally invalid memory access must only be tested in the isolated user-process execution path.
6. Run `infinite_loop.cpp`; wait for the configured timeout. Expect Timeout, not Native Crash. Use the Run/Stop menu action for a separate manual-stop check.
7. Run `sdl_success.cpp`; expect the SDL window to remain active until the user exits it normally.
8. Run `sdl_crash.cpp`; expect the main CCC process to remain usable and an SDL native-crash report to appear when Android returns to the IDE.
9. Run `sdl_success.cpp` again and press Android Back (including predictive Back on Android 13+). It must close normally without recording a crash.
10. After a standard or SDL crash, compile and run `success.cpp` again and open the report history. CCC must remain responsive; reports must be copyable and individually deletable.

Steps 7–10 require a physical Android device (or a fully configured Android emulator with SDL video support). The host CI does not launch Android Activities or exercise Android's process manager.

## Expected limitations

- Native signal handlers record only a small marker; they do not unwind or recover a corrupted process.
- Android debuggerd is expected to produce tombstones for fatal native signals. Ordinary apps generally cannot read private tombstone files, so CCC reports a backtrace only when a separately accessible trace exists.
- A program can replace the installed `std::terminate` handler or signal dispositions after CCC's runtime initializer. In that case the relevant marker may not be recorded.
- A direct `exit(code)` / `return code` is a runtime exit, not a native crash.
- The standard runner stops the direct child process. Programs that deliberately create detached child processes are outside the current process-control boundary.
