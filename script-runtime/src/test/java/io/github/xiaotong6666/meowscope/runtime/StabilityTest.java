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

import static io.github.xiaotong6666.meowscope.runtime.ScriptLifecycleTest.*;
import static org.junit.Assert.*;

import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class StabilityTest {
    private ScriptSessionManager manager(
            FakeBackend backend,
            java.util.function.Function<String, DynamicScript> source,
            java.util.function.Consumer<String> logger) {
        return new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                logger,
                backend,
                (entry, dex) -> new ScriptSession.LoadedEntry(source.apply(entry), new ClassLoader() {}));
    }

    private ScriptSession deploy(ScriptSessionManager manager, long generation) throws Exception {
        return manager.deployCode("stability", generation, 1, "code", NO_DEX);
    }

    private ScriptHookRegistry.Spec spec(Object reference) throws Exception {
        for (Field field : reference.getClass().getDeclaredFields()) {
            if (field.getType() == ScriptHookRegistry.Spec.class) {
                field.setAccessible(true);
                return (ScriptHookRegistry.Spec) field.get(reference);
            }
        }
        throw new AssertionError("Missing callback owner");
    }

    @Test
    public void retainedTokensAndFrameworkSnapshotsReleaseAllCallbackRevisionsAfterDrain() throws Throwable {
        FakeBackend backend = new FakeBackend();
        var manager = manager(backend, entry -> context -> {}, ignored -> {});
        var session = deploy(manager, 1);
        List<Object> retained = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            final int version = i;
            retained.add(session.hook(VALUE, "value", chain -> "v" + version));
            retained.add(backend.live.get("stability:value").callback);
        }
        assertEquals(
                "v0", backend.chain(Collections.singletonList((HookCallback) retained.get(1)), 0, new Object[] {"x"}));
        for (Object reference : retained) assertNotNull(spec(reference).callback);
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertNull(session.scriptClassLoader());
        for (Object reference : retained) assertNull("Stale reference pins script callback", spec(reference).callback);
        assertEquals(
                "original:x",
                backend.chain(Collections.singletonList((HookCallback) retained.get(1)), 0, new Object[] {"x"}));
        assertFalse(((ScriptHook) retained.get(0)).isActive());
    }

    private static final class Explosive extends RuntimeException {
        @Override
        public String getMessage() {
            throw new AssertionError("Script diagnostics invoked");
        }

        @Override
        public String toString() {
            throw new AssertionError("Script diagnostics invoked");
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            throw new AssertionError("Script diagnostics invoked");
        }
    }

    @Test
    public void callbackErrorsPassThroughButHistoryAndLogsStayBounded() throws Throwable {
        FakeBackend backend = new FakeBackend();
        List<String> logs = new ArrayList<>();
        var manager = manager(
                backend,
                entry -> context -> context.hook(VALUE, "value", chain -> {
                    throw new Explosive();
                }),
                logs::add);
        var session = deploy(manager, 1);
        for (int i = 0; i < 1000; i++) assertThrows(Explosive.class, () -> backend.invoke("x"));
        var snapshot = session.snapshot();
        assertEquals(ScriptSession.State.ACTIVE, snapshot.state);
        assertEquals(1000, snapshot.failureCount);
        assertEquals("callback", snapshot.failurePhase);
        assertEquals(Explosive.class.getName(), snapshot.failureType);
        assertNull(session.failure());
        assertTrue("Callback error flood must be rate limited", logs.size() <= 12);
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertEquals(ScriptSession.State.STOPPED, session.state());
        assertEquals(1000, session.snapshot().failureCount);
    }

    @Test
    public void terminalHistoryNeverOwnsScriptThrowableOrBacktrace() throws Exception {
        FakeBackend backend = new FakeBackend();
        var manager = manager(
                backend,
                entry -> context -> {
                    throw new Explosive();
                },
                ignored -> {});
        var thrown = assertThrows(ScriptSessionManager.DeployException.class, () -> deploy(manager, 1));
        var session = thrown.session;
        assertTrue(session.awaitStopped(5000));
        assertTrue(thrown.getCause() instanceof Explosive);
        assertNotSame(thrown.getCause(), session.failure());
        assertNull(session.failure().getCause());
        assertEquals(0, session.failure().getSuppressed().length);
        assertEquals(0, session.failure().getStackTrace().length);
        assertEquals(Explosive.class.getName(), session.snapshot().failureType);
        assertEquals("start", session.snapshot().failurePhase);
        assertNull(session.scriptClassLoader());
    }

    @Test
    public void activationDoesNotChainOldSessionsAndNewStatusDoesNotHideOldTask() throws Exception {
        FakeBackend backend = new FakeBackend();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger queued = new AtomicInteger(), closed = new AtomicInteger();
        var manager = manager(
                backend,
                entry -> context -> {
                    if (context.generation() != 1) return;
                    context.onClose(closed::incrementAndGet);
                    context.execute(() -> {
                        entered.countDown();
                        while (release.getCount() > 0)
                            try {
                                release.await();
                            } catch (InterruptedException ignored) {
                            }
                    });
                    context.execute(queued::incrementAndGet);
                },
                ignored -> {});
        ScriptSession first = null, second = null;
        try {
            first = deploy(manager, 1);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            second = deploy(manager, 2);
            assertEquals(ScriptSession.State.ACTIVE, second.state());
            assertFalse(first.isTerminated());
            assertEquals(1, manager.retiringCount("stability", 2));
            assertEquals(0, manager.retiringCount("another", 2));
            assertEquals(0, manager.retiringCount("stability", 1));
            assertEquals(0, queued.get());
            assertEquals(0, closed.get());
            Field activation = ScriptSession.class.getDeclaredField("activated");
            activation.setAccessible(true);
            Object callback = activation.get(second);
            int checked = 0;
            for (Field field : callback.getClass().getDeclaredFields())
                if (field.getType() == AtomicReference.class) {
                    field.setAccessible(true);
                    assertNull(
                            "Activation closure retains previous session",
                            ((AtomicReference<?>) field.get(callback)).get());
                    checked++;
                }
            assertEquals(1, checked);
        } finally {
            release.countDown();
            manager.close();
            if (first != null) assertTrue(first.awaitStopped(5000));
            if (second != null) assertTrue(second.awaitStopped(5000));
        }
        assertEquals(1, closed.get());
        assertEquals(0, queued.get());
        assertEquals(0, manager.retiringCount());
    }
}
