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
#include <atomic>
#include <cstring>
#include <dlfcn.h>
namespace {
NativeAPIEntries api{};
std::atomic<int> initialized{0}, loads{0}, installed{0};
std::atomic<bool> retired{false};
void* address = nullptr;
int (*original)(int,int) = nullptr;
int replacement(int a,int b) { return original(a,b) + 100; }
void loaded(const char* name, void* handle) {
    loads++;
    if (!name || !strstr(name,"libmeowscope_native_fixture.so") || installed.load() || retired.load()) return;
    address = dlsym(handle,"fixture_add");
    void* backup = nullptr;
    // Fixture first install occurs before any fixture_add caller is admitted.
    int result = address ? api.hook_func(address,reinterpret_cast<void*>(replacement),&backup) : -1;
    original = reinterpret_cast<int (*)(int,int)>(backup);
    installed.store(result == 0 && original ? 1 : -1);
}
}
extern "C" __attribute__((visibility("default"))) NativeOnModuleLoaded native_init(const NativeAPIEntries* entries) {
    if (!entries || entries->version != 2 || !entries->hook_func || !entries->unhook_func) return nullptr;
    api = *entries;
    initialized++;
    return loaded;
}
extern "C" JNIEXPORT jint JNICALL Java_payload_NativeScript_nativeReady(JNIEnv*,jclass) {
    return initialized.load() == 1 && loads.load() > 0 ? static_cast<int>(api.version) : 0;
}
extern "C" JNIEXPORT jint JNICALL Java_payload_NativeScript_nativeStop(JNIEnv*,jclass) {
    retired.store(true);
    if (installed.load() != 1) return installed.load() == 0 ? 0 : -1;
    int result = api.unhook_func(address);
    // Providers differ in unhook return conventions. Keep the raw result, and use this
    // controlled fixture's executable behavior as the separate restoration oracle.
    if (reinterpret_cast<int (*)(int,int)>(address)(1,2) == 3) installed.store(0);
    return result;
}
extern "C" JNIEXPORT jint JNICALL Java_payload_NativeScript_nativeRestored(JNIEnv*,jclass) {
    return !address || reinterpret_cast<int (*)(int,int)>(address)(1,2) == 3;
}
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*,void*) { return JNI_VERSION_1_6; }
