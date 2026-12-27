#include <jni.h>
extern "C" __attribute__((visibility("default"), noinline)) int fixture_add(int a,int b) { return a+b; }
extern "C" JNIEXPORT jint JNICALL Java_io_github_xiaotong6666_meowscope_testtarget_NativeProbe_add(JNIEnv*,jclass,jint a,jint b) { return fixture_add(a,b); }
