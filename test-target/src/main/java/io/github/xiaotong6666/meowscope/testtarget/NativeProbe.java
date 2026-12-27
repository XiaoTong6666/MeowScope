package io.github.xiaotong6666.meowscope.testtarget;

public final class NativeProbe {
    public static void load() {
        System.loadLibrary("meowscope_native_fixture");
    }

    public static native int add(int a, int b);

    private NativeProbe() {}
}
