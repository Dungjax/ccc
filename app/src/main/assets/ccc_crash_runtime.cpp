#include <csignal>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>

namespace {
int g_report_fd = STDERR_FILENO;
unsigned char g_signal_stack[64 * 1024];

void write_record(const char* kind, const char* detail) noexcept {
    if (g_report_fd < 0) return;
    static const char prefix[] = "CCC_CRASH|";
    (void)::write(g_report_fd, prefix, sizeof(prefix) - 1);
    if (kind) (void)::write(g_report_fd, kind, std::strlen(kind));
    (void)::write(g_report_fd, "|", 1);
    if (detail) {
        // A bound also prevents a broken/custom what() implementation from filling storage.
        size_t remaining = 2048;
        const char* p = detail;
        while (*p && remaining) {
            size_t chunk = 0;
            while (p[chunk] && chunk < 256 && chunk < remaining) ++chunk;
            if (chunk == 0) break;
            (void)::write(g_report_fd, p, chunk);
            p += chunk;
            remaining -= chunk;
        }
    }
    (void)::write(g_report_fd, "\n", 1);
}

void fatal_signal_handler(int signal_number, siginfo_t*, void*) {
    // Only async-signal-safe operations are used here: write(), getpid(), kill(), _exit().
    if (g_report_fd >= 0) {
        static const char prefix[] = "CCC_CRASH|SIGNAL|";
        char record[40];
        size_t at = 0;
        for (size_t i = 0; i < sizeof(prefix) - 1; ++i) record[at++] = prefix[i];

        char reverse_digits[12];
        unsigned int value = signal_number > 0 ? static_cast<unsigned int>(signal_number) : 0U;
        size_t count = 0;
        do {
            reverse_digits[count++] = static_cast<char>('0' + (value % 10U));
            value /= 10U;
        } while (value && count < sizeof(reverse_digits));
        while (count) record[at++] = reverse_digits[--count];
        record[at++] = '\n';
        (void)::write(g_report_fd, record, at);
    }

    // SA_RESETHAND has already restored the default disposition. Re-raise the
    // same signal so Android's debuggerd can observe the real fatal signal.
    if (::kill(::getpid(), signal_number) != 0) {
        ::_exit(128 + signal_number);
    }
}

void terminate_handler() noexcept {
    std::exception_ptr current = std::current_exception();
    if (current) {
        try {
            std::rethrow_exception(current);
        } catch (const std::exception& error) {
            write_record("UNHANDLED_EXCEPTION", error.what());
        } catch (...) {
            write_record("UNHANDLED_EXCEPTION", "uncaught non-std C++ exception");
        }
    } else {
        write_record("TERMINATE", "std::terminate() called without an active exception");
    }

    // Preserve the normal fatal termination path after recording the reason.
    std::abort();
}

void install_handlers() {
    const char* path = std::getenv("CCC_CRASH_FILE");
    if (path && *path) {
        const int fd = ::open(path, O_WRONLY | O_CREAT | O_APPEND, 0600);
        if (fd >= 0) g_report_fd = fd;
    }

    stack_t stack;
    std::memset(&stack, 0, sizeof(stack));
    stack.ss_sp = g_signal_stack;
    stack.ss_size = sizeof(g_signal_stack);
    (void)::sigaltstack(&stack, nullptr);

    const int signals[] = {SIGSEGV, SIGABRT, SIGBUS, SIGILL, SIGFPE};
    struct sigaction action;
    std::memset(&action, 0, sizeof(action));
    action.sa_sigaction = fatal_signal_handler;
    (void)::sigemptyset(&action.sa_mask);
    action.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESETHAND;

    for (int signal_number : signals) {
        (void)::sigaction(signal_number, &action, nullptr);
    }

    std::set_terminate(terminate_handler);
}
} // namespace

// Run early, before ordinary user global constructors.
__attribute__((constructor(101))) static void ccc_install_crash_handlers() {
    install_handlers();
}
