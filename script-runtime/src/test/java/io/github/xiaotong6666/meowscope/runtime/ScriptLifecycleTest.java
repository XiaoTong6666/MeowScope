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
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;
import org.junit.Test;

public class ScriptLifecycleTest {
    static final Method VALUE, EXTRA;

    static {
        try {
            VALUE = io.github.xiaotong6666.meowscope.fixtures.HookSubject.class.getMethod("value", String.class);
            EXTRA = io.github.xiaotong6666.meowscope.fixtures.HookSubject.class.getMethod("extra", String.class);
        } catch (Exception error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    static final ByteBuffer[] NO_DEX = new ByteBuffer[0];

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Latch timeout");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    static final class FakeBackend implements HookBackend {
        final Map<String, FakeHandle> live = new LinkedHashMap<>();
        final Set<Integer> failReplaceAt = new HashSet<>();
        int installs, replacements, failUnhook;

        public synchronized Handle install(Executable method, String id, HookCallback callback) {
            installs++;
            FakeHandle handle = new FakeHandle(method, id, callback);
            live.put(id, handle);
            return handle;
        }

        final class FakeHandle implements Handle {
            final Executable method;
            final String id;
            final HookCallback callback;
            boolean valid = true;

            FakeHandle(Executable method, String id, HookCallback callback) {
                this.method = method;
                this.id = id;
                this.callback = callback;
            }

            public Handle replace(HookCallback callback) {
                synchronized (FakeBackend.this) {
                    if (!valid) throw new IllegalStateException("Stale handle");
                    if (failReplaceAt.contains(++replacements))
                        throw new IllegalStateException("Injected replacement failure");
                    FakeHandle replacement = new FakeHandle(method, id, callback);
                    valid = false;
                    live.put(id, replacement);
                    return replacement;
                }
            }

            public void unhook() {
                synchronized (FakeBackend.this) {
                    if (!valid) return;
                    if (failUnhook > 0) {
                        failUnhook--;
                        throw new IllegalStateException("Injected detach failure");
                    }
                    valid = false;
                    live.remove(id, this);
                }
            }
        }

        Object invoke(String arg) throws Throwable {
            List<HookCallback> callbacks = new ArrayList<>();
            synchronized (this) {
                for (FakeHandle handle : live.values()) if (handle.method.equals(VALUE)) callbacks.add(handle.callback);
            }
            return chain(callbacks, 0, new Object[] {arg});
        }

        Object chain(List<HookCallback> callbacks, int i, Object[] args) throws Throwable {
            if (i == callbacks.size())
                return io.github.xiaotong6666.meowscope.fixtures.HookSubject.value((String) args[0]);
            return callbacks.get(i).intercept(new HookChain() {
                public Executable executable() {
                    return VALUE;
                }

                public Object thisObject() {
                    return null;
                }

                public List<Object> arguments() {
                    return Collections.unmodifiableList(Arrays.asList(args));
                }

                public Object proceed() throws Throwable {
                    return chain(callbacks, i + 1, args);
                }

                public Object proceed(Object[] changed) throws Throwable {
                    return chain(callbacks, i + 1, changed);
                }

                public Object proceedWith(Object receiver, Object[] changed) throws Throwable {
                    return chain(callbacks, i + 1, changed);
                }
            });
        }
    }

    private ScriptSessionManager manager(FakeBackend backend, Function<String, DynamicScript> code) {
        return new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                ignored -> {},
                backend,
                (entry, dexes) -> new ScriptSession.LoadedEntry(
                        code.apply(entry), getClass().getClassLoader()));
    }

    private ScriptSession deploy(ScriptSessionManager manager, long generation, String entry) throws Exception {
        return manager.deployCode("script", generation, 1, entry, NO_DEX);
    }

    private void stop(ScriptSession session) throws Exception {
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void runtimeDependenciesAndBootMethodsAreRejectedBeforeBackendRegistration() throws Exception {
        FakeBackend backend = new FakeBackend();
        var manager = manager(backend, entry -> context -> {});
        var session = deploy(manager, 1, "code");
        assertThrows(
                IllegalArgumentException.class,
                () -> session.hook(ThreadLocal.class.getMethod("get"), "unsafe", HookChain::proceed));
        assertThrows(
                IllegalArgumentException.class,
                () -> session.hook(ScriptSession.class.getMethod("state"), "runtime", HookChain::proceed));
        assertThrows(
                IllegalArgumentException.class,
                () -> session.hook(ScriptTarget.class.getMethod("packageName"), "sdk", HookChain::proceed));
        assertEquals(0, backend.installs);
        assertNull(HookTargetPolicy.rejectionReason(
                java.io.File.class.getMethod("exists"), getClass().getClassLoader()));
        assertNull(HookTargetPolicy.rejectionReason(
                java.net.URI.class.getMethod("getScheme"), getClass().getClassLoader()));
        assertNotNull(HookTargetPolicy.rejectionReason(
                java.util.ArrayList.class.getMethod("size"), getClass().getClassLoader()));

        stop(session);
    }

    @Test
    public void runtimeLoggingIsSuppressedButBusinessCallbacksRemainObservable() throws Throwable {
        FakeBackend backend = new FakeBackend();
        AtomicInteger callbacks = new AtomicInteger();
        var manager = new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                line -> {
                    try {
                        backend.invoke("runtime-log");
                    } catch (Throwable error) {
                        throw new AssertionError(error);
                    }
                },
                backend,
                (entry, dexes) -> new ScriptSession.LoadedEntry(
                        context -> {
                            context.hook(VALUE, "value", chain -> {
                                callbacks.incrementAndGet();
                                context.log("from callback");
                                return chain.proceed();
                            });
                        },
                        getClass().getClassLoader()));
        var session = deploy(manager, 1, "code");
        assertEquals(0, callbacks.get());
        assertEquals("original:business", backend.invoke("business"));
        assertEquals(1, callbacks.get());
        session.log("outside callback");
        assertEquals(1, callbacks.get());
        stop(session);
    }

    @Test
    public void sameHookRecursionAndExceptionRestoreThreadScope() throws Throwable {
        FakeBackend backend = new FakeBackend();
        AtomicInteger calls = new AtomicInteger();
        var manager = manager(
                backend,
                entry -> context -> context.hook(VALUE, "value", chain -> {
                    int n = calls.incrementAndGet();
                    assertEquals("original:nested", backend.invoke("nested"));
                    if (n == 1) throw new java.io.IOException("fixture");
                    return chain.proceed();
                }));
        var session = deploy(manager, 1, "code");
        assertThrows(java.io.IOException.class, () -> backend.invoke("first"));
        assertEquals("original:second", backend.invoke("second"));
        assertEquals(2, calls.get());
        assertFalse(RuntimeScope.suppressed("script:value"));
        stop(session);
    }

    @Test
    public void invalidCallbackReturnDoesNotReachFrameworkOrLeakScope() throws Throwable {
        FakeBackend backend = new FakeBackend();
        AtomicInteger calls = new AtomicInteger();
        var manager = manager(
                backend,
                entry -> context -> context.hook(VALUE, "value", chain -> {
                    calls.incrementAndGet();
                    return 123;
                }));
        var session = deploy(manager, 1, "code");
        assertThrows(IllegalArgumentException.class, () -> backend.invoke("one"));
        assertThrows(IllegalArgumentException.class, () -> backend.invoke("two"));
        assertEquals(2, calls.get());
        assertFalse(RuntimeScope.suppressed("script:value"));
        stop(session);
    }

    @Test
    public void duplicateIdAndStaleTokensCannotRemoveReplacement() throws Throwable {
        FakeBackend backend = new FakeBackend();
        var manager = manager(backend, entry -> context -> context.hook(VALUE, "value", chain -> "initial"));
        var session = deploy(manager, 1, "code");
        var stale = session.hook(VALUE, "value", chain -> "one");
        var latest = session.hook(VALUE, "value", chain -> "two:" + chain.proceed());
        stale.close();
        assertFalse(stale.isActive());
        assertTrue(latest.isActive());
        assertEquals("two:original:x", backend.invoke("x"));
        latest.close();
        assertEquals("original:x", backend.invoke("x"));
        stop(session);
        assertNull(session.scriptClassLoader());
    }

    @Test
    public void replacementKeepsEnteredOldCallbackAndDelaysResourceCleanup() throws Throwable {
        FakeBackend backend = new FakeBackend();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean closed = new AtomicBoolean();
        var manager = manager(backend, entry -> context -> {
            if (context.generation() == 1) context.own(() -> closed.set(true));
            context.hook(VALUE, "value", chain -> {
                if (context.generation() == 1) {
                    entered.countDown();
                    await(release);
                    assertFalse(closed.get());
                }
                return "v" + context.generation() + ":" + chain.proceed();
            });
        });
        var first = deploy(manager, 1, "code");
        AtomicReference<Object> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                result.set(backend.invoke("x"));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        caller.start();
        try {
            await(entered);
            var second = deploy(manager, 2, "code");
            assertFalse(closed.get());
            assertEquals(ScriptSession.State.STOPPING, first.state());
            assertEquals("v2:original:new", backend.invoke("new"));
            assertThrows(IllegalStateException.class, () -> manager.stop("script", first.sessionId(), 1));
            release.countDown();
            caller.join(5000);
            assertNull(failure.get());
            assertEquals("v1:original:x", result.get());
            assertTrue(first.awaitStopped(5000));
            assertTrue(closed.get());
            assertEquals("v2:original:x", backend.invoke("x"));
            stop(second);
        } finally {
            release.countDown();
            caller.join(5000);
            first.stop();
            if (manager.current("script") != null) stop(manager.current("script"));
        }
    }

    @Test
    public void failedPreparationDoesNotPublishAndClosesResourcesInReverseOrder() throws Throwable {
        FakeBackend backend = new FakeBackend();
        List<String> events = new CopyOnWriteArrayList<>();
        var manager = manager(backend, entry -> new DynamicScript() {
            public void onStart(ScriptContext context) {
                context.own(() -> events.add("one"));
                context.own(() -> events.add("two"));
                context.hook(VALUE, "value", chain -> "changed");
                throw new IllegalStateException("start");
            }

            public void onStop(ScriptContext context) {
                events.add("stop");
            }
        });
        var error = assertThrows(ScriptSessionManager.DeployException.class, () -> deploy(manager, 1, "code"));
        assertTrue(error.session.awaitStopped(5000));
        assertEquals(Arrays.asList("stop", "two", "one"), events);
        assertEquals(0, backend.installs);
        assertEquals(ScriptSession.State.FAILED, error.session.state());
        assertThrows(IllegalStateException.class, () -> deploy(manager, 1, "code"));
    }

    @Test
    public void stopCanCancelPendingOnStartWithoutHoldingManagerLock() throws Exception {
        FakeBackend backend = new FakeBackend();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean closed = new AtomicBoolean();
        var manager = manager(backend, entry -> context -> {
            context.own(() -> closed.set(true));
            entered.countDown();
            await(release);
        });
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread loading = new Thread(() -> {
            try {
                deploy(manager, 1, "code");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        loading.start();
        try {
            await(entered);
            ScriptSession pending = manager.pending("script");
            manager.stop("script", pending.sessionId(), 1);
            assertFalse(pending.awaitStopped(20));
            assertFalse(closed.get());
            release.countDown();
            loading.join(5000);
            assertTrue(pending.awaitStopped(5000));
            assertTrue(closed.get());
            assertNotNull(failure.get());
            assertNull(manager.current("script"));
        } finally {
            release.countDown();
            loading.join(5000);
        }
    }

    @Test
    public void detachFailureRetainsResourcesUntilExplicitRetry() throws Exception {
        FakeBackend backend = new FakeBackend();
        AtomicInteger closes = new AtomicInteger();
        var manager = manager(backend, entry -> context -> {
            context.own(closes::incrementAndGet);
            context.hook(VALUE, "value", HookChain::proceed);
        });
        var session = deploy(manager, 1, "code");
        backend.failUnhook = 1;
        session.stop();
        assertFalse(session.awaitStopped(20));
        assertEquals(0, closes.get());
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertEquals(1, closes.get());
        assertNotNull(session.failure());
    }

    @Test
    public void failedPublicationRollsBackPreviousCallbacks() throws Throwable {
        FakeBackend backend = new FakeBackend();
        var manager = manager(backend, entry -> context -> {
            context.hook(VALUE, "value", chain -> "v" + context.generation());
            context.hook(EXTRA, "extra", chain -> "extra");
        });
        var first = deploy(manager, 1, "code");
        backend.failReplaceAt.add(2);
        var failure = assertThrows(ScriptSessionManager.DeployException.class, () -> deploy(manager, 2, "code"));
        assertTrue(failure.session.awaitStopped(5000));
        assertEquals("v1", backend.invoke("x"));
        assertSame(first, manager.current("script"));
        stop(first);
    }

    @Test
    public void rollbackFailureRevokesBothGenerationsInsteadOfReportingOldHealthy() throws Exception {
        FakeBackend backend = new FakeBackend();
        var manager = manager(backend, entry -> context -> {
            context.hook(VALUE, "value", chain -> "v" + context.generation());
            context.hook(EXTRA, "extra", chain -> "extra");
        });
        var first = deploy(manager, 1, "code");
        backend.failReplaceAt.add(2);
        backend.failReplaceAt.add(3);
        var failure = assertThrows(ScriptSessionManager.DeployException.class, () -> deploy(manager, 2, "code"));
        assertTrue(failure.session.awaitStopped(5000));
        assertTrue(first.awaitStopped(5000));
        assertEquals(ScriptSession.State.FAILED, first.state());
        assertNull(manager.current("script"));
        assertTrue(backend.live.isEmpty());
    }

    @Test
    public void deferredFailureRecoveryCannotQuarantineLaterSuccessfulGeneration() throws Throwable {
        FakeBackend backend = new FakeBackend();
        var manager = manager(backend, entry -> context -> {
            context.hook(VALUE, "value", chain -> "v" + context.generation());
            context.hook(EXTRA, "extra", chain -> "extra");
        });
        var first = deploy(manager, 1, "code");
        backend.failReplaceAt.add(2);
        backend.failReplaceAt.add(3);
        var failure = assertThrows(ScriptSessionManager.DeployException.class, () -> deploy(manager, 2, "code"));
        assertTrue(failure.session.awaitStopped(5000));
        assertTrue(first.awaitStopped(5000));
        var publication = (ScriptHookRegistry.PublicationFailure) failure.getCause();
        assertTrue(publication.affectedOwners.contains(first));
        assertFalse(publication.restored);
        var third = deploy(manager, 3, "code");
        int priorDiagnostics = first.failure().getSuppressed().length;
        manager.handleDeploymentFailure(failure.session, publication);
        assertSame(third, manager.current("script"));
        assertEquals(ScriptSession.State.ACTIVE, third.state());
        assertEquals("v3", backend.invoke("x"));
        assertEquals(0, manager.retiringCount());
        assertFalse(publication.affectedOwners.contains(third));
        assertEquals(priorDiagnostics, first.failure().getSuppressed().length);
        stop(third);
    }

    @Test
    public void lateFrameworkSnapshotCannotEnterDisposedScript() throws Throwable {
        FakeBackend backend = new FakeBackend();
        AtomicInteger called = new AtomicInteger();
        var manager = manager(
                backend,
                entry -> context -> context.hook(VALUE, "value", chain -> {
                    called.incrementAndGet();
                    return chain.proceed();
                }));
        var session = deploy(manager, 1, "code");
        HookCallback snapshot = backend.live.get("script:value").callback;
        stop(session);
        assertEquals("original:late", backend.chain(Collections.singletonList(snapshot), 0, new Object[] {"late"}));
        assertEquals(0, called.get());
        assertEquals(0, manager.retiringCount());
    }

    @Test
    public void currentIdentityIsPublishedWithHooksBeforeActiveLogCanBlock() throws Exception {
        FakeBackend backend = new FakeBackend();
        CountDownLatch logging = new CountDownLatch(1), release = new CountDownLatch(1);
        var manager = new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                line -> {
                    if (line.contains("generation=2 ") && line.endsWith("ACTIVE")) {
                        logging.countDown();
                        await(release);
                    }
                },
                backend,
                (entry, dexes) -> new ScriptSession.LoadedEntry(
                        context -> context.hook(VALUE, "value", chain -> "v" + context.generation()),
                        getClass().getClassLoader()));
        var first = deploy(manager, 1, "code");
        AtomicReference<ScriptSession> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread updating = new Thread(() -> {
            try {
                result.set(deploy(manager, 2, "code"));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        updating.start();
        try {
            await(logging);
            ScriptSession next = manager.current("script");
            assertEquals(2, next.generation());
            manager.stop("script", next.sessionId(), 2);
            release.countDown();
            updating.join(5000);
            assertNull(failure.get());
            assertSame(next, result.get());
            assertTrue(next.awaitStopped(5000));
            assertTrue(first.awaitStopped(5000));
            assertNull(manager.current("script"));
        } finally {
            release.countDown();
            updating.join(5000);
            first.stop();
            if (result.get() != null) stop(result.get());
        }
    }

    @Test
    public void cleanupCannotWaitForItsOwnCompletion() throws Exception {
        FakeBackend backend = new FakeBackend();
        AtomicReference<ScriptSession> owner = new AtomicReference<>();
        AtomicInteger rejected = new AtomicInteger();
        var manager = manager(backend, entry -> new DynamicScript() {
            public void onStart(ScriptContext context) {}

            public void onStop(ScriptContext context) throws Exception {
                try {
                    owner.get().awaitStopped(1);
                    throw new AssertionError("onStop self-wait accepted");
                } catch (IllegalStateException expected) {
                    rejected.incrementAndGet();
                }
            }
        });
        var session = deploy(manager, 1, "code");
        owner.set(session);
        stop(session);
        assertEquals(1, rejected.get());
    }

    @Test
    public void taskDrainAndQueuedCancellationDoNotPretendTaskInterruptionIsExit() throws Exception {
        FakeBackend backend = new FakeBackend();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger queued = new AtomicInteger(), closes = new AtomicInteger();
        var manager = manager(backend, entry -> context -> context.own(closes::incrementAndGet));
        var session = deploy(manager, 1, "code");
        session.execute(() -> {
            entered.countDown();
            while (release.getCount() != 0)
                try {
                    release.await();
                } catch (InterruptedException ignored) {
                }
            assertEquals(0, closes.get());
        });
        try {
            await(entered);
            for (int i = 0; i < 64; i++) session.execute(queued::incrementAndGet);
            assertThrows(RejectedExecutionException.class, () -> session.execute(queued::incrementAndGet));
            session.stop();
            assertFalse(session.awaitStopped(20));
            assertEquals(0, closes.get());
            release.countDown();
            assertTrue(session.awaitStopped(5000));
            assertEquals(0, queued.get());
            assertEquals(1, closes.get());
            assertThrows(IllegalStateException.class, () -> session.execute(() -> {}));
        } finally {
            release.countDown();
            stop(session);
        }
    }

    @Test
    public void selfStopDoesNotDeadlockAndChainCannotEscapeItsThreadOrProceedTwice() throws Throwable {
        FakeBackend backend = new FakeBackend();
        AtomicReference<HookChain> saved = new AtomicReference<>();
        var manager = manager(backend, entry -> context -> {});
        var session = deploy(manager, 1, "code");
        session.hook(VALUE, "value", chain -> {
            saved.set(chain);
            AtomicReference<Throwable> rejected = new AtomicReference<>();
            Thread wrongThread = new Thread(() -> {
                try {
                    chain.arguments();
                } catch (Throwable error) {
                    rejected.set(error);
                }
            });
            wrongThread.start();
            wrongThread.join(5000);
            assertTrue(rejected.get() instanceof IllegalStateException);
            session.stop();
            assertThrows(IllegalStateException.class, () -> session.awaitStopped(1));
            Object value = chain.proceed();
            assertThrows(IllegalStateException.class, chain::proceed);
            return value;
        });
        assertEquals("original:x", backend.invoke("x"));
        assertTrue(session.awaitStopped(5000));
        assertThrows(IllegalStateException.class, saved.get()::proceed);
        assertEquals("original:x", backend.invoke("x"));
    }

    @Test
    public void cleanupErrorsDoNotSkipOtherResourcesOrRunOnStopTwice() throws Exception {
        FakeBackend backend = new FakeBackend();
        AtomicInteger stops = new AtomicInteger(), closes = new AtomicInteger();
        AutoCloseable duplicate = closes::incrementAndGet;
        var manager = manager(backend, entry -> new DynamicScript() {
            public void onStart(ScriptContext context) {
                context.own(duplicate);
                context.own(duplicate);
                context.own(() -> {
                    throw new Exception("close");
                });
            }

            public void onStop(ScriptContext context) {
                stops.incrementAndGet();
                throw new IllegalStateException("stop");
            }
        });
        var session = deploy(manager, 1, "code");
        stop(session);
        session.stop();
        assertEquals(1, stops.get());
        assertEquals(1, closes.get());
        assertEquals(ScriptSession.State.FAILED, session.state());
        assertNotNull(session.failure());
        assertNull(manager.current("script"));
    }
}
