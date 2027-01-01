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

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import java.lang.reflect.Modifier;

public final class ScriptEntryLoader {
    public DynamicScript load(ClassLoader loader, String name) throws Exception {
        if (name == null || !name.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw new IllegalArgumentException("Invalid entry class");
        Class<?> entry = Class.forName(name, false, loader);
        if (entry.getClassLoader() != loader
                || !DynamicScript.class.isAssignableFrom(entry)
                || !Modifier.isPublic(entry.getModifiers())
                || Modifier.isAbstract(entry.getModifiers()))
            throw new IllegalArgumentException("Entry must be a public script supplied by this DEX");
        return (DynamicScript) entry.getConstructor().newInstance();
    }
}
