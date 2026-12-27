package io.github.xiaotong6666.meowscope.lookup;

import io.github.xiaotong6666.meowscope.runtime.RuntimeScope;
import io.github.xiaotong6666.meowscope.scriptapi.LookupException;
import java.io.File;

/** Loaded once per module ClassLoader; no target-app native path or writable extracted executable. */
public final class DexKitNativeLoader {
    private static volatile String loadedFrom;
    private static final Object LOCK = new Object();
    private static boolean retiring;
    private static boolean attempted;
    private final String moduleNativeDirectory;

    public DexKitNativeLoader(String moduleNativeDirectory) {
        this.moduleNativeDirectory = moduleNativeDirectory;
    }

    public String ensureLoaded() throws LookupException {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            synchronized (LOCK) {
                if (retiring)
                    throw new LookupException(
                            LookupException.Code.NATIVE_LOAD_FAILED, "Framework generation is retiring");
                if (loadedFrom != null) return loadedFrom;
                attempted = true;
                try {
                    File library =
                            moduleNativeDirectory == null ? null : new File(moduleNativeDirectory, "libdexkit.so");
                    if (library != null && library.isFile()) {
                        System.load(library.getAbsolutePath());
                        loadedFrom = library.getAbsolutePath();
                    } else {
                        System.loadLibrary("dexkit");
                        loadedFrom = "module ClassLoader: dexkit";
                    }
                    return loadedFrom;
                } catch (LinkageError | SecurityException error) {
                    throw new LookupException(
                            LookupException.Code.NATIVE_LOAD_FAILED, "Cannot load module DexKit native library", error);
                }
            }
        }
    }

    /** DexKit has no verified whole-ClassLoader reload contract; fence first native use during retirement. */
    public static boolean prepareJavaReload() {
        synchronized (LOCK) {
            if (attempted) return false;
            retiring = true;
            return true;
        }
    }

    public static void cancelJavaReload() {
        synchronized (LOCK) {
            retiring = false;
        }
    }

    public String loadedFrom() {
        return loadedFrom;
    }
}
