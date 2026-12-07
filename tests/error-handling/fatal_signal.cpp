#include <csignal>
#include <cstdlib>

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    const int signalNumber = std::atoi(argv[1]);
    return std::raise(signalNumber) == 0 ? 0 : 3;
}
