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

package io.github.xiaotong6666.meowscope.testtarget;

/** Controlled targets for the official libxposed example's invocation patterns. */
public final class LspApiProbe {
    public static volatile boolean applicationConstructed;

    private LspApiProbe() {}

    public static class Parent {
        public String label;
        public int calls;

        public Parent(String label) {
            this.label = label;
        }

        public String method(String first, Object second) {
            calls++;
            return "base:" + label + ":" + first + ":" + second;
        }
    }

    public static final class Child extends Parent {
        public int childInitialized = 7;

        public Child(String label) {
            super(label);
        }

        @Override
        public String method(String first, Object second) {
            calls++;
            return "child:" + label + ":" + first + ":" + second;
        }
    }

    public static final class Initializer {
        public static String value;

        static {
            value = "initialized";
        }
    }
}
