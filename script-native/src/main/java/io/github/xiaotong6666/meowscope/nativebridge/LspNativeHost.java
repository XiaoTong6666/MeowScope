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
        File library = nativeDirectory == null ? null : new File(nativeDirectory, "libmeowscope_native.so");
        if (library == null || !library.isFile()) {
            String message =
                    "NATIVE_RESTART_REQUIRED: restart target after updating MeowScope; module library=" + library;
            try {
                android.util.Log.w(
                        "meowscope-connect",
                        "native_load_unavailable uid=" + android.os.Process.myUid() + " pid="
                                + android.os.Process.myPid() + " " + message);
            } catch (Throwable ignored) {
                // Diagnostics cannot replace the restart instruction.
            }
            throw new IllegalStateException(message);
        }
        System.load(library.getAbsolutePath());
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
