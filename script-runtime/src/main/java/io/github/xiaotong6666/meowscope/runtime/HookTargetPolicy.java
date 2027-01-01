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

package io.github.xiaotong6666.meowscope.runtime;

import java.lang.reflect.Executable;
import java.lang.reflect.Modifier;
import java.util.Objects;

/** The same rejection reason can be used by method-discovery previews and actual registration. */
public final class HookTargetPolicy {
    /** Observation-only exceptions. Ordinary hook() retains the full framework control-path rejection. */
    public static String observationRejectionReason(Executable executable, ClassLoader target) {
        Objects.requireNonNull(executable);
        if (executable instanceof java.lang.reflect.Method
                && executable.getDeclaringClass() == android.os.Process.class
                && Modifier.isStatic(executable.getModifiers())) {
            java.lang.reflect.Method method = (java.lang.reflect.Method) executable;
            Class<?>[] parameters = method.getParameterTypes();
            String name = method.getName();
            if (name.equals("getPids")
                            && method.getReturnType() == int[].class
                            && java.util.Arrays.equals(parameters, new Class<?>[] {String.class, int[].class})
                    || name.equals("getPidsForCommands")
                            && method.getReturnType() == int[].class
                            && java.util.Arrays.equals(parameters, new Class<?>[] {String[].class})
                    || name.equals("readProcFile")
                            && method.getReturnType() == boolean.class
                            && java.util.Arrays.equals(parameters, new Class<?>[] {
                                String.class, int[].class, String[].class, long[].class, float[].class
                            })
                    || name.equals("readProcLines")
                            && method.getReturnType() == void.class
                            && java.util.Arrays.equals(
                                    parameters, new Class<?>[] {String.class, String[].class, long[].class}))
                return null;
        }
        return rejectionReason(executable, target);
    }

    private static final String[] RESERVED = {
        "io.github.xiaotong6666.meowscope.control.",
        "io.github.xiaotong6666.meowscope.protocol.",
        "org.luckypray.dexkit.",
        "io.github.kyuubiran.ezxhelper.",
        "io.github.xiaotong6666.meowscope.lookup.",
        "io.github.xiaotong6666.meowscope.runtime.",
        "io.github.xiaotong6666.meowscope.scriptapi.",
        "io.github.xiaotong6666.meowscope.bundle.",
        "io.github.xiaotong6666.meowscope.module.",
        "io.github.libxposed.",
        "java.lang.",
        "java.util.",
        "java.nio.",
        "jdk.internal.",
        "sun.",
        "dalvik.system.",
        "libcore."
    };
    private static final String[] CONTROL = {
        "android.os.Binder", "android.os.Parcel", "android.os.Process", "android.os.ServiceManager",
        "android.os.Looper", "android.os.MessageQueue", "android.os.Handler", "android.system."
    };

    public static String rejectionReason(Executable executable, ClassLoader target) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            Objects.requireNonNull(executable);
            Objects.requireNonNull(target);
            Class<?> declaring = executable.getDeclaringClass();
            String name = declaring.getName();
            for (String prefix : RESERVED)
                if (name.startsWith(prefix)) return "Protected runtime/platform dependency: " + name;
            for (String prefix : CONTROL)
                if (name.equals(prefix)
                        || name.startsWith(prefix + "$")
                        || prefix.endsWith(".") && name.startsWith(prefix))
                    return "Protected framework control path: " + name;
            if (Modifier.isAbstract(executable.getModifiers()))
                return "Abstract method has no executable implementation";
            ClassLoader loader = declaring.getClassLoader(), runtime = ScriptSession.class.getClassLoader();
            boolean application = ancestor(target, loader);
            if (!application
                    && loader != null
                    && (ancestor(runtime, loader) || ancestor(loader, runtime))
                    && !ancestor(loader, target)) return "Framework/module implementation ClassLoader is protected";
            return null;
        }
    }

    private static boolean ancestor(ClassLoader parent, ClassLoader loader) {
        if (parent == null) return false;
        for (ClassLoader current = loader; current != null; current = current.getParent())
            if (current == parent) return true;
        return false;
    }

    static void validate(Executable executable, ClassLoader target) {
        String reason = rejectionReason(executable, target);
        if (reason != null) throw new IllegalArgumentException(reason);
    }

    private HookTargetPolicy() {}
}
