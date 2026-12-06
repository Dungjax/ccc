int main() {
    volatile int* invalid = reinterpret_cast<volatile int*>(0x1);
    *invalid = 42; // Intentionally faults; run only as an isolated child process.
    return 0;
}
