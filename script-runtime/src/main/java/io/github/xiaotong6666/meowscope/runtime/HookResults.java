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
import java.lang.reflect.Method;

/** Validate before returning to the framework, whose mismatch diagnostics may themselves use hooked APIs. */
final class HookResults {
    static Object validate(Executable executable, Object value) {
        if (!(executable instanceof Method)) return null;
        Class<?> type = ((Method) executable).getReturnType();
        if (type == void.class) return null;
        Class<?> expected = type;
        if (type == boolean.class) expected = Boolean.class;
        else if (type == byte.class) expected = Byte.class;
        else if (type == short.class) expected = Short.class;
        else if (type == char.class) expected = Character.class;
        else if (type == int.class) expected = Integer.class;
        else if (type == long.class) expected = Long.class;
        else if (type == float.class) expected = Float.class;
        else if (type == double.class) expected = Double.class;
        if (value == null ? type.isPrimitive() : !expected.isInstance(value))
            throw new IllegalArgumentException("Hook returned incompatible value for " + executable);
        return value;
    }

    private HookResults() {}
}
