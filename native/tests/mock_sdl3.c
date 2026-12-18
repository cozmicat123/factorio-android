#include <stdint.h>

__attribute__((visibility("default"))) int SDL_Init(uint32_t flags);
__attribute__((visibility("default"))) void SDL_Quit(void);
__attribute__((visibility("default"))) int SDL_GetVersion(void);

int SDL_Init(uint32_t flags) {
    return (flags == 0x20u) ? 42 : -1;
}

void SDL_Quit(void) {}

int SDL_GetVersion(void) {
    return 3004000;
}
