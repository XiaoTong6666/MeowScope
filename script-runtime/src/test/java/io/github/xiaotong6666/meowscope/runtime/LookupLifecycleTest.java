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
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class LookupLifecycleTest {
    private static final MethodQuery QUERY =
            MethodQuery.dex().usingStrings("marker").build();
    private static final LookupSource SOURCE = new LookupSource("fake", "1", "fixture", 1, 1);
    private static final MethodCandidate CANDIDATE = new MethodCandidate(
            "descriptor",
            "fixture.Subject",
            "value",
            Collections.singletonList("java.lang.String"),
            "java.lang.String",
            9,
            SOURCE,
            null);

    private static MethodSearchResult unique() {
        return new MethodSearchResult(Collections.singletonList(CANDIDATE), Collections.singletonList(SOURCE));
    }

    private ScriptSessionManager manager(
            ScriptLifecycleTest.FakeBackend backend, LookupEngine engine, DynamicScript script) {
        return new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                ignored -> {},
                backend,
                (entry, dexes) ->
                        new ScriptSession.LoadedEntry(script, getClass().getClassLoader()),
                engine);
    }

    private ScriptSession start(ScriptSessionManager manager) throws Exception {
        return manager.deployCode("lookup", 1, 1, "entry", ScriptLifecycleTest.NO_DEX);
    }

    @Test
    public void lookupDuringLoadingPublishesOnlyUniqueHook() throws Exception {
        var backend = new ScriptLifecycleTest.FakeBackend();
        var engine = new LookupEngine() {
            public MethodSearchResult find(MethodQuery query, ScriptTarget target) {
                assertTrue(RuntimeScope.suppressed("any"));
                return unique();
            }

            public Method resolve(MethodCandidate candidate, ScriptTarget target) {
                assertSame(CANDIDATE, candidate);
                assertTrue(RuntimeScope.suppressed("any"));
                return ScriptLifecycleTest.VALUE;
            }
        };
        ScriptSession session =
                start(manager(backend, engine, context -> context.hookUnique(QUERY, "value", HookChain::proceed)));
        assertEquals(1, backend.live.size());
        assertFalse(RuntimeScope.suppressed("any"));
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertTrue(backend.live.isEmpty());
        try {
            session.findMethods(QUERY);
            fail();
        } catch (LookupException expected) {
            assertEquals(LookupException.Code.SESSION_STOPPED, expected.code());
        }
    }

    @Test
    public void ambiguityDoesNotResolveOrInstall() throws Exception {
        var backend = new ScriptLifecycleTest.FakeBackend();
        var engine = new LookupEngine() {
            public MethodSearchResult find(MethodQuery q, ScriptTarget t) {
                return new MethodSearchResult(Arrays.asList(CANDIDATE, CANDIDATE), Collections.singletonList(SOURCE));
            }

            public Method resolve(MethodCandidate c, ScriptTarget t) {
                throw new AssertionError("Ambiguity resolved");
            }
        };
        var session = start(manager(backend, engine, context -> {}));
        try {
            session.hookUnique(QUERY, "value", HookChain::proceed);
            fail();
        } catch (LookupException expected) {
            assertEquals(LookupException.Code.AMBIGUOUS, expected.code());
        }
        assertTrue(backend.live.isEmpty());
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void stopDuringResolutionRetainsLeaseButRejectsRegistration() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean closed = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var backend = new ScriptLifecycleTest.FakeBackend();
        var engine = new LookupEngine() {
            public MethodSearchResult find(MethodQuery q, ScriptTarget t) {
                return unique();
            }

            public Method resolve(MethodCandidate c, ScriptTarget t) throws LookupException {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return ScriptLifecycleTest.VALUE;
            }
        };
        var session = start(manager(backend, engine, context -> context.own(() -> closed.set(true))));
        Thread worker = new Thread(() -> {
            try {
                session.hookUnique(QUERY, "late", HookChain::proceed);
                failure.set(new AssertionError("Hook installed"));
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        worker.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            session.stop();
            assertEquals(ScriptSession.State.STOPPING, session.state());
            assertFalse(closed.get());
            assertFalse(session.awaitStopped(20));
        } finally {
            release.countDown();
            worker.join(5000);
        }
        assertFalse(worker.isAlive());
        assertTrue(session.awaitStopped(5000));
        assertTrue(closed.get());
        assertTrue(failure.get() instanceof LookupException);
        assertEquals(LookupException.Code.SESSION_STOPPED, ((LookupException) failure.get()).code());
        assertEquals(0, backend.installs);
    }

    @Test
    public void failedQueryReleasesLeaseAndSuppression() throws Exception {
        var engine = new LookupEngine() {
            public MethodSearchResult find(MethodQuery q, ScriptTarget t) throws LookupException {
                throw new LookupException(LookupException.Code.QUERY_FAILED, "injected");
            }

            public Method resolve(MethodCandidate c, ScriptTarget t) {
                throw new AssertionError();
            }
        };
        var session = start(manager(new ScriptLifecycleTest.FakeBackend(), engine, context -> {}));
        try {
            session.findMethods(QUERY);
            fail();
        } catch (LookupException expected) {
            assertEquals(LookupException.Code.QUERY_FAILED, expected.code());
        }
        assertFalse(RuntimeScope.suppressed("any"));
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void defaultEngineFailsExplicitly() throws Exception {
        var session = start(manager(new ScriptLifecycleTest.FakeBackend(), LookupEngine.UNAVAILABLE, context -> {}));
        try {
            session.findMethods(QUERY);
            fail();
        } catch (LookupException expected) {
            assertEquals(LookupException.Code.SOURCE_UNAVAILABLE, expected.code());
        }
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }
}
