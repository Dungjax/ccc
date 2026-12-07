#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>

int main(int, char**) {
    if (!SDL_Init(SDL_INIT_VIDEO)) return 1;
    // Intentional native crash. Use only on a test device/build.
    volatile int* invalid = reinterpret_cast<volatile int*>(0x1);
    *invalid = 123;
    SDL_Quit();
    return 0;
}
