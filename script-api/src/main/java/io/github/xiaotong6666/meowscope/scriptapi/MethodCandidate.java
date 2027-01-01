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

package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.*;

/** Detached metadata only: no MethodData, Bridge, native token, Class, Method or ClassLoader. */
public final class MethodCandidate {
    private final String descriptor, declaringClass, name, returnType, rejection;
    private final List<String> parameters;
    private final int modifiers;
    private final LookupSource source;

    public MethodCandidate(
            String descriptor,
            String declaringClass,
            String name,
            List<String> parameters,
            String returnType,
            int modifiers,
            LookupSource source,
            String rejection) {
        this.descriptor = Objects.requireNonNull(descriptor);
        this.declaringClass = Objects.requireNonNull(declaringClass);
        this.name = Objects.requireNonNull(name);
        this.parameters = Collections.unmodifiableList(new ArrayList<>(parameters));
        this.returnType = Objects.requireNonNull(returnType);
        this.modifiers = modifiers;
        this.source = Objects.requireNonNull(source);
        this.rejection = rejection;
    }

    public String descriptor() {
        return descriptor;
    }

    public String declaringClass() {
        return declaringClass;
    }

    public String name() {
        return name;
    }

    public List<String> parameters() {
        return parameters;
    }

    public String returnType() {
        return returnType;
    }

    public int modifiers() {
        return modifiers;
    }

    public LookupSource source() {
        return source;
    }

    public String rejectionReason() {
        return rejection;
    }
}
