# CCC – Android C++ IDE

CCC is an Android IDE for editing, compiling with **real Clang**, and running C++ programs directly on arm64 phones.

## Features
- C++ syntax highlighting, automatic indentation, and a symbol toolbar (`{ } ; # < >`, etc.)
- Line numbers in a gutter, synchronized with the editor while scrolling
- Find and replace: search forward/backward, match case, replace one match or all matches
- Compile with clang/lld + libc++ (full C++17/20 support) and display compiler errors and warnings
- Run programs with stdin input, an execution time limit, and a Stop button
- File management with multiple files open in tabs; multi-select files from device storage (Storage Access Framework)
- A folder icon beside the file tabs opens New file, Saved files, Open files, Export, and Close tab actions; these actions are kept out of the three-dot menu
- The output panel automatically hides while the phone's on-screen keyboard is visible and reappears when the keyboard closes; starting a program dismisses the keyboard and forces the output panel open
- Switch between file tabs; long-press a tab to close it (unsaved changes are saved before the tab closes)

## Getting started
1. Open the repository's **Actions** tab and run the **Toolchain** workflow once. It packages Clang for Android
   from Termux packages and uploads it to the `toolchain` Release.
2. The **Build APK** workflow runs on every push. Download `ccc-ide.apk` from the `apk-latest` Release and install it.
3. Open the app → menu ⋮ → **Install toolchain** (a one-time download of a few hundred MB) → tap **▶ Run**.

## SDL3 graphics
The IDE automatically detects programs that include `#include <SDL3/SDL.h>`. It compiles them into a `.so`
library linked with `libSDL3.so`, then launches them in an SDL window in a separate process. Exit with the
Back button. The menu's **SDL3 sample (graphics)** item opens a sample program.
`SDL_Log` output is written to logcat. CI builds SDL3 (zlib license) with the Android NDK using
`scripts/fetch_sdl3.sh`.

## Repository structure
- `app/` – Android application (Kotlin, no external runtime dependencies)
- `scripts/build_toolchain.py` – creates the `toolchain-aarch64.zip` Clang package
- `.github/workflows/` – APK and toolchain build workflows

## Technical notes
- `targetSdk = 28`: Android 10 blocks execution from app data directories for apps targeting API 29 or higher.
  Targeting 28 (as Termux does) allows Clang and compiled programs to run. This means the app cannot be published on Google Play.
- arm64 devices only.
- Compiler flags, toolchain URL, and execution timeout can be configured in menu ⋮ → **Build settings**.

## Error handling and crash reports

CCC records compiler diagnostics, ordinary runtime failures, uncaught C++ exceptions, `std::terminate()`, supported fatal native signals, timeouts, and manual stops. Reports are saved locally and can be reviewed, copied, or deleted from **Recent error reports** in the menu. Both standard executables and SDL3 libraries link a small cached native crash recorder; SDL3 remains hosted in the isolated `:sdl` Activity process.

See [docs/ERROR_REPORTING.md](docs/ERROR_REPORTING.md) for the architecture, technical limitations, and test plan. Host-side checks run as part of the APK workflows; SDL lifecycle and Android debuggerd behavior still require manual device testing.
