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
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import org.junit.Test;

public class ResourceReadinessTest {
    private ScriptSessionManager manager(DynamicScript script, ResourceBackend backend) {
        return new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                ignored -> {},
                HookBackend.UNAVAILABLE,
                (entry, dex) -> new ScriptSession.LoadedEntry(script, getClass().getClassLoader()),
                LookupEngine.UNAVAILABLE,
                backend);
    }

    private ScriptSession start(ScriptSessionManager manager, long generation) throws Exception {
        return manager.deployCode("script", generation, 1, "entry", ScriptLifecycleTest.NO_DEX);
    }

    @Test
    public void synchronousReadinessWaitsForPublicationAndDeliversOnce() throws Exception {
        AtomicInteger callbacks = new AtomicInteger(), closes = new AtomicInteger();
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<ResourceSubscription> subscription = new AtomicReference<>();
        var manager = manager(
                c -> {
                    subscription.set(c.whenReady(ResourceRequest.application(), value -> {
                        assertEquals("application", value);
                        callbacks.incrementAndGet();
                        delivered.countDown();
                    }));
                    assertEquals(0, callbacks.get());
                    assertTrue(subscription.get().isPending());
                },
                (target, request, ready) -> {
                    ready.accept("application");
                    ready.accept("duplicate");
                    return closes::incrementAndGet;
                });
        ScriptSession session = start(manager, 1);
        assertTrue(delivered.await(5, TimeUnit.SECONDS));
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertEquals(1, callbacks.get());
        assertEquals(1, closes.get());
        assertFalse(subscription.get().isPending());
    }

    @Test
    public void stoppingWhileSubscribeReturnsCancelsItsLateSourceAndQueuedValue() throws Exception {
        CountDownLatch subscribed = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger delivered = new AtomicInteger(), closed = new AtomicInteger();
        AtomicReference<Throwable> result = new AtomicReference<>();
        var manager = manager(
                c -> c.whenReady(ResourceRequest.application(), value -> delivered.incrementAndGet()),
                (target, request, ready) -> {
                    subscribed.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout");
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    ready.accept("late");
                    return closed::incrementAndGet;
                });
        Thread worker = new Thread(() -> {
            try {
                start(manager, 1);
            } catch (Throwable e) {
                result.set(e);
            }
        });
        worker.start();
        ScriptSession pending;
        try {
            assertTrue(subscribed.await(5, TimeUnit.SECONDS));
            pending = manager.pending("script");
            pending.stop();
            assertFalse(pending.awaitStopped(20));
        } finally {
            release.countDown();
            worker.join(5000);
        }
        assertFalse(worker.isAlive());
        assertTrue(pending.awaitStopped(5000));
        assertEquals(0, delivered.get());
        assertEquals(1, closed.get());
        assertTrue(result.get() instanceof ScriptSessionManager.DeployException);
    }

    @Test
    public void updateCancelsOldGenerationAndRejectsLateNotifications() throws Exception {
        List<Consumer<Object>> sources = new CopyOnWriteArrayList<>();
        AtomicInteger closed = new AtomicInteger();
        List<Long> delivered = new CopyOnWriteArrayList<>();
        CountDownLatch callback = new CountDownLatch(1);
        var manager = manager(
                c -> c.whenReady(ResourceRequest.application(), value -> {
                    delivered.add(c.generation());
                    callback.countDown();
                }),
                (target, request, ready) -> {
                    sources.add(ready);
                    return closed::incrementAndGet;
                });
        ScriptSession old = start(manager, 1), next = start(manager, 2);
        assertTrue(old.awaitStopped(5000));
        sources.get(0).accept("old");
        sources.get(1).accept("new");
        sources.get(1).accept("duplicate");
        assertTrue(callback.await(5, TimeUnit.SECONDS));
        next.stop();
        assertTrue(next.awaitStopped(5000));
        assertEquals(Collections.singletonList(2L), delivered);
        assertEquals(2, closed.get());
    }

    @Test
    public void stopDrainsAlreadyAdmittedReadinessBeforeClosingOwnedResources() throws Exception {
        AtomicReference<Consumer<Object>> source = new AtomicReference<>();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean resourceClosed = new AtomicBoolean();
        var manager = manager(
                c -> {
                    c.own(() -> resourceClosed.set(true));
                    c.whenReady(ResourceRequest.application(), value -> {
                        entered.countDown();
                        boolean done = false;
                        while (!done)
                            try {
                                done = release.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException ignored) {
                                /* Deliberately non-cooperative callback. */
                            }
                    });
                },
                (target, request, ready) -> {
                    source.set(ready);
                    return () -> {};
                });
        ScriptSession session = start(manager, 1);
        source.get().accept("ready");
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            session.stop();
            assertFalse(resourceClosed.get());
            assertFalse(session.awaitStopped(20));
        } finally {
            release.countDown();
        }
        assertTrue(session.awaitStopped(5000));
        assertTrue(resourceClosed.get());
    }
}
