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

#include <lsp_native_api.h>
#include <jni.h>

#ifdef __cplusplus
#include <string>
#include <vector>
#define LANGUAGE "CPP"
extern "C" {
#else
#define LANGUAGE "C"
#endif

static int result;
static int (*original)(int);

__attribute__((noinline, visibility("default"))) int mcp_fixture_add(int value) {
    volatile int answer = value + 7;
    return answer;
}

static int replacement(int value) {
    return original(value) + 100;
}

__attribute__((visibility("default")))
NativeOnModuleLoaded native_init(const NativeAPIEntries *api) {
    if (!api || api->version != 2) return 0;
#ifdef __cplusplus
    std::vector<std::string> values(2, "mcp");
    if (values.at(1) != "mcp") return 0;
#endif
    void *backup = 0;
    if (api->hook_func((void *)mcp_fixture_add, (void *)replacement, &backup)) return 0;
    original = (int (*)(int))backup;
    int (*volatile invoke)(int) = mcp_fixture_add;
    if (original) result = invoke(5);
    return 0;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    JNIEnv *env = 0;
#ifdef __cplusplus
    if (vm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass type = env->FindClass("java/lang/System");
    if (!type) return JNI_ERR;
    jmethodID set = env->GetStaticMethodID(type, "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    if (!set) return JNI_ERR;
    const char *keys[] = {"meowscope.fixture.nativeSource", "meowscope.fixture.nativeLanguage"};
    const char *values[] = {result == 112 ? "true" : "false", LANGUAGE};
    for (int i = 0; i < 2; i++) {
        jstring key = env->NewStringUTF(keys[i]);
        jstring value = env->NewStringUTF(values[i]);
        jobject previous = env->CallStaticObjectMethod(type, set, key, value);
        if (env->ExceptionCheck()) return JNI_ERR;
        env->DeleteLocalRef(previous);
        env->DeleteLocalRef(value);
        env->DeleteLocalRef(key);
    }
    env->DeleteLocalRef(type);
#else
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass type = (*env)->FindClass(env, "java/lang/System");
    if (!type) return JNI_ERR;
    jmethodID set = (*env)->GetStaticMethodID(env, type, "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    if (!set) return JNI_ERR;
    const char *keys[] = {"meowscope.fixture.nativeSource", "meowscope.fixture.nativeLanguage"};
    const char *values[] = {result == 112 ? "true" : "false", LANGUAGE};
    for (int i = 0; i < 2; i++) {
        jstring key = (*env)->NewStringUTF(env, keys[i]);
        jstring value = (*env)->NewStringUTF(env, values[i]);
        jobject previous = (*env)->CallStaticObjectMethod(env, type, set, key, value);
        if ((*env)->ExceptionCheck(env)) return JNI_ERR;
        (*env)->DeleteLocalRef(env, previous);
        (*env)->DeleteLocalRef(env, value);
        (*env)->DeleteLocalRef(env, key);
    }
    (*env)->DeleteLocalRef(env, type);
#endif
    return JNI_VERSION_1_6;
}

#ifdef __cplusplus
}
#endif
