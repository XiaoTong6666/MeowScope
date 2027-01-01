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

package io.github.xiaotong6666.meowscope.module;

import io.github.libxposed.api.*;
import io.github.libxposed.api.error.*;
import java.util.LinkedHashMap;
import java.util.Map;

final class LspApiNames {
    private LspApiNames() {}

    static Map<String, String> current() {
        // Build source names at runtime: the framework rewrites complete API names in module DEX.
        String source = "L" + String.join("/", "io", "github", "libxposed", "api") + "/";
        Map<String, String> names = new LinkedHashMap<>();
        add(names, source + "XposedInterface;", XposedInterface.class);
        add(names, source + "XposedModule;", XposedModule.class);
        add(names, source + "XposedModuleInterface;", XposedModuleInterface.class);
        add(names, source + "XposedInterfaceWrapper;", XposedInterfaceWrapper.class);
        add(names, source + "error/XposedFrameworkError;", XposedFrameworkError.class);
        add(names, source + "error/HookFailedError;", HookFailedError.class);
        return names;
    }

    private static void add(Map<String, String> names, String source, Class<?> actual) {
        names.put(source, "L" + actual.getName().replace('.', '/') + ";");
    }
}
