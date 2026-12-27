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
