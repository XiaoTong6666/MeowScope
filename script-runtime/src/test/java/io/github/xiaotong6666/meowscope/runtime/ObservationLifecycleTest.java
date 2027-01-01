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

import io.github.xiaotong6666.meowscope.fixtures.HookSubject;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class ObservationLifecycleTest {
    private final ScriptLifecycleTest.FakeBackend backend = new ScriptLifecycleTest.FakeBackend();

    private ScriptSession start(DynamicScript script) throws Exception {
        var manager = new ScriptSessionManager(
                new ScriptTarget("test", "test", getClass().getClassLoader()),
                ignored -> {},
                backend,
                (entry, dex) -> new ScriptSession.LoadedEntry(script, getClass().getClassLoader()));
        return manager.deployCode("trace", 1, 1, "entry", ScriptLifecycleTest.NO_DEX);
    }

    private interface Original {
        Object run() throws Throwable;
    }

    private HookChain chain(Executable method, Object argument, Original original) {
        return new HookChain() {
            public Executable executable() {
                return method;
            }

            public Object thisObject() {
                return null;
            }

            public List<Object> arguments() {
                return Collections.singletonList(argument);
            }

            public Object proceed() throws Throwable {
                return original.run();
            }

            public Object proceed(Object[] arguments) throws Throwable {
                throw new AssertionError("Observer replaced arguments");
            }

            public Object proceedWith(Object receiver, Object[] arguments) throws Throwable {
                throw new AssertionError("Observer replaced receiver");
            }
        };
    }

    private HookCallback callback(Executable method) {
        for (var handle : backend.live.values()) if (handle.method.equals(method)) return handle.callback;
        throw new AssertionError("Hook missing");
    }

    @Test
    public void keepsReferenceIdentityAcrossResultAndArgumentWithoutRetainingObjects() throws Throwable {
        ScriptSession session = start(c -> c.observations().observe(ScriptLifecycleTest.VALUE, "value"));
        String value = new String("correlated");
        AtomicInteger calls = new AtomicInteger();
        assertSame(value, callback(ScriptLifecycleTest.VALUE).intercept(chain(ScriptLifecycleTest.VALUE, value, () -> {
            calls.incrementAndGet();
            return value;
        })));
        ObservationPage page = session.observationPage(0, 64);
        assertEquals(2, page.events.size());
        assertEquals(1, calls.get());
        assertEquals("ENTER", page.events.get(0).kind);
        assertEquals("RETURN", page.events.get(1).kind);
        assertEquals(page.events.get(0).arguments.get(0).objectId, page.events.get(1).result.objectId);
        assertTrue(page.events.get(1).durationNanos >= 0);
        assertNotEquals(
                session.observations().objectId(value), session.observations().objectId(new String(value)));
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertEquals(2, session.observationPage(0, 64).events.size());
    }

    @Test
    public void originalExceptionIdentityAndInvocationCountArePreserved() throws Throwable {
        ScriptSession session = start(c -> c.observations().observe(ScriptLifecycleTest.VALUE, "throw"));
        RuntimeException original = new RuntimeException("fixture");
        AtomicInteger calls = new AtomicInteger();
        try {
            callback(ScriptLifecycleTest.VALUE).intercept(chain(ScriptLifecycleTest.VALUE, "x", () -> {
                calls.incrementAndGet();
                throw original;
            }));
            fail();
        } catch (RuntimeException actual) {
            assertSame(original, actual);
        }
        assertEquals(1, calls.get());
        ObservationEvent event = session.observationPage(0, 64).events.get(1);
        assertEquals("THROW", event.kind);
        assertEquals(RuntimeException.class.getName(), event.exceptionType);
        assertEquals(0, session.snapshot().failureCount);
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void nestedCallsAndWindowsHaveExplicitParentsAndDoNotLeakToNextCall() throws Throwable {
        Method inner = HookSubject.class.getDeclaredMethod("extra", String.class);
        ScriptSession session = start(c -> {
            c.observations().observe(ScriptLifecycleTest.VALUE, "outer");
            c.observations().observe(inner, "inner");
        });
        try (ObservationWindow window = session.observations().window("test")) {
            callback(ScriptLifecycleTest.VALUE)
                    .intercept(chain(
                            ScriptLifecycleTest.VALUE,
                            "outer",
                            () -> callback(inner).intercept(chain(inner, "inner", () -> "done"))));
            List<ObservationEvent> events = session.observationPage(0, 64).events;
            assertEquals(events.get(1).callId, events.get(2).parentCallId);
            assertEquals(window.id(), events.get(2).windowId);
        }
        callback(inner).intercept(chain(inner, "later", () -> "done"));
        List<ObservationEvent> events = session.observationPage(0, 64).events;
        assertEquals(0, events.get(events.size() - 1).parentCallId);
        assertEquals(0, events.get(events.size() - 1).windowId);
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void overflowReportsGapAndStopRemovesProducers() throws Throwable {
        ScriptSession session = start(c -> c.observations().observe(ScriptLifecycleTest.VALUE, "value"));
        for (int i = 0; i < 300; i++) assertEquals("original:x", backend.invoke("x"));
        ObservationPage page = session.observationPage(0, 64);
        assertEquals(600, page.latest);
        assertEquals(89, page.oldest);
        assertEquals(88, page.dropped);
        assertTrue(page.gap);
        session.stop();
        assertTrue(session.awaitStopped(5000));
        assertTrue(backend.live.isEmpty());
        assertEquals("original:x", backend.invoke("x"));
        assertEquals(600, session.observationPage(0, 64).latest);
    }

    @Test
    public void observerInfrastructureFailureCannotReplaceBusinessResult() throws Throwable {
        ScriptSession session = start(c -> {});
        SessionObservations trace = session.own(new SessionObservations(session, () -> {
            throw new IllegalStateException("clock fixture");
        }));
        trace.observe(ScriptLifecycleTest.VALUE, "value");
        assertEquals("original:x", backend.invoke("x"));
        assertEquals(1, trace.read(0, 64).errors);
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void windowFilteringAndArraySnapshotsAreBoundedAndMarkTruncatedElements() throws Throwable {
        ScriptSession session = start(c -> c.observations().observeInWindow(ScriptLifecycleTest.VALUE, "array"));
        backend.invoke("outside");
        assertEquals(0, session.observationPage(0, 64).latest);
        String[] values = {"x".repeat(40), "second"};
        try (ObservationWindow ignored = session.observations().window("array")) {
            callback(ScriptLifecycleTest.VALUE).intercept(chain(ScriptLifecycleTest.VALUE, values, () -> {
                values[1] = "changed";
                return "ok";
            }));
        }
        ObservationPage page = session.observationPage(0, 64);
        assertTrue(page.events.get(1).arguments.get(0).truncated);
        assertTrue(page.events.get(1).arguments.get(0).text.endsWith("second"));
        assertTrue(page.events.get(2).arguments.get(0).text.endsWith("changed"));
        backend.invoke("outside again");
        assertEquals(4, session.observationPage(0, 64).latest);
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    @Test
    public void stopClosesRecorderBeforeDrainingAnAlreadyEnteredOriginal() throws Throwable {
        ScriptSession session = start(c -> c.observations().observe(ScriptLifecycleTest.VALUE, "blocking"));
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch resume = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                assertEquals(
                        "done",
                        callback(ScriptLifecycleTest.VALUE).intercept(chain(ScriptLifecycleTest.VALUE, "input", () -> {
                            entered.countDown();
                            if (!resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
                                throw new AssertionError("Timed out");
                            return "done";
                        })));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        caller.start();
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            session.stop();
            assertFalse(session.awaitStopped(20));
            assertEquals(1, session.observationPage(0, 64).latest);
        } finally {
            resume.countDown();
            caller.join(5000);
        }
        assertFalse(caller.isAlive());
        assertNull(failure.get());
        assertTrue(session.awaitStopped(5000));
        assertEquals(1, session.observationPage(0, 64).latest);
    }

    @Test
    public void summariesNeverCallApplicationToStringAndCoreProcessControlRemainsProtected() throws Exception {
        ScriptSession session = start(c -> {});
        Object hostile = new Object() {
            @Override
            public String toString() {
                throw new AssertionError("Not metadata");
            }
        };
        session.observations().note("object", hostile, "bounded");
        assertEquals(1, session.observationPage(0, 64).events.size());
        Method kill = android.os.Process.class.getDeclaredMethod("killProcess", int.class);
        assertNotNull(session.observations().rejectionReason(kill));
        assertThrows(
                IllegalArgumentException.class, () -> session.observations().observe(kill, "kill"));
        assertThrows(
                IllegalArgumentException.class,
                () -> session.observations().observe(String.class.getDeclaredMethod("length"), "string"));
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }
}
