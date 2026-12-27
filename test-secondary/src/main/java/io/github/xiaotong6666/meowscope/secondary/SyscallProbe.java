package io.github.xiaotong6666.meowscope.secondary;

import android.os.Bundle;

/** Root tracing oracle: one wrapper, one direct instruction, and two direct clock syscalls. */
public final class SyscallProbe {
    static {
        System.loadLibrary("meowscope_syscall_fixture");
    }

    private static native long[] sample();

    private static native long burstNative();

    private static Bundle early;

    public static void early() {
        early = run();
    }

    public static Bundle burst() {
        Bundle result = new Bundle();
        result.putLong("calls", burstNative());
        return result;
    }

    public static Bundle run() {
        Bundle result = new Bundle();
        result.putInt("pid", android.os.Process.myPid());
        result.putInt("uid", android.os.Process.myUid());
        result.putInt("tid", android.os.Process.myTid());
        result.putLong("before", System.nanoTime());
        result.putLongArray("values", sample());
        result.putLong("after", System.nanoTime());
        if (early != null) result.putBundle("early", early);
        return result;
    }
}
