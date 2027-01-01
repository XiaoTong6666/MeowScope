/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#include "lsp_native_api.h"
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <link.h>
#include <cstring>
#include <array>
#include <atomic>
#include <mutex>
#include <string>

namespace {
constexpr size_t kLimit = 32;
struct Module {
    std::string path;
    jobject owner = nullptr; // Process-lifetime JNI root; no callback-unregister API exists.
    std::atomic<int> state{0}; // 0 registered, 1 initializing, 2 initialized, -1 failed.
    std::atomic<NativeOnModuleLoaded> callback{nullptr};
};
std::array<Module, kLimit> modules;
std::atomic<size_t> count{0};
std::mutex registration;
NativeAPIEntries api{};
std::atomic<uint32_t> version{0};
std::atomic_flag initialized = ATOMIC_FLAG_INIT;
std::atomic<uint64_t> extensionFlags{0};
void fail(JNIEnv* env, const char* message) {
    auto type = env->FindClass("java/lang/IllegalStateException");
    if (type) { env->ThrowNew(type, message); env->DeleteLocalRef(type); }
}
void* ownSymbol(void* handle, const char* name, const std::string& path) {
    void* symbol = dlsym(handle, name);
    Dl_info image{};
    return symbol && dladdr(symbol, &image) && image.dli_fname && path == image.dli_fname ? symbol : nullptr;
}
// The framework owns the callback context. No JNI, dlopen, Java dispatch or wait here.
void libraryLoaded(const char* name, void* handle) {
    const size_t size = count.load(std::memory_order_acquire);
    for (size_t i = 0; i < size; ++i) {
        Module& module = modules[i];
        if (!name || module.path != name) continue;
        int expected = 0;
        if (!module.state.compare_exchange_strong(expected, 1)) break;
        try {
            void* symbol = ownSymbol(handle, "native_init", module.path);
            // dlsym also searches dependencies: reject an entry belonging to another image.
            if (!symbol) {
                module.state.store(-1, std::memory_order_release);
                break;
            }
            auto callback = reinterpret_cast<NativeInit>(symbol)(&api);
            // A null callback is legal: initialization without a load subscription.
            module.callback.store(callback, std::memory_order_release);
            module.state.store(2, std::memory_order_release);
        } catch (...) {
            module.state.store(-1, std::memory_order_release);
            __android_log_print(ANDROID_LOG_ERROR, "meowscope-lsp", "native_init threw for %s", name);
        }
        break;
    }
    for (size_t i = 0; i < size; ++i) {
        auto callback = modules[i].callback.load(std::memory_order_acquire);
        if (callback) callback(name, handle);
    }
}
}
#define PUBLIC extern "C" __attribute__((visibility("default"), used))
PUBLIC NativeOnModuleLoaded native_init(const NativeAPIEntries* entries) {
    if (!entries || entries->version != 2 || !entries->hook_func || !entries->unhook_func) return nullptr;
    if (initialized.test_and_set(std::memory_order_acq_rel)) return nullptr;
    api = *entries;
    version.store(2, std::memory_order_release);
    return libraryLoaded;
}
struct Extensions { uint32_t version, size; uint64_t flags; };
PUBLIC void lsp_native_extensions(const Extensions* entries) {
    if (entries && entries->version == 1 && entries->size >= sizeof(Extensions))
        extensionFlags.store(entries->flags, std::memory_order_release);
}
#define JNI(name) Java_io_github_xiaotong6666_meowscope_nativebridge_LspNativeHost_##name
extern "C" JNIEXPORT jint JNICALL JNI(nApiVersion)(JNIEnv*, jclass) {
    return static_cast<jint>(version.load(std::memory_order_acquire));
}
extern "C" JNIEXPORT jlong JNICALL JNI(nExtensions)(JNIEnv*, jclass) {
    return static_cast<jlong>(extensionFlags.load(std::memory_order_acquire));
}
extern "C" JNIEXPORT void JNICALL JNI(nRegister)(JNIEnv* env, jclass, jstring path, jobject owner) {
    if (!path || !owner) { fail(env, "Missing native library path or owner"); return; }
    const char* value = env->GetStringUTFChars(path, nullptr);
    if (!value) return;
    std::string target(value);
    env->ReleaseStringUTFChars(path, value);
    if (target.empty() || target[0] != '/' || target.size() > 4096 || !version.load(std::memory_order_acquire)) {
        fail(env, "Invalid native library path or unavailable LSP API"); return;
    }
    std::lock_guard<std::mutex> lock(registration);
    const size_t size = count.load(std::memory_order_relaxed);
    for (size_t i = 0; i < size; ++i) if (modules[i].path == target) {
        fail(env, "NATIVE_RESTART_REQUIRED: native entry already registered"); return;
    }
    if (size == kLimit) { fail(env, "Native module quota reached; restart the target"); return; }
    jobject pinned = env->NewGlobalRef(owner);
    if (!pinned) return;
    modules[size].path = std::move(target);
    modules[size].owner = pinned;
    count.store(size + 1, std::memory_order_release);
}
extern "C" JNIEXPORT jboolean JNICALL JNI(nImageLoaded)(JNIEnv* env, jclass, jstring basename) {
    if (!basename) return JNI_FALSE;
    const char* value = env->GetStringUTFChars(basename, nullptr);
    if (!value) return JNI_FALSE;
    struct Search { const char* name; bool found; } search{value, false};
    dl_iterate_phdr([](dl_phdr_info* image, size_t, void* opaque) {
        auto& query = *static_cast<Search*>(opaque);
        const char* path = image->dlpi_name;
        if (!path) return 0;
        const char* tail = strrchr(path, '/');
        if (strcmp(tail ? tail + 1 : path, query.name) != 0) return 0;
        query.found = true;
        return 1;
    }, &search);
    env->ReleaseStringUTFChars(basename, value);
    return search.found ? JNI_TRUE : JNI_FALSE;
}
