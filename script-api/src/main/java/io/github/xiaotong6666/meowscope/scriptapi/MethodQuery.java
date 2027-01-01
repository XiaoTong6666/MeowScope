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

/** Exact name/type/string filters. No arbitrary native/SQL expression or global ClassLoader state. */
public final class MethodQuery {
    public enum Mode {
        DEX,
        REFLECTION
    }

    private final Mode mode;
    private final String declaringClass, packagePrefix, name, returnType;
    private final List<String> parameters, strings;
    private final int required, forbidden, limit;

    private MethodQuery(Builder b) {
        mode = b.mode;
        declaringClass = b.declaringClass;
        packagePrefix = b.packagePrefix;
        name = b.name;
        returnType = b.returnType;
        parameters = b.parameters == null ? null : Collections.unmodifiableList(new ArrayList<>(b.parameters));
        strings = Collections.unmodifiableList(new ArrayList<>(b.strings));
        required = b.required;
        forbidden = b.forbidden;
        limit = b.limit;
        if (mode == Mode.REFLECTION && (declaringClass == null || packagePrefix != null || !strings.isEmpty()))
            throw new IllegalArgumentException("Reflection requires a class and does not support APK/string filters");
        if (declaringClass != null && packagePrefix != null)
            throw new IllegalArgumentException("Use a declaring class or package prefix, not both");
        if ((required & forbidden) != 0) throw new IllegalArgumentException("Conflicting modifiers");
    }

    public static Builder dex() {
        return new Builder(Mode.DEX);
    }

    public static Builder reflection(String declaringClass) {
        return new Builder(Mode.REFLECTION).declaringClass(declaringClass);
    }

    public Mode mode() {
        return mode;
    }

    public String declaringClass() {
        return declaringClass;
    }

    public String packagePrefix() {
        return packagePrefix;
    }

    public String name() {
        return name;
    }

    public String returnType() {
        return returnType;
    }

    public List<String> parameters() {
        return parameters;
    }

    public List<String> usingStrings() {
        return strings;
    }

    public int requiredModifiers() {
        return required;
    }

    public int forbiddenModifiers() {
        return forbidden;
    }

    public int limit() {
        return limit;
    }

    public static final class Builder {
        private final Mode mode;
        private String declaringClass, packagePrefix, name, returnType;
        private List<String> parameters;
        private final List<String> strings = new ArrayList<>();
        private int required, forbidden, limit = 64;

        private Builder(Mode mode) {
            this.mode = mode;
        }

        public Builder declaringClass(String value) {
            declaringClass = className(value);
            return this;
        }

        public Builder packagePrefix(String value) {
            packagePrefix = className(value);
            return this;
        }

        public Builder name(String value) {
            if (value == null || value.length() > 200 || !value.matches("[A-Za-z_$][A-Za-z0-9_$]*"))
                throw new IllegalArgumentException("Invalid method name");
            name = value;
            return this;
        }

        public Builder returns(String value) {
            returnType = typeName(value, true);
            return this;
        }

        public Builder parameters(String... values) {
            if (values == null || values.length > 32) throw new IllegalArgumentException("Invalid parameter count");
            parameters = new ArrayList<>();
            for (String value : values) parameters.add(typeName(value, false));
            return this;
        }

        public Builder usingStrings(String... values) {
            Objects.requireNonNull(values);
            for (String value : values) {
                if (value == null || value.isEmpty() || value.length() > 512 || strings.size() >= 8)
                    throw new IllegalArgumentException("Invalid string filter");
                strings.add(value);
            }
            return this;
        }

        public Builder requireModifiers(int value) {
            required = modifiers(value);
            return this;
        }

        public Builder forbidModifiers(int value) {
            forbidden = modifiers(value);
            return this;
        }

        public Builder limit(int value) {
            if (value < 1 || value > 128) throw new IllegalArgumentException("Result limit must be 1..128");
            limit = value;
            return this;
        }

        public MethodQuery build() {
            return new MethodQuery(this);
        }
    }

    private static int modifiers(int value) {
        if ((value & ~0xffff) != 0) throw new IllegalArgumentException("Invalid modifier mask");
        return value;
    }

    private static String className(String value) {
        if (value == null
                || value.length() > 512
                || !value.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"))
            throw new IllegalArgumentException("Invalid class/package name");
        return value;
    }

    private static String typeName(String value, boolean allowVoid) {
        Objects.requireNonNull(value);
        String base = value;
        while (base.endsWith("[]")) base = base.substring(0, base.length() - 2);
        className(base);
        if (base.equals("void") && (!allowVoid || !value.equals("void")))
            throw new IllegalArgumentException("Invalid void type");
        if (value.length() > 512) throw new IllegalArgumentException("Type name too long");
        return value;
    }
}
