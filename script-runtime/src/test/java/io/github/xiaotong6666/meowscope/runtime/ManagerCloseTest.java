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

import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class ManagerCloseTest {
    @Test
    public void delayedDisableOnlyStopsObservedGenerations() throws Exception {
        var manager = manager(context -> {}, new AtomicInteger());
        ScriptSession old = manager.deployCode("id", 1, 1, "entry", ScriptLifecycleTest.NO_DEX);
        ScriptSession next = manager.deployCode("id", 2, 1, "entry", ScriptLifecycleTest.NO_DEX);
        manager.stopThrough("id", 1);
        assertTrue(old.awaitStopped(5000));
        assertEquals(ScriptSession.State.ACTIVE, next.state());
        manager.stopThrough("id", 2);
        assertTrue(next.awaitStopped(5000));
    }

    private ScriptSessionManager manager(DynamicScript script, AtomicInteger loads) {
        return new ScriptSessionManager(
                new ScriptTarget("fixture", "fixture", getClass().getClassLoader()),
                ignored -> {},
                HookBackend.UNAVAILABLE,
                (name, dex) -> {
                    loads.incrementAndGet();
                    return new ScriptSession.LoadedEntry(script, getClass().getClassLoader());
                });
    }

    @Test
    public void closedManagerCannotAllocateOrRunAnotherEntry() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        var manager = manager(context -> {}, loads);
        manager.close();
        manager.close();
        try {
            manager.deployCode("late", 1, 1, "entry", ScriptLifecycleTest.NO_DEX);
            fail();
        } catch (IllegalStateException expected) {
        }
        assertEquals(0, loads.get());
        assertNull(manager.pending("late"));
    }

    @Test
    public void closeRevokesPendingStartButRetainsItsResourcesUntilExit() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean closed = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var manager = manager(
                context -> {
                    context.onClose(() -> closed.set(true));
                    entered.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout");
                },
                new AtomicInteger());
        Thread thread = new Thread(() -> {
            try {
                manager.deployCode("pending", 1, 1, "entry", ScriptLifecycleTest.NO_DEX);
                failure.set(new AssertionError("Published after close"));
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        thread.start();
        ScriptSession pending = null;
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            pending = manager.pending("pending");
            assertNotNull(pending);
            manager.close();
            assertEquals(ScriptSession.State.STOPPING, pending.state());
            assertFalse(closed.get());
            assertFalse(pending.awaitStopped(20));
            try {
                manager.deployCode("late", 1, 1, "entry", ScriptLifecycleTest.NO_DEX);
                fail();
            } catch (IllegalStateException expected) {
            }
        } finally {
            release.countDown();
            thread.join(5000);
        }
        assertFalse(thread.isAlive());
        assertTrue(pending.awaitStopped(5000));
        assertTrue(closed.get());
        assertTrue(failure.get() instanceof ScriptSessionManager.DeployException);
    }
}
