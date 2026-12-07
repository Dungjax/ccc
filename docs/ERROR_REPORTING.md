# CCC error detection, fault handling and crash reports

## Architecture

CCC deliberately keeps its two native execution models separate.

### Standard executable path

1. `Runner.kt` invokes the bundled Clang with separate stdout and stderr pipes.
2. Clang diagnostics are parsed for severity, source file, line and column. The original streams are retained for the output panel and report.
3. A small C++11 crash-runtime object is compiled once and cached under `cacheDir/ccc-crash-runtime`. It is linked into each user executable; the user's own `-std=` setting is unchanged.
4. `Runner.kt` starts the executable as a child process, passes a unique `CCC_CRASH_FILE` path in its environment, drains both output streams, and waits with the configured timeout.
5. On completion the parent reads the crash marker and exit status. It distinguishes a marker-backed fatal signal/termination from an ordinary non-zero return, a timeout and a manual stop.

The child process is not the IDE process. A fatal signal terminates only the child; the Kotlin runner can then persist and display the report.

### SDL3 shared-library path

SDL user code is still compiled as a shared library and loaded by `SDLAppActivity` in Android's dedicated `:sdl` process. CCC does not try to execute the SDL library with `ProcessBuilder`, and does not move SDL into the IDE process.

Before SDL loads the user shared object, `SDLAppActivity.loadLibraries()` sets `CCC_CRASH_FILE` using Android's `Os.setenv`. The same native constructor therefore writes to a marker file shared with the main app process. The activity returns an explicit result for Back and a normal activity finish. If the SDL process dies before it can finish, Android returns a canceled/abnormal result where supported; CCC checks the shared marker first and otherwise reports that the SDL process ended unexpectedly.

Back interception, predictive Back support, SDL input and rendering remain in the existing SDL Activity. The IDE observes the activity result; it does not attempt to monitor SDL's in-process native code as though it were a child process.

## Native runtime behavior

The helper is linked as a separate object. Its constructor:

- Opens the optional marker file before user code runs.
- Installs `std::set_terminate` to record the active `std::exception::what()` message (or a generic non-`std::exception` message).
- Installs `sigaction` handlers for `SIGSEGV`, `SIGABRT`, `SIGBUS`, `SIGILL` and `SIGFPE`.
- Sets up a small alternate signal stack to improve the chance of recording a stack-overflow-related signal.
- Uses a fatal-signal handler that only writes a short fixed-format record and re-raises the same signal after `SA_RESETHAND` restores the default disposition. The handler does not allocate memory, lock mutexes, use iostream, call Kotlin/Java, or attempt recovery.

The signal handler uses only async-signal-safe operations: `write()`, `getpid()`, `kill()` and `_exit()`. Signal reporting is best-effort: a corrupted process, an unavailable marker path, a second fault, or a program-installed replacement handler can prevent a marker from being written.

The terminate handler is **not** a signal handler. It uses C++ exception support to obtain the active exception message and then calls `std::abort()`, preserving the normal fatal termination path so Android can still observe the abort. Because CCC installs a terminate handler, a user's own `std::set_terminate` call or an earlier/late runtime initialization that replaces the handler can change whether the marker is captured.

## Compiler output and reports

- Clang stdout and stderr are collected independently and drained concurrently to avoid pipe deadlocks.
- Diagnostic lines matching Clang's `file:line:column: severity: message` format are parsed. Error/fatal-error, warning and note severities remain distinct.
- Compiler output is retained as raw stdout/stderr in the report in addition to parsed diagnostics. Extremely large streams are bounded to protect app memory and output storage.
- Reports include category, timestamp, source filename, stage, message, exit code/signal when known, Android release/API, device manufacturer/model, ABI list and captured logs.
- Reports are kept in `filesDir/error-reports`. Automatic retention removes reports older than 30 days and bounds the collection to 40 reports / 8 MiB. Each report can be reviewed, copied or deleted from the CCC menu.
- Java/Kotlin uncaught exceptions in either Android process are written to the same report history before the previous platform uncaught-exception handler is invoked.

## What CCC can and cannot detect

| Failure | Detection | Important limitation |
|---|---|---|
| Clang compile error/warning | Parse separate compiler streams | Diagnostics with nonstandard formatting or generated macro/template locations may not map cleanly to the original editor text; raw output remains available |
| Ordinary non-zero return | Child exit code | A program may intentionally return any non-zero value; CCC can identify the status, not infer the programmer's intent |
| Uncaught `std::exception` | Installed terminate handler plus exception `what()` | A program can replace the terminate handler; non-standard exceptions may only get a generic message |
| `std::terminate()` | Terminate marker | Same handler replacement limitation applies |
| Listed fatal native signals | Signal marker and process termination | Signals may be handled/blocked/replaced by the program; marker writing is not guaranteed |
| Stack trace | Android debuggerd/tombstone is the primary source | Stock apps normally cannot read private tombstones. CCC reports the limitation and does not fabricate a backtrace |
| Standard-program timeout | Parent `Process.waitFor(timeout)` and forced child termination | It controls the direct child process; a user program that deliberately creates detached descendants is outside the current process-control boundary |
| Manual stop | Explicit runner stop state | It is intentionally reported separately from timeout and signal crashes |
| SDL native crash | Shared marker written from `:sdl`, plus Activity result/process-loss observation | There is no `ProcessBuilder` supervisor for the SDL Activity; if the runtime cannot write a marker, CCC can only report unexpected SDL process loss |
| Arbitrary memory corruption / hangs | Best-effort signals and timeout | Not every C++ bug is detectable; a timeout says only that execution exceeded the configured limit |

A signal report is not a recovery mechanism. Once native code has violated memory or process invariants, CCC does not resume it. Android's debuggerd is allowed to create a tombstone from the re-raised fatal signal, but CCC does not assume that its app sandbox can read that tombstone. Debug symbols and frame pointers are requested for user builds when the crash helper is available; actual symbolization still depends on Android's tombstone tooling and retained symbols.

## Failures in CCC itself

These are reported in the output panel (and, where noted, as reports) instead of crashing CCC or failing silently:

- **Saving source files:** a failed write (for example, storage full) shows a message, keeps the tab dirty and keeps the tab open on close. Run is cancelled rather than compiling a stale file on disk.
- **Startup:** one unreadable saved file is skipped and listed in the output panel; it no longer aborts startup.
- **Importing:** files over 2 MB or containing NUL bytes are rejected with a message.
- **Toolchain install:** the URL scheme is validated, free space and download completeness are checked, network/ZIP errors get plain-language messages, temporary files are always removed, and the previous toolchain is restored if the swap fails.
- **Stop button:** a stop requested during crash-runtime or SDL setup is honoured; stdin is fed from its own thread so a program that never reads it still reaches the timeout.
- **Signals without a marker:** exit codes 129-159 are annotated as probable signal termination (for example SIGKILL from the low-memory killer).
- **SDL library load failures** are recorded in the shared marker as `LOAD_ERROR` and reported as a runtime error instead of "SDL3 exited normally".
- **Report history:** a report that cannot be stored is still shown, with a note; stale `.tmp` files are cleaned up.

## Tests

Host-side tests are run by `scripts/test_crash_runtime.sh` in CI. They compile and execute the helper on Linux, check the marker protocol for the requested signals, test exception/terminate behavior, exercise Clang-compatible diagnostic output and confirm that a timeout is not mistaken for a handled native signal.

The SDL Activity lifecycle, Android process death, debuggerd/tombstone generation and the post-crash ability to build again require the manual Android-device checks in `tests/error-handling/README.md`. A successful host test is not a substitute for those device checks.
