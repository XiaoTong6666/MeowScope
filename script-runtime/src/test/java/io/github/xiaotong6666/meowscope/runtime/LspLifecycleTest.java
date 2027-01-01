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

import android.app.AppComponentFactory;
import android.content.pm.ApplicationInfo;
import io.github.libxposed.api.XposedModuleInterface;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class LspLifecycleTest {
    private final XposedModuleInterface.ModuleLoadedParam module = new XposedModuleInterface.ModuleLoadedParam() {
        public boolean isSystemServer() {
            return false;
        }

        public String getProcessName() {
            return "fixture";
        }
    };
    private final XposedModuleInterface.PackageReadyParam pkg = new XposedModuleInterface.PackageReadyParam() {
        public String getPackageName() {
            return "fixture";
        }

        public ApplicationInfo getApplicationInfo() {
            return null;
        }

        public boolean isFirstPackage() {
            return true;
        }

        public ClassLoader getDefaultClassLoader() {
            return getClass().getClassLoader();
        }

        public ClassLoader getClassLoader() {
            return getDefaultClassLoader();
        }

        public AppComponentFactory getAppComponentFactory() {
            return null;
        }
    };

    private abstract static class Listener implements DynamicScript, XposedModuleInterface {
        ScriptContext context;

        public void onStart(ScriptContext context) {
            this.context = context;
        }
    }

    private ScriptSession start(DynamicScript script, LspLifecycleDispatcher dispatcher) throws Exception {
        return start(script, dispatcher, true);
    }

    private ScriptSession start(DynamicScript script, LspLifecycleDispatcher dispatcher, boolean replay)
            throws Exception {
        ScriptSession session = new ScriptSession(
                "lifecycle",
                1,
                1,
                new ScriptTarget("fixture", "fixture", getClass().getClassLoader()),
                ignored -> {},
                new ScriptHookRegistry(HookBackend.UNAVAILABLE),
                (entry, dexes) ->
                        new ScriptSession.LoadedEntry(script, script.getClass().getClassLoader()),
                ignored -> {},
                ignored -> {},
                LookupEngine.UNAVAILABLE);
        session.start("entry", new ByteBuffer[0], List.of(), next -> dispatcher.attach(next, replay));
        return session;
    }

    private static void stop(ScriptSession session) throws Exception {
        session.stop();
        assertTrue(session.awaitStopped(5000));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @Test
    public void startupReplaysOnlyPastEventsAndForwardsOriginalParameters() throws Exception {
        var dispatcher = new LspLifecycleDispatcher();
        dispatcher.onModuleLoaded(module);
        List<String> calls = new ArrayList<>();
        Listener listener = new Listener() {
            public void onModuleLoaded(ModuleLoadedParam param) {
                assertSame(module, param);
                calls.add("module:" + context.lspLifecycleReplay());
            }

            public void onPackageLoaded(PackageLoadedParam param) {
                assertSame(pkg, param);
                calls.add("loaded:" + context.lspLifecycleReplay());
            }

            public void onPackageReady(PackageReadyParam param) {
                assertSame(pkg, param);
                calls.add("ready:" + context.lspLifecycleReplay());
            }

            public void onSystemServerStarting(SystemServerStartingParam param) {
                assertSame(pkg.getClassLoader(), param.getClassLoader());
                calls.add("system:" + context.lspLifecycleReplay());
            }
        };
        ScriptSession session = start(listener, dispatcher);
        dispatcher.onPackageLoaded(pkg);
        dispatcher.onPackageReady(pkg);
        dispatcher.onSystemServerStarting(pkg::getClassLoader);
        assertEquals(List.of("module:true", "loaded:false", "ready:false", "system:false"), calls);
        assertFalse(session.lspLifecycleReplay());
        stop(session);
        dispatcher.onPackageReady(pkg);
        assertEquals(4, calls.size());
        dispatcher.close();
    }

    @Test
    public void liveDeploymentGetsOrderedSnapshotsAfterOnStart() throws Exception {
        var dispatcher = new LspLifecycleDispatcher();
        dispatcher.onModuleLoaded(module);
        dispatcher.onPackageLoaded(pkg);
        dispatcher.onPackageReady(pkg);
        List<String> calls = new ArrayList<>();
        ScriptSession session = start(
                new Listener() {
                    public void onStart(ScriptContext context) {
                        super.onStart(context);
                        calls.add("start");
                    }

                    public void onModuleLoaded(ModuleLoadedParam param) {
                        calls.add("module:" + context.lspLifecycleReplay());
                    }

                    public void onPackageLoaded(PackageLoadedParam param) {
                        calls.add("loaded:" + context.lspLifecycleReplay());
                    }

                    public void onPackageReady(PackageReadyParam param) {
                        calls.add("ready:" + context.lspLifecycleReplay());
                    }
                },
                dispatcher);
        assertEquals(List.of("start", "module:true", "loaded:true", "ready:true"), calls);
        stop(session);
        dispatcher.close();
    }

    @Test
    public void stopWaitsForAdmittedLifecycleCallbackAndRejectsLaterCallbacks() throws Exception {
        var dispatcher = new LspLifecycleDispatcher();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var stopped = new AtomicInteger();
        var calls = new AtomicInteger();
        ScriptSession session = start(
                new Listener() {
                    public void onPackageReady(PackageReadyParam param) {
                        calls.incrementAndGet();
                        entered.countDown();
                        await(release);
                    }

                    public void onStop(ScriptContext context) {
                        stopped.incrementAndGet();
                    }
                },
                dispatcher);
        var executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> active = executor.submit(() -> dispatcher.onPackageReady(pkg));
            await(entered);
            session.stop();
            assertFalse(session.awaitStopped(20));
            assertEquals(0, stopped.get());
            release.countDown();
            active.get(5, TimeUnit.SECONDS);
            assertTrue(session.awaitStopped(5000));
            dispatcher.onPackageReady(pkg);
            assertEquals(1, calls.get());
            assertEquals(1, stopped.get());
        } finally {
            release.countDown();
            executor.shutdownNow();
            stop(session);
            dispatcher.close();
        }
    }

    @Test
    public void callbackFailureIsDiagnosedWithoutPreventingAnotherListener() throws Exception {
        var dispatcher = new LspLifecycleDispatcher();
        var calls = new AtomicInteger();
        ScriptSession broken = start(
                new Listener() {
                    public void onPackageReady(PackageReadyParam param) {
                        throw new IllegalArgumentException("fixture");
                    }
                },
                dispatcher);
        ScriptSession healthy = start(
                new Listener() {
                    public void onPackageReady(PackageReadyParam param) {
                        calls.incrementAndGet();
                    }
                },
                dispatcher);
        dispatcher.onPackageReady(pkg);
        assertEquals(1, calls.get());
        assertEquals("lsp-lifecycle", broken.snapshot().failurePhase);
        assertEquals(ScriptSession.State.ACTIVE, broken.state());
        stop(broken);
        stop(healthy);
        dispatcher.close();
    }

    @Test
    public void reloadPreservesSnapshotsForNewScriptsWithoutReplayingRestoredSessions() throws Exception {
        var old = new LspLifecycleDispatcher();
        old.onModuleLoaded(module);
        old.onPackageLoaded(pkg);
        old.onPackageReady(pkg);
        old.onSystemServerStarting(pkg::getClassLoader);
        Object[] history = old.snapshotHistory();
        old.close();
        var next = new LspLifecycleDispatcher();
        // A framework can publish the new module before it invokes onHotReloaded.
        next.onPackageReady(pkg);
        next.restoreHistory(history);
        List<String> calls = new ArrayList<>();
        Listener listener = new Listener() {
            public void onModuleLoaded(ModuleLoadedParam p) {
                assertNotSame(module, p);
                assertEquals(module.getProcessName(), p.getProcessName());
                assertFalse(p.isSystemServer());
                calls.add("module:" + context.lspLifecycleReplay());
            }

            public void onPackageLoaded(PackageLoadedParam p) {
                assertNotSame(pkg, p);
                assertEquals(pkg.getPackageName(), p.getPackageName());
                assertSame(pkg.getDefaultClassLoader(), p.getDefaultClassLoader());
                assertTrue(p.isFirstPackage());
                calls.add("loaded:" + context.lspLifecycleReplay());
            }

            public void onPackageReady(PackageReadyParam p) {
                assertSame(pkg.getClassLoader(), p.getClassLoader());
                assertNull(p.getAppComponentFactory());
                calls.add("ready:" + context.lspLifecycleReplay());
            }

            public void onSystemServerStarting(SystemServerStartingParam p) {
                assertSame(pkg.getClassLoader(), p.getClassLoader());
                calls.add("system:" + context.lspLifecycleReplay());
            }
        };
        ScriptSession restored = start(listener, next, false);
        assertEquals(List.of("ready:false"), calls);
        next.onPackageReady(pkg);
        assertEquals(List.of("ready:false", "ready:false"), calls);
        stop(restored);
        calls.clear();
        ScriptSession deployed = start(listener, next);
        assertEquals(
                List.of("module:true", "loaded:true", "ready:true", "system:true", "ready:true", "ready:true"), calls);
        stop(deployed);
        next.close();
    }

    @Test
    public void publishRacingStartupCatchupHasNoLostOrDuplicatedEvent() throws Exception {
        var dispatcher = new LspLifecycleDispatcher();
        dispatcher.onModuleLoaded(module);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        List<String> calls = new CopyOnWriteArrayList<>();
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<ScriptSession> deploying = executor.submit(() -> start(
                    new Listener() {
                        public void onModuleLoaded(ModuleLoadedParam param) {
                            entered.countDown();
                            await(release);
                            calls.add("module");
                        }

                        public void onPackageReady(PackageReadyParam param) {
                            calls.add("ready");
                        }
                    },
                    dispatcher));
            await(entered);
            Future<?> publishing = executor.submit(() -> dispatcher.onPackageReady(pkg));
            release.countDown();
            ScriptSession session = deploying.get(5, TimeUnit.SECONDS);
            publishing.get(5, TimeUnit.SECONDS);
            assertEquals(List.of("module", "ready"), calls);
            stop(session);
        } finally {
            release.countDown();
            executor.shutdownNow();
            dispatcher.close();
        }
    }
}
