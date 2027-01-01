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

import java.util.Objects;

/** A readiness dependency, independent of whether a script was deployed live or at startup. */
public final class ResourceRequest {
    public enum Kind {
        APPLICATION,
        CLASS,
        LIBRARY
    }

    public final Kind kind;
    public final String name;

    private ResourceRequest(Kind kind, String name) {
        this.kind = kind;
        this.name = name;
    }

    /** Value is the target Application Context, exposed as Object to keep the SDK Android-independent. */
    public static ResourceRequest application() {
        return new ResourceRequest(Kind.APPLICATION, "");
    }

    /** Value is a Class resolved without initialization through the target ClassLoader. */
    public static ResourceRequest classNamed(String name) {
        Objects.requireNonNull(name);
        if (name.length() > 255 || !name.matches("[A-Za-z_$][A-Za-z0-9_$.]*"))
            throw new IllegalArgumentException("Invalid class name");
        return new ResourceRequest(Kind.CLASS, name);
    }

    /** Value is the requested basename; readiness does not promise constructor/first-call interception. */
    public static ResourceRequest library(String name) {
        Objects.requireNonNull(name);
        if (name.length() > 160 || !name.matches("lib[A-Za-z0-9_.+-]+\\.so"))
            throw new IllegalArgumentException("Invalid library basename");
        return new ResourceRequest(Kind.LIBRARY, name);
    }
}
