package io.github.xiaotong6666.meowscope.nativebridge;

import java.io.File;

/** Loader plumbing only. Native modules receive the real LSP C API. */
public final class LspNativeHost {
    private static volatile boolean loaded;
    private static boolean retiring;
    private static boolean attempted;

    private LspNativeHost() {}

    public static synchronized void initialize(String nativeDirectory) {
        if (retiring) throw new IllegalStateException("Framework generation is retiring");
        if (loaded) return;
        attempted = true;
        System.load(new File(nativeDirectory, "libmeowscope_native.so").getAbsolutePath());
        loaded = true;
    }

    /** Atomic with initialize: an old Java-only generation cannot acquire a native callback after this fence. */
    public static synchronized boolean prepareJavaReload() {
        if (attempted) return false;
        retiring = true;
        return true;
    }

    public static synchronized void cancelJavaReload() {
        retiring = false;
    }

    public static int apiVersion() {
        return loaded ? nApiVersion() : 0;
    }

    public static boolean nativeBackupFrames() {
        return loaded && (nExtensions() & 1) != 0;
    }

    public static boolean isLibraryLoaded(String basename) {
        return loaded && nImageLoaded(basename);
    }

    public static void register(String path, ClassLoader owner) {
        if (apiVersion() < 2) throw new IllegalStateException("LSP Native API is unavailable");
        nRegister(path, owner);
    }

    private static native int nApiVersion();

    private static native long nExtensions();

    private static native boolean nImageLoaded(String basename);

    private static native void nRegister(String path, ClassLoader owner);
}
