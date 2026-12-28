#pragma once
#include <stdint.h>

// Public LSP Native API ABI. The running framework provides these functions.
typedef void (*NativeOnModuleLoaded)(const char*, void*);
typedef struct NativeAPIEntries {
    uint32_t version;
    int (*hook_func)(void*, void*, void**);
    int (*unhook_func)(void*);
} NativeAPIEntries;
typedef NativeOnModuleLoaded (*NativeInit)(const NativeAPIEntries*);
