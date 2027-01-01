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
import io.github.xiaotong6666.meowscope.lookup.*;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Test-only bridge: standard boot types cross the module/target ClassLoader boundary. */
final class MethodLookupHarness implements Callable<String> {
    private final ScriptTarget target;
    private final HookBackend backend;
    private final DexsBundleReader.Bundle bundle;
    private final DexKitNativeLoader loader;
    private final Consumer<String> logger;
    private final java.io.File cacheDirectory;
    private final List<ScriptSession> sessions = new ArrayList<>();
    private int checks;
    private boolean used;
    private static final String PROBE = "io.github.xiaotong6666.meowscope.testtarget.MethodLookupProbe";

    MethodLookupHarness(
            ScriptTarget target,
            HookBackend backend,
            DexsBundleReader.Bundle bundle,
            DexKitNativeLoader loader,
            java.io.File cacheDirectory,
            Consumer<String> logger) {
        this.target = target;
        this.backend = backend;
        this.bundle = bundle;
        this.loader = loader;
        this.logger = logger;
        this.cacheDirectory = cacheDirectory;
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private interface Action {
        void run() throws Exception;
    }

    private void error(LookupException.Code code, Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected " + code);
        } catch (LookupException expected) {
            check(expected.code() == code, "Expected " + code + ", got " + expected.code());
        }
    }

    private void balanced(DexKitLookupEngine engine) {
        var d = engine.diagnostics();
        check(d.active == 0 && d.opened == d.closed, "Bridge leak: " + d.opened + "/" + d.closed + "/" + d.active);
    }

    private ScriptSession deploy(ScriptSessionManager manager, String id, long generation) throws Exception {
        ScriptSession session = manager.deploy(id, generation, ScriptContext.SDK_VERSION, bundle);
        sessions.add(session);
        return session;
    }

    private void stop(ScriptSession session) throws Exception {
        session.stop();
        check(session.awaitStopped(5000), "Stop did not drain");
        check(
                session.state() == ScriptSession.State.STOPPED && session.scriptClassLoader() == null,
                "Session cleanup failed");
    }

    private String value(String value) throws Exception {
        return (String) Class.forName(PROBE, false, target.classLoader())
                .getMethod("a", String.class)
                .invoke(null, value);
    }

    private MethodQuery marker(String marker) {
        return MethodQuery.dex().usingStrings(marker).build();
    }

    private void drain(boolean register) throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        DexKitLookupEngine engine = new DexKitLookupEngine(loader, source -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Query release timeout");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });
        var manager = new ScriptSessionManager(target, logger, backend, engine);
        var session = deploy(manager, "drain", 1);
        AtomicBoolean closed = new AtomicBoolean();
        session.own(() -> closed.set(true));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread query = new Thread(
                () -> {
                    try {
                        if (register)
                            session.hookUnique(marker("MEOWSCOPE_LOOKUP_UNIQUE_TARGET"), "late", HookChain::proceed);
                        else
                            check(
                                    session.findMethods(marker("MEOWSCOPE_LOOKUP_UNIQUE_TARGET"))
                                                    .status()
                                            == MethodSearchResult.Status.UNIQUE,
                                    "Admitted query lost result");
                        if (register) throw new AssertionError("Stopped query registered Hook");
                    } catch (Throwable e) {
                        failure.set(e);
                    }
                },
                "lookup-query");
        query.setDaemon(true);
        query.start();
        try {
            check(entered.await(5, TimeUnit.SECONDS), "Native Bridge did not open");
            session.stop();
            check(session.state() == ScriptSession.State.STOPPING && !closed.get(), "Cleanup raced query");
            check(!session.awaitStopped(20), "Stopped before admitted query returned");
            var d = engine.diagnostics();
            check(d.active == 1 && d.closed == 0, "Test did not hold real Bridge");
            error(LookupException.Code.SESSION_STOPPED, () -> session.findMethods(marker("absent")));
        } finally {
            release.countDown();
            query.join(5000);
        }
        check(!query.isAlive(), "Query thread retained");
        if (register)
            check(
                    failure.get() instanceof LookupException
                            && ((LookupException) failure.get()).code() == LookupException.Code.SESSION_STOPPED,
                    "Late registration error: " + failure.get());
        else check(failure.get() == null, "Admitted query failed: " + failure.get());
        check(session.awaitStopped(5000) && closed.get(), "Query lease retained cleanup");
        balanced(engine);
        check(value("x").equals("MEOWSCOPE_LOOKUP_UNIQUE_TARGETx"), "Late Hook survived stop");
    }

    @Override
    public synchronized String call() throws Exception {
        if (used) throw new IllegalStateException("LOOKUP requires fresh process");
        used = true;
        String run = UUID.randomUUID().toString();
        DexKitLookupEngine engine = new DexKitLookupEngine(loader);
        var manager = new ScriptSessionManager(target, logger, backend, engine);
        try {
            ScriptSession session = deploy(manager, "preview", 1);
            var unique = marker("MEOWSCOPE_LOOKUP_UNIQUE_TARGET");
            var result = session.findMethods(unique);
            balanced(engine);
            check(
                    result.status() == MethodSearchResult.Status.UNIQUE && result.candidateCount() == 1,
                    "Unique candidate");
            var candidate = result.requireUnique();
            check(candidate.declaringClass().equals(PROBE) && candidate.name().equals("a"), "Detached signature");
            check(
                    candidate.parameters().equals(Collections.singletonList("java.lang.String"))
                            && candidate.returnType().equals("java.lang.String"),
                    "Detached types");
            check(
                    candidate.source().engine().equals("DexKit")
                            && candidate.source().version().equals("2.3.1")
                            && candidate.source().size() > 0,
                    "Source metadata");
            check(
                    candidate
                            .source()
                            .location()
                            .equals(new java.io.File(target.apkPaths().get(0)).getCanonicalPath()),
                    "Wrong APK source");
            check(result.sources().size() == target.apkPaths().size(), "Missing APK coverage");
            check(
                    engine.resolve(candidate, target).getDeclaringClass().getClassLoader() == target.classLoader(),
                    "Resolve after Bridge close / loader");
            try {
                result.candidates().clear();
                throw new AssertionError("Mutable candidates");
            } catch (UnsupportedOperationException expected) {
                checks++;
            }
            check(
                    session.findMethods(MethodQuery.dex()
                                            .declaringClass(PROBE)
                                            .name("a")
                                            .parameters("java.lang.String")
                                            .returns("java.lang.String")
                                            .requireModifiers(Modifier.PUBLIC | Modifier.STATIC)
                                            .usingStrings("MEOWSCOPE_LOOKUP_UNIQUE_TARGET")
                                            .build())
                                    .status()
                            == MethodSearchResult.Status.UNIQUE,
                    "DEX exact signature/modifier filters");
            balanced(engine);
            check(
                    session.findMethods(MethodQuery.dex()
                                            .declaringClass(PROBE)
                                            .name("a")
                                            .parameters("int")
                                            .build())
                                    .status()
                            == MethodSearchResult.Status.NOT_FOUND,
                    "DEX parameter mismatch accepted");
            balanced(engine);
            check(
                    session.findMethods(MethodQuery.dex()
                                            .declaringClass(PROBE)
                                            .name("a")
                                            .forbidModifiers(Modifier.STATIC)
                                            .build())
                                    .status()
                            == MethodSearchResult.Status.NOT_FOUND,
                    "DEX forbidden modifiers ignored");
            balanced(engine);
            var none = marker("MEOWSCOPE_LOOKUP_ABSENT");
            check(session.findMethods(none).status() == MethodSearchResult.Status.NOT_FOUND, "Zero result");
            balanced(engine);
            error(LookupException.Code.NOT_FOUND, () -> session.hookUnique(none, "none", HookChain::proceed));
            balanced(engine);
            var many = marker("MEOWSCOPE_LOOKUP_AMBIGUOUS");
            check(session.findMethods(many).candidateCount() == 2, "Ambiguous count");
            balanced(engine);
            error(LookupException.Code.AMBIGUOUS, () -> session.hookUnique(many, "many", HookChain::proceed));
            balanced(engine);
            error(
                    LookupException.Code.RESULT_LIMIT,
                    () -> session.findMethods(MethodQuery.dex()
                            .usingStrings("MEOWSCOPE_LOOKUP_AMBIGUOUS")
                            .limit(1)
                            .build()));
            balanced(engine);
            check(
                    session.findMethods(marker("LOOKUP_UNIQUE")).status() == MethodSearchResult.Status.NOT_FOUND,
                    "String matching was not exact");
            balanced(engine);
            var unsafe = MethodQuery.dex()
                    .declaringClass("io.github.xiaotong6666.meowscope.runtime.ReservedLookupFixture")
                    .usingStrings("MEOWSCOPE_LOOKUP_RESERVED")
                    .build();
            var denied = session.findMethods(unsafe);
            check(
                    denied.status() == MethodSearchResult.Status.UNSUPPORTED_TARGET
                            && denied.candidates().get(0).rejectionReason().contains("Protected"),
                    "Missing policy preview");
            error(
                    LookupException.Code.UNSUPPORTED_TARGET,
                    () -> session.hookUnique(unsafe, "unsafe", HookChain::proceed));
            balanced(engine);
            long before = engine.diagnostics().opened;
            var reflect = MethodQuery.reflection(PROBE)
                    .name("overload")
                    .parameters("int[]")
                    .returns("java.lang.String")
                    .requireModifiers(Modifier.STATIC | Modifier.PUBLIC)
                    .build();
            var reflected = session.findMethods(reflect);
            check(
                    reflected.status() == MethodSearchResult.Status.UNIQUE
                            && reflected.requireUnique().source().engine().equals("EzXHelper"),
                    "Reflection signature filters");
            check(
                    engine.resolve(reflected.requireUnique(), target).getParameterTypes()[0] == int[].class,
                    "Array descriptor resolution");
            check(
                    session.findMethods(MethodQuery.reflection(PROBE)
                                            .name("overload")
                                            .build())
                                    .status()
                            == MethodSearchResult.Status.AMBIGUOUS,
                    "Reflection overloads");
            check(
                    session.findMethods(MethodQuery.reflection("missing.NoClass")
                                            .build())
                                    .status()
                            == MethodSearchResult.Status.NOT_FOUND,
                    "Absent class");
            check(
                    session.findMethods(MethodQuery.reflection("java.lang.ThreadLocal")
                                            .name("get")
                                            .parameters()
                                            .build())
                                    .status()
                            == MethodSearchResult.Status.UNSUPPORTED_TARGET,
                    "Protected Boot method");
            check(engine.diagnostics().opened == before, "Reflection opened native Bridge");
            error(
                    LookupException.Code.SOURCE_UNAVAILABLE,
                    () -> engine.find(
                            unique,
                            new ScriptTarget(target.packageName(), target.processName(), target.classLoader())));
            List<String> incomplete = new ArrayList<>(target.apkPaths());
            incomplete.add("/missing/meowscope-split.apk");
            error(
                    LookupException.Code.SOURCE_UNAVAILABLE,
                    () -> engine.find(
                            unique,
                            new ScriptTarget(
                                    target.packageName(), target.processName(), target.classLoader(), incomplete)));
            check(engine.diagnostics().opened == before, "Incomplete split query scanned partial sources");
            DexKitLookupEngine failing = new DexKitLookupEngine(loader, source -> {
                throw new IllegalStateException("observer failure");
            });
            error(LookupException.Code.QUERY_FAILED, () -> failing.find(unique, target));
            balanced(failing);
            check(failing.diagnostics().opened == 1, "Error did not execute inside Bridge");
            java.io.File copy = java.io.File.createTempFile("meowscope-lookup-", ".apk", cacheDirectory);
            try {
                java.nio.file.Files.copy(
                        new java.io.File(target.apkPaths().get(0)).toPath(),
                        copy.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                ScriptTarget copied = new ScriptTarget(
                        target.packageName(),
                        target.processName(),
                        target.classLoader(),
                        Collections.singletonList(copy.getPath()));
                MethodCandidate detached = engine.find(unique, copied).requireUnique();
                balanced(engine);
                check(copy.setLastModified(copy.lastModified() + 20000), "Could not change fixture metadata");
                error(LookupException.Code.SOURCE_CHANGED, () -> engine.resolve(detached, copied));
                DexKitLookupEngine changing = new DexKitLookupEngine(loader, source -> {
                    if (!copy.setLastModified(source.modified() + 20000))
                        throw new IllegalStateException("Cannot mutate source fixture");
                });
                error(LookupException.Code.SOURCE_CHANGED, () -> changing.find(unique, copied));
                balanced(changing);
                check(changing.diagnostics().opened == 1, "Source-change test did not use Bridge");
            } finally {
                java.nio.file.Files.deleteIfExists(copy.toPath());
            }
            stop(session);
            error(
                    LookupException.Code.SESSION_STOPPED,
                    () -> session.hookUnique(unique, "stopped", HookChain::proceed));
            check(value("x").equals("MEOWSCOPE_LOOKUP_UNIQUE_TARGETx"), "Baseline");
            ScriptSession old = deploy(manager, "main", 1);
            check(value("x").equals("g1[MEOWSCOPE_LOOKUP_UNIQUE_TARGETx]"), "Lookup-to-Hook failed");
            for (long generation = 2; generation <= 4; generation++) {
                ScriptSession next = deploy(manager, "main", generation);
                check(old.awaitStopped(5000), "Old generation not drained");
                check(
                        value("x").equals("g" + generation + "[MEOWSCOPE_LOOKUP_UNIQUE_TARGETx]"),
                        "Updated Hook stacked");
                old = next;
            }
            stop(old);
            check(value("x").equals("MEOWSCOPE_LOOKUP_UNIQUE_TARGETx"), "Original not restored");
            drain(false);
            drain(true);
            balanced(engine);
            check(
                    engine.diagnostics().opened > 0 && engine.diagnostics().nativeLibrary != null,
                    "Native library not loaded");
            logger.accept(
                    "LOOKUP_SUITE run=" + run + " PASS checks=" + checks + " bridges=" + engine.diagnostics().opened
                            + "/" + engine.diagnostics().closed + " native=" + engine.diagnostics().nativeLibrary);
            return "LOOKUP PASS checks=" + checks + " run=" + run;
        } catch (Exception | Error error) {
            logger.accept("LOOKUP_SUITE run=" + run + " FAIL " + error);
            throw error;
        } finally {
            for (ScriptSession session : sessions) session.stop();
            for (ScriptSession session : sessions) session.awaitStopped(5000);
        }
    }
}
