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

package io.github.xiaotong6666.meowscope.module;

import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Fixture-only acceptance bridge, published solely into meowscope's statically scoped test target. */
final class HookLifecycleHarness implements Callable<String> {
    private final ScriptSessionManager manager;
    private final DexsBundleReader.Bundle bundle;
    private final Class<?> probe;
    private final Consumer<String> logger;
    private final List<ScriptSession> sessions = new ArrayList<>();
    private int checks;
    private boolean used;

    HookLifecycleHarness(
            ScriptTarget target, HookBackend backend, DexsBundleReader.Bundle bundle, Consumer<String> logger)
            throws Exception {
        this.bundle = bundle;
        this.logger = logger;
        manager = new ScriptSessionManager(target, logger, backend);
        probe = Class.forName(
                "io.github.xiaotong6666.meowscope.testtarget.HookLifecycleProbe", true, target.classLoader());
    }

    private Object get(String field) throws Exception {
        return probe.getField(field).get(null);
    }

    private void set(String field, Object value) throws Exception {
        probe.getField(field).set(null, value);
    }

    private String invoke(String method, String value) throws Exception {
        try {
            return (String) probe.getMethod(method, String.class).invoke(null, value);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
            throw (Error) error.getCause();
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> events(ScriptSession session) throws Exception {
        return ((Map<String, List<String>>) get("events")).get(session.sessionId());
    }

    private void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    private ScriptSession deploy(String id, long generation) throws Exception {
        ScriptSession session = manager.deploy(id, generation, ScriptContext.SDK_VERSION, bundle);
        sessions.add(session);
        return session;
    }

    private void stop(ScriptSession session) throws Exception {
        session.stop();
        check(session.awaitStopped(5000), "Stop did not drain");
        check(session.scriptClassLoader() == null, "Loader still owned after cleanup");
    }

    private CountDownLatch latch(String name) throws Exception {
        return (CountDownLatch) get(name);
    }

    private void expectRejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Stale/stopped operation accepted");
        } catch (IllegalStateException | IllegalArgumentException expected) {
            checks++;
        }
    }

    private Object systemInvoke(Class<?> type, String name, Class<?>[] parameters, Object receiver, Object... args)
            throws Exception {
        try {
            return type.getMethod(name, parameters).invoke(receiver, args);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
            throw (Error) error.getCause();
        }
    }

    private boolean fileExists(String field) throws Exception {
        return (Boolean) systemInvoke(java.io.File.class, "exists", new Class<?>[0], get(field));
    }

    private int systemCount(ScriptSession session, String method) throws Exception {
        return (Integer) probe.getMethod("systemCount", String.class).invoke(null, session.sessionId() + ":" + method);
    }

    private void userLog(String message) throws Exception {
        systemInvoke(
                android.util.Log.class,
                "println",
                new Class<?>[] {int.class, String.class, String.class},
                null,
                android.util.Log.INFO,
                "meowscope-SYSTEM_HOOK-user",
                message);
    }

    @SuppressWarnings("unchecked")
    private void systemChecks(String runId) throws Exception {
        java.net.URI uri = new java.net.URI("https://meowscopesystem-hook/path");
        check(fileExists("systemFile") && !fileExists("missingFile"), "System file baseline");
        ScriptSession first = deploy("system", 1);
        check(!fileExists("systemFile") && fileExists("missingFile"), "Boot File Hook/proceed result");
        check(systemCount(first, "file") == 2, "Same-Hook recursive Java call was not bypassed");
        check(
                systemInvoke(
                                android.content.ContextWrapper.class,
                                "getPackageName",
                                new Class<?>[0],
                                get("primaryContext"))
                        .equals("g1:alternate"),
                "Shared-parent method / changed receiver");
        check(
                systemInvoke(java.net.URI.class, "getScheme", new Class<?>[0], uri)
                        .equals("g1:https"),
                "Boot URI Hook/proceed");
        userLog("system-user:" + runId);
        check(
                systemCount(first, "log") == 1 && systemCount(first, "runtime-log") == 0,
                "Logging recursion/internal suppression");
        int fileCount = systemCount(first, "file");
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            check(fileExists("systemFile") && !fileExists("missingFile"), "Runtime file operations were intercepted");
            check(
                    systemInvoke(java.net.URI.class, "getScheme", new Class<?>[0], uri)
                            .equals("https"),
                    "Runtime URI operation intercepted");
            userLog("system-internal:" + runId);
        }
        check(
                systemCount(first, "file") == fileCount && systemCount(first, "log") == 1,
                "Suppressed operations entered callbacks");
        AtomicReference<Throwable> parallelFailure = new AtomicReference<>();
        Thread one = new Thread(
                () -> {
                    try {
                        if (fileExists("systemFile")) throw new AssertionError("Thread-local suppression leaked");
                    } catch (Throwable error) {
                        parallelFailure.set(error);
                    }
                },
                "system-hook-external-one");
        Thread two = new Thread(
                () -> {
                    try {
                        if (fileExists("systemFile")) throw new AssertionError("Thread-local suppression leaked");
                    } catch (Throwable error) {
                        parallelFailure.set(error);
                    }
                },
                "system-hook-external-two");
        one.start();
        two.start();
        one.join(5000);
        two.join(5000);
        check(
                !one.isAlive()
                        && !two.isAlive()
                        && parallelFailure.get() == null
                        && systemCount(first, "file") == fileCount + 2,
                "Cross-thread system Hook admission");
        set("callbackEntered", new CountDownLatch(1));
        set("callbackRelease", new CountDownLatch(1));
        set("blockingSession", first.sessionId());
        set("blockingThreadName", "system-hook-old-inflight");
        AtomicReference<Boolean> oldResult = new AtomicReference<>();
        AtomicReference<Throwable> oldFailure = new AtomicReference<>();
        Thread old = new Thread(
                () -> {
                    try {
                        oldResult.set(fileExists("systemFile"));
                    } catch (Throwable error) {
                        oldFailure.set(error);
                    }
                },
                "system-hook-old-inflight");
        old.setDaemon(true);
        old.start();
        try {
            check(latch("callbackEntered").await(5, TimeUnit.SECONDS), "System old callback did not enter");
            ScriptSession second = deploy("system", 2);
            check(
                    !events(first).contains("closed") && first.state() == ScriptSession.State.STOPPING,
                    "System callback resource closed before exit");
            check(fileExists("systemFile"), "System replacement failed");
            check(
                    ((Map<String, String>) get("systemStartValues"))
                            .get(second.sessionId())
                            .equals("false"),
                    "User onStart was accidentally suppressed");
            latch("callbackRelease").countDown();
            old.join(5000);
            check(
                    !old.isAlive() && oldFailure.get() == null && Boolean.FALSE.equals(oldResult.get()),
                    "System snapshot changed in-flight result");
            check(first.awaitStopped(5000) && events(first).contains("closed"), "Old system resources did not drain");
            check(systemCount(second, "file") >= 2, "User onStop not observable by another active generation");
            check(systemCount(second, "runtime-log") == 0, "Runtime logging entered system callback after replace");
            stop(second);
            check(fileExists("systemFile") && !fileExists("missingFile"), "System stop did not restore original");
            check(
                    systemInvoke(
                                    android.content.ContextWrapper.class,
                                    "getPackageName",
                                    new Class<?>[0],
                                    get("primaryContext"))
                            .equals("primary"),
                    "System receiver Hook survived stop");
            check(
                    systemInvoke(java.net.URI.class, "getScheme", new Class<?>[0], uri)
                            .equals("https"),
                    "System URI Hook survived stop");
            userLog("system-stopped:" + runId);
        } finally {
            latch("callbackRelease").countDown();
            old.join(5000);
            set("blockingSession", null);
            set("blockingThreadName", null);
        }
        ScriptSession throwing = deploy("system-throw", 1);
        try {
            userLog("system-throw:" + runId);
            throw new AssertionError("System callback exception was swallowed");
        } catch (IllegalStateException expected) {
            checks++;
        }
        check(
                systemCount(throwing, "log") == 1 && systemCount(throwing, "runtime-log") == 0,
                "System exception repeated callback or internal log");
        stop(throwing);
        ScriptSession invalid = deploy("system-invalid", 1);
        for (int i = 0; i < 2; i++) {
            try {
                userLog("system-invalid:" + runId);
                throw new AssertionError("Invalid system return type accepted");
            } catch (IllegalArgumentException expected) {
                checks++;
            }
        }
        check(
                systemCount(invalid, "log") == 2 && systemCount(invalid, "runtime-log") == 0,
                "Invalid return leaked runtime suppression/recursion frame");
        stop(invalid);
        userLog("system-recovered:" + runId);
    }

    @Override
    public synchronized String call() throws Exception {
        if (used) throw new IllegalStateException("HOOK_LIFECYCLE harness requires a fresh target process");
        used = true;
        String runId = java.util.UUID.randomUUID().toString();
        try {
            Method method = probe.getMethod("value", String.class);
            AtomicInteger originals = (AtomicInteger) get("originals");
            ScriptSession replacing = deploy("replace", 1);
            ScriptHook old = replacing.hook(method, "value", chain -> "temp1[" + chain.proceed() + "]");
            ScriptHook latest = replacing.hook(method, "value", chain -> "temp2[" + chain.proceed() + "]");
            check(!old.isActive() && latest.isActive(), "Handle revision identity");
            old.close();
            check(
                    invoke("value", "x").equals("temp2[original:x]"),
                    "Stale token removed replacement / callbacks stacked");
            latest.close();
            check(invoke("value", "x").equals("original:x"), "Single unhook failed");
            stop(replacing);

            ScriptSession left = deploy("left", 1), right = deploy("right", 1);
            check(invoke("value", "both").equals("v1[v1[original:both]]"), "Script IDs collided on shared executable");
            stop(left);
            check(invoke("value", "one").equals("v1[original:one]"), "Stopping one script removed another script Hook");
            stop(right);

            ScriptSession first = deploy("main", 1);
            try {
                first.hook(ThreadLocal.class.getMethod("get"), "unsafe", HookChain::proceed);
                throw new AssertionError("Boot dependency Hook accepted");
            } catch (IllegalArgumentException expected) {
                checks++;
            }
            try {
                first.hook(ScriptSession.class.getMethod("state"), "runtime", HookChain::proceed);
                throw new AssertionError("Runtime self Hook accepted");
            } catch (IllegalArgumentException expected) {
                checks++;
            }

            originals.set(0);
            check(invoke("value", "x").equals("v1[original:x]") && originals.get() == 1, "Initial Hook/original call");
            check(invoke("extra", "x").equals("extra-v1"), "Additional Hook missing");
            set("blockingSession", first.sessionId());
            AtomicReference<String> oldResult = new AtomicReference<>();
            AtomicReference<Throwable> oldFailure = new AtomicReference<>();
            Thread inFlight = new Thread(
                    () -> {
                        try {
                            oldResult.set(invoke("value", "blocked"));
                        } catch (Throwable error) {
                            oldFailure.set(error);
                        }
                    },
                    "hook-lifecycle-old-inflight");
            inFlight.setDaemon(true);
            inFlight.start();
            check(latch("callbackEntered").await(5, TimeUnit.SECONDS), "Old callback did not enter");
            ScriptSession second = deploy("main", 2);
            check(
                    first.state() == ScriptSession.State.STOPPING
                            && !events(first).contains("closed"),
                    "Old callback resources closed before drain");
            check(invoke("value", "new").equals("v2[original:new]"), "Replacement did not publish new callback");
            check(invoke("extra", "x").equals("extra:x"), "Removed generation Hook survived");
            expectRejected(() -> manager.stop("main", first.sessionId(), 1));
            latch("callbackRelease").countDown();
            inFlight.join(5000);
            check(
                    !inFlight.isAlive() && oldFailure.get() == null && "v1[original:blocked]".equals(oldResult.get()),
                    "In-flight snapshot was replaced/interrupted");
            check(first.awaitStopped(5000), "Retiring generation did not drain");
            check(
                    events(first).equals(Arrays.asList("opened", "onStop", "secondClosed", "closed")),
                    "Cleanup order / resource ownership");
            check(invoke("value", "live").equals("v2[original:live]"), "Old cleanup removed new handles");
            set("blockingSession", null);
            ScriptSession current = second;
            for (long generation = 3; generation <= 6; generation++) {
                ScriptSession previous = current;
                current = deploy("main", generation);
                check(previous.awaitStopped(5000), "Previous generation retained");
                originals.set(0);
                check(
                        invoke("value", "repeat").equals("v" + generation + "[original:repeat]")
                                && originals.get() == 1,
                        "Repeated updates stacked callbacks");
            }
            ScriptSession active = current;
            try {
                active.hook(probe.getMethod("extra", String.class), "value", HookChain::proceed);
                throw new AssertionError("Hook target change accepted");
            } catch (IllegalArgumentException expected) {
                checks++;
            }
            manager.unhook("main", active.sessionId(), active.generation(), "value");
            check(invoke("value", "x").equals("original:x"), "Manager unhook failed");
            stop(active);
            active.stop();
            expectRejected(() -> active.execute(() -> {}));
            expectRejected(() -> active.own(() -> {}));
            expectRejected(() -> active.hook(method, "late", HookChain::proceed));
            try {
                deploy("main", 6);
                throw new AssertionError("Stale generation accepted");
            } catch (IllegalStateException expected) {
                checks++;
            }

            ScriptSession args = deploy("args", 1);
            check(invoke("value", "old").equals("v1[original:changed]"), "Argument forwarding failed");
            HookChain saved = (HookChain) get("savedChain");
            expectRejected(saved::arguments);
            stop(args);
            for (String id : new String[] {"throw-before", "throw-after"}) {
                ScriptSession throwing = deploy(id, 1);
                originals.set(0);
                try {
                    invoke("value", "x");
                    throw new AssertionError("Hook exception swallowed");
                } catch (IllegalStateException expected) {
                    checks++;
                }
                check(
                        originals.get() == (id.equals("throw-before") ? 0 : 1),
                        "Exception fallback executed original again");
                stop(throwing);
            }

            ScriptSession retained = deploy("fail-start", 1);
            try {
                deploy("fail-start", 2);
                throw new AssertionError("Failed entry published");
            } catch (ScriptSessionManager.DeployException expected) {
                sessions.add(expected.session);
                check(
                        expected.session.awaitStopped(5000) && expected.session.state() == ScriptSession.State.FAILED,
                        "Failed start leaked resources");
                check(events(expected.session).contains("closed"), "Failed-start resources not cleaned");
            }
            check(
                    manager.current("fail-start") == retained
                            && invoke("value", "x").equals("v1[original:x]"),
                    "Failed preparation destroyed previous generation");
            stop(retained);

            ScriptSession task = deploy("task", 1);
            check(latch("taskEntered").await(5, TimeUnit.SECONDS), "Session task not running");
            AtomicInteger queued = new AtomicInteger();
            task.execute(queued::incrementAndGet);
            task.stop();
            check(
                    !task.awaitStopped(30) && !events(task).contains("closed"),
                    "Running task resources freed / stop pretended completion");
            latch("taskRelease").countDown();
            check(
                    task.awaitStopped(5000) && queued.get() == 0 && events(task).contains("closed"),
                    "Task drain/queued cancellation failed");
            for (String id : new String[] {"stop-throws", "cleanup-throws"}) {
                ScriptSession failingStop = deploy(id, 1);
                stop(failingStop);
                check(
                        failingStop.state() == ScriptSession.State.FAILED
                                && events(failingStop).contains("closed")
                                && events(failingStop).contains("secondClosed"),
                        "Cleanup failure skipped remaining resources / lost diagnostic");
            }
            ScriptSession self = deploy("self", 1);
            set("insideCallback", (Runnable) () -> manager.stop("self", self.sessionId(), 1));
            check(invoke("value", "self").equals("v1[original:self]"), "Self-stop interrupted original");
            set("insideCallback", null);
            check(self.awaitStopped(5000), "Self-stop deadlocked");
            check(invoke("value", "end").equals("original:end"), "Hooks survived final stop");
            systemChecks(runId);
            logger.accept("HOOK_LIFECYCLE_SUITE run=" + runId + " checks=" + checks
                    + " Hook/replace/unhook/generation/snapshot/stop/resources/tasks/exceptions PASS");
            return "HOOK_LIFECYCLE PASS checks=" + checks + " run=" + runId;
        } finally {
            set("insideCallback", null);
            set("blockingSession", null);
            set("blockingThreadName", null);
            latch("callbackRelease").countDown();
            latch("taskRelease").countDown();
            for (ScriptSession session : sessions) session.stop();
            for (ScriptSession session : sessions) session.awaitStopped(5000);
            set("savedChain", null);
        }
    }
}
