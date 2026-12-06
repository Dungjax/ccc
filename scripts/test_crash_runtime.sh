#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CXX="${CXX:-c++}"
TEST_DIR="$ROOT/tests/error-handling"
RUNTIME="$ROOT/app/src/main/assets/ccc_crash_runtime.cpp"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ulimit -c 0 || true

fail() { echo "FAIL: $*" >&2; exit 1; }
pass() { echo "PASS: $*"; }

"$CXX" --version >/dev/null
"$CXX" -std=c++11 -O1 -g1 -fPIC -fno-omit-frame-pointer -c "$RUNTIME" -o "$TMP/runtime.o"

compile_test() {
    local name="$1"
    "$CXX" -std=c++17 -O1 "$TEST_DIR/$name.cpp" "$TMP/runtime.o" -o "$TMP/$name"
}

compile_test success
CCC_CRASH_FILE="$TMP/success.marker" "$TMP/success" >"$TMP/success.out" 2>&1
grep -q "CCC test: success" "$TMP/success.out" || fail "successful program output"
if grep -q "CCC_CRASH|" "$TMP/success.marker"; then fail "successful program wrote a crash marker"; fi
pass "successful execution"

if "$CXX" -std=c++17 -c "$TEST_DIR/compile_error.cpp" -o "$TMP/compile_error.o" >"$TMP/compile.out" 2>&1; then
    fail "intentional syntax error unexpectedly compiled"
fi
grep -q "error:" "$TMP/compile.out" || fail "compiler diagnostic was not emitted"
grep -Eq 'compile_error.cpp:[0-9]+:[0-9]+: error:' "$TMP/compile.out" || fail "diagnostic location missing"
pass "syntax error and source location"

compile_test runtime_exit
set +e
CCC_CRASH_FILE="$TMP/runtime_exit.marker" "$TMP/runtime_exit" >"$TMP/runtime_exit.out" 2>&1
status=$?
set -e
[[ "$status" -eq 17 ]] || fail "non-zero return code was $status, expected 17"
if grep -q "CCC_CRASH|" "$TMP/runtime_exit.marker"; then fail "ordinary return code was misreported as a signal"; fi
pass "ordinary non-zero return is not a signal crash"

compile_test abort
set +e
CCC_CRASH_FILE="$TMP/abort.marker" "$TMP/abort" >"$TMP/abort.out" 2>&1
status=$?
set -e
grep -q "CCC_CRASH|SIGNAL|6" "$TMP/abort.marker" || fail "SIGABRT marker missing (status $status)"
pass "std::abort / SIGABRT"

compile_test uncaught_exception
set +e
CCC_CRASH_FILE="$TMP/exception.marker" "$TMP/uncaught_exception" >"$TMP/exception.out" 2>&1
status=$?
set -e
grep -q "CCC_CRASH|UNHANDLED_EXCEPTION|intentional CCC test exception" "$TMP/exception.marker" || fail "uncaught exception message missing (status $status)"
grep -q "CCC_CRASH|SIGNAL|6" "$TMP/exception.marker" || fail "termination signal marker missing"
pass "uncaught std::runtime_error"

compile_test terminate
set +e
CCC_CRASH_FILE="$TMP/terminate.marker" "$TMP/terminate" >"$TMP/terminate.out" 2>&1
status=$?
set -e
grep -q "CCC_CRASH|TERMINATE|" "$TMP/terminate.marker" || fail "std::terminate marker missing (status $status)"
pass "explicit std::terminate"

compile_test segv
set +e
CCC_CRASH_FILE="$TMP/segv.marker" "$TMP/segv" >"$TMP/segv.out" 2>&1
status=$?
set -e
grep -q "CCC_CRASH|SIGNAL|11" "$TMP/segv.marker" || fail "SIGSEGV marker missing (status $status)"
pass "isolated SIGSEGV"

compile_test fatal_signal
for pair in "7:SIGBUS" "4:SIGILL" "8:SIGFPE"; do
    signal_number="${pair%%:*}"
    signal_name="${pair#*:}"
    marker="$TMP/$signal_name.marker"
    set +e
    CCC_CRASH_FILE="$marker" "$TMP/fatal_signal" "$signal_number" >"$TMP/$signal_name.out" 2>&1
    status=$?
    set -e
    grep -q "CCC_CRASH|SIGNAL|$signal_number" "$marker" || fail "$signal_name marker missing (status $status)"
    pass "$signal_name"
done

compile_test infinite_loop
set +e
CCC_CRASH_FILE="$TMP/timeout.marker" timeout -s TERM 1s "$TMP/infinite_loop" >"$TMP/timeout.out" 2>&1
status=$?
set -e
[[ "$status" -eq 124 ]] || fail "timeout returned $status, expected 124"
if [[ -s "$TMP/timeout.marker" ]] && grep -q "CCC_CRASH|" "$TMP/timeout.marker"; then
    fail "timeout was incorrectly recorded as a native crash"
fi
pass "infinite loop timeout is distinct from fatal signals"

echo "All host crash-runtime checks passed."
