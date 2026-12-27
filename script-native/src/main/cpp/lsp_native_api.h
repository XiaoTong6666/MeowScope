#pragma once
#include <cstddef>
#include <cstdint>

// Public LSP Native API ABI. The running framework provides these functions.
using NativeOnModuleLoaded = void (*)(const char*, void*);
struct NativeAPIEntries {
    uint32_t version;
    int (*hook_func)(void*, void*, void**);
    int (*unhook_func)(void*);
};
using NativeInit = NativeOnModuleLoaded (*)(const NativeAPIEntries*);
