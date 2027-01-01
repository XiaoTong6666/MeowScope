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

import static org.junit.Assert.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class ActivationRegistryTest {
    @Test
    public void concurrentReplayDoesNotExecuteOrBlock() throws Exception {
        var registry = new ActivationRegistry<String>();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                registry.activate("script", 1, "sha", () -> {
                    entered.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout");
                    return "session";
                });
            } catch (Throwable failure) {
                error.set(failure);
            }
        });
        worker.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var duplicate = registry.activate("script", 1, "sha", () -> {
                throw new AssertionError("replayed");
            });
            assertFalse(duplicate.complete());
            assertThrows(
                    IllegalArgumentException.class, () -> registry.activate("script", 1, "different", () -> "bad"));
            assertThrows(IllegalStateException.class, () -> registry.activate("script", 2, "new", () -> "bad"));
            registry.close();
            assertThrows(IllegalStateException.class, () -> registry.activate("other", 1, "sha", () -> "bad"));
        } finally {
            release.countDown();
            worker.join(5000);
        }
        assertFalse(worker.isAlive());
        assertNull(error.get());
        assertTrue(registry.latest("script").complete());
        assertEquals("session", registry.latest("script").value());
    }

    @Test
    public void failuresConsumeGenerationAndKeepOnlyFailureType() throws Exception {
        var registry = new ActivationRegistry<String>();
        assertThrows(
                IllegalArgumentException.class,
                () -> registry.activate("script", 3, "bad", () -> {
                    throw new IllegalArgumentException("must not retain script data");
                }));
        var failed = registry.activate("script", 3, "bad", () -> {
            throw new AssertionError("replayed");
        });
        assertTrue(failed.complete());
        assertEquals("java.lang.IllegalArgumentException", failed.failure());
        assertNull(failed.value());
        assertThrows(IllegalStateException.class, () -> registry.activate("script", 2, "old", () -> "bad"));
        var next = registry.activate("script", 4, "good", () -> "next");
        assertEquals("java.lang.IllegalArgumentException", failed.failure());
        assertTrue(failed.complete()); // A request retaining its attempt survives latest-slot replacement.
        assertEquals("next", next.value());
        assertSame(next, registry.activate("script", 4, "good", () -> "duplicate"));
    }

    @Test
    public void boundedHistoryCannotEvictConsumedIdsAndRestartThem() throws Exception {
        var registry = new ActivationRegistry<Integer>();
        for (int i = 0; i < 64; i++) registry.activate("id" + i, 1, "sha", () -> 1);
        assertThrows(IllegalStateException.class, () -> registry.activate("overflow", 1, "sha", () -> 2));
        assertEquals(
                Integer.valueOf(2), registry.activate("id0", 2, "sha", () -> 2).value());
    }
}
