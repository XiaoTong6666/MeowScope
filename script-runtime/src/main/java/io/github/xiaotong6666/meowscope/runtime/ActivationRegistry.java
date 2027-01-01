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

import java.util.*;
import java.util.concurrent.Callable;

/** Process-owned deduplication before the manager's strict generation admission. Never retains Throwables. */
public final class ActivationRegistry<T> {
    public static final class Activation<T> {
        public final long generation;
        public final String fingerprint;
        private volatile boolean complete;
        private volatile T value;
        private volatile String failure;

        private Activation(long generation, String fingerprint) {
            this.generation = generation;
            this.fingerprint = fingerprint;
        }

        public boolean complete() {
            return complete;
        }

        public T value() {
            return value;
        }

        public String failure() {
            return failure;
        }
    }

    private final Map<String, Activation<T>> slots = new HashMap<>();
    private boolean closed;

    public Activation<T> activate(String id, long generation, String fingerprint, Callable<T> work) throws Exception {
        if (id == null
                || !id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
                || generation < 1
                || fingerprint == null
                || fingerprint.length() > 1024
                || fingerprint.isEmpty()) throw new IllegalArgumentException("Invalid activation identity");
        Objects.requireNonNull(work);
        Activation<T> attempt;
        synchronized (slots) {
            if (closed) throw new IllegalStateException("Activation admission closed");
            Activation<T> previous = slots.get(id);
            if (previous != null) {
                if (generation < previous.generation) throw new IllegalStateException("Stale activation generation");
                if (generation == previous.generation) {
                    if (!fingerprint.equals(previous.fingerprint))
                        throw new IllegalArgumentException("Activation conflict");
                    return previous;
                }
                if (!previous.complete) throw new IllegalStateException("Activation is still running");
            } else if (slots.size() >= 64) throw new IllegalStateException("Activation ID limit exceeded");
            attempt = new Activation<>(generation, fingerprint);
            slots.put(id, attempt);
        }
        try {
            attempt.value = work.call();
            return attempt;
        } catch (Throwable error) {
            attempt.failure = error.getClass().getName();
            if (error instanceof Exception) throw (Exception) error;
            throw (Error) error;
        } finally {
            attempt.complete = true;
        }
    }

    public void close() {
        synchronized (slots) {
            closed = true;
        }
    }

    public Activation<T> latest(String id) {
        synchronized (slots) {
            return slots.get(id);
        }
    }
}
