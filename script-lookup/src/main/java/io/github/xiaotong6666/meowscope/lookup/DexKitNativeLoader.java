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
                    String message = "Cannot load module DexKit native library";
                    if (moduleNativeDirectory != null && !new File(moduleNativeDirectory).isDirectory())
                        message =
                                "NATIVE_RESTART_REQUIRED: restart target after updating MeowScope; module native directory="
                                        + moduleNativeDirectory;
                    try {
                        android.util.Log.w(
                                "meowscope-connect",
                                "dexkit_load_failed uid=" + android.os.Process.myUid() + " pid="
                                        + android.os.Process.myPid() + " " + message,
                                error);
                    } catch (Throwable ignoredLog) {
                        // Preserve the native failure even if a raw framework hook intercepts logging.
                    }
                    throw new LookupException(LookupException.Code.NATIVE_LOAD_FAILED, message, error);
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
