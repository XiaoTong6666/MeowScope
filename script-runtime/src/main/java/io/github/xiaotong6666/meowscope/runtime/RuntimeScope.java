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

/** Thread-confined runtime suppression. Its bootstrap primitives are protected by HookTargetPolicy. */
public final class RuntimeScope {
    private static final class State {
        int internal;
        int owners;
        Frame frames;
    }

    private static final ThreadLocal<State> LOCAL = ThreadLocal.withInitial(State::new);

    public static final class Internal implements AutoCloseable {
        private final State state;
        private final int previous;
        private final Thread thread = Thread.currentThread();
        private boolean closed;

        private Internal(State state) {
            this.state = state;
            previous = state.internal;
            state.internal++;
            state.owners++;
        }

        @Override
        public void close() {
            if (Thread.currentThread() != thread)
                throw new IllegalStateException("Runtime scope belongs to another thread");
            if (!closed) {
                state.internal = previous;
                state.owners--;
                release(state);
                closed = true;
            }
        }
    }

    static final class Frame implements AutoCloseable {
        final State state;
        final String key;
        final Frame previous;

        Frame(State state, String key) {
            this.state = state;
            this.key = key;
            previous = state.frames;
            state.frames = this;
        }

        @Override
        public void close() {
            state.frames = previous;
            release(state);
        }
    }

    @FunctionalInterface
    interface UserCall<T> {
        T run() throws Throwable;
    }

    public static Internal internal() {
        return new Internal(LOCAL.get());
    }

    static boolean suppressed(String key) {
        State state = LOCAL.get();
        try {
            if (state.internal != 0) return true;
            for (Frame frame = state.frames; frame != null; frame = frame.previous)
                if (frame.key.equals(key)) return true;
            return false;
        } finally {
            release(state);
        }
    }

    static Frame callback(String key) {
        return new Frame(LOCAL.get(), key);
    }

    static <T> T user(UserCall<T> call) throws Throwable {
        State state = LOCAL.get();
        int previous = state.internal;
        state.owners++;
        state.internal = 0;
        try {
            return call.run();
        } finally {
            state.internal = previous;
            state.owners--;
            release(state);
        }
    }

    private static void release(State state) {
        if (state.owners == 0 && state.frames == null) LOCAL.remove();
    }

    private RuntimeScope() {}
}
