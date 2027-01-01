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

#include <jni.h>
#include <atomic>
static std::atomic<int> snapshots{0};
static std::atomic<int> fastCalls{0}, criticalCalls{0};
extern "C" JNIEXPORT jint JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_PhaseProbe_firstJni(JNIEnv *, jclass) { return 7; }

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_AnalysisProbe_nativeSnapshot(JNIEnv *env, jclass) {
    snapshots.fetch_add(1, std::memory_order_relaxed);
    return env->NewStringUTF("[{\"value\":42}]");
}
extern "C" JNIEXPORT jint JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_AnalysisProbe_snapshotCalls(JNIEnv *, jclass) {
    return snapshots.load(std::memory_order_relaxed);
}
extern "C" JNIEXPORT jint JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_AnalysisProbe_fastLength(JNIEnv *env, jclass, jstring value) {
    fastCalls.fetch_add(1, std::memory_order_relaxed);
    return env->GetStringLength(value);
}
// CriticalNative has no JNIEnv or receiver arguments. The distinct ABI is intentional.
extern "C" JNIEXPORT jlong JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_AnalysisProbe_criticalSum(jlong a, jlong b) {
    criticalCalls.fetch_add(1, std::memory_order_relaxed);
    return a + b;
}
extern "C" JNIEXPORT jint JNICALL
Java_io_github_xiaotong6666_meowscope_secondary_AnalysisProbe_specialCalls(JNIEnv *, jclass, jboolean critical) {
    return (critical ? criticalCalls : fastCalls).load(std::memory_order_relaxed);
}
