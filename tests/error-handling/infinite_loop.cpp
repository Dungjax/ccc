#include <cstdint>

int main() {
    volatile std::uint64_t counter = 0;
    for (;;) ++counter;
}
