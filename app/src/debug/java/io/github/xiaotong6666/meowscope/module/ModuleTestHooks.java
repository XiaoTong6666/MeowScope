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

import android.util.Log;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.lookup.DexKitNativeLoader;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptTarget;
import java.util.*;
import java.util.zip.ZipFile;

/** Debug-only fixture integration; no probe classes or payloads enter the release module. */
final class ModuleTestHooks {
    private final XposedModule module;
    private ScriptSession session;

    ModuleTestHooks(XposedModule module) {
        this.module = module;
    }

    boolean active() {
        return session != null;
    }

    void onEndpoint(String packageName, ClassLoader loader, TargetEndpoint endpoint) throws Exception {
        if (!packageName.equals("io.github.xiaotong6666.meowscope.testtarget")) return;
        loader.loadClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe")
                .getField("unauthorized")
                .set(null, (java.util.concurrent.Callable<Boolean>) () -> {
                    long identity = android.os.Binder.clearCallingIdentity();
                    try {
                        endpoint.describe();
                        return false;
                    } catch (SecurityException expected) {
                        return true;
                    } finally {
                        android.os.Binder.restoreCallingIdentity(identity);
                    }
                });
    }

    void onPackageReady(PackageReadyParam param, String processName) {
        if (!param.getPackageName().equals("io.github.xiaotong6666.meowscope.testtarget") || session != null) return;
        try {
            var failureBudget = new java.util.concurrent.atomic.AtomicInteger();
            var injectedFailures = new java.util.concurrent.atomic.AtomicInteger();
            Class<?> probe =
                    param.getClassLoader().loadClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
            probe.getField("endpointState").set(null, (java.util.concurrent.Callable<android.os.Bundle>) () -> {
                android.os.Bundle state = new android.os.Bundle();
                var field = MeowScopeModule.class.getDeclaredField("endpoint");
                field.setAccessible(true);
                Object endpoint = field.get(module);
                state.putInt("pid", android.os.Process.myPid());
                state.putBoolean("endpoint", endpoint != null);
                var attempts = MeowScopeModule.class.getDeclaredField("endpointAttempts");
                attempts.setAccessible(true);
                var retry = MeowScopeModule.class.getDeclaredField("endpointRetryTask");
                retry.setAccessible(true);
                synchronized (module) {
                    state.putInt("setupAttempts", attempts.getInt(module));
                    state.putBoolean("retryPending", retry.get(module) != null);
                }
                state.putInt("failureBudget", failureBudget.get());
                state.putInt("injectedFailures", injectedFailures.get());
                var runtimeField = MeowScopeModule.class.getDeclaredField("runtime");
                runtimeField.setAccessible(true);
                Object runtime = runtimeField.get(module);
                var closed = ProcessRuntime.class.getDeclaredField("closed");
                closed.setAccessible(true);
                state.putBoolean("runtimeClosed", closed.getBoolean(runtime));
                state.putInt("runtimeIdentity", System.identityHashCode(runtime));

                if (endpoint != null) {
                    var lease = TargetEndpoint.class.getDeclaredField("controller");
                    lease.setAccessible(true);
                    android.os.IBinder binder = (android.os.IBinder) lease.get(endpoint);
                    state.putBoolean("leaseAlive", binder != null && binder.isBinderAlive());
                    var check = TargetEndpoint.class.getDeclaredField("controllerCheck");
                    check.setAccessible(true);
                    synchronized (endpoint) {
                        state.putString("confirmation", (String) check.get(endpoint));
                    }

                    var preferences = TargetEndpoint.class.getDeclaredField("prefs");
                    preferences.setAccessible(true);
                    Object prefs = preferences.get(endpoint);
                    for (var member : prefs.getClass().getDeclaredFields()) {
                        if (!java.util.Map.class.isAssignableFrom(member.getType())
                                && !java.util.Collection.class.isAssignableFrom(member.getType())) continue;
                        member.setAccessible(true);
                        Object value = member.get(prefs);
                        java.util.Collection<?> entries = value instanceof java.util.Map<?, ?> map
                                ? map.keySet()
                                : value instanceof java.util.Collection<?> collection
                                        ? collection
                                        : java.util.List.of();
                        synchronized (value) {
                            long count = entries.stream()
                                    .filter(key -> key
                                                    instanceof
                                                    android.content.SharedPreferences.OnSharedPreferenceChangeListener
                                            && key.getClass().getName().startsWith(TargetEndpoint.class.getName()))
                                    .count();
                            if (count > 0) state.putLong("endpointListeners", count);
                        }
                    }
                }
                state.putLong(
                        "registrationThreads",
                        Thread.getAllStackTraces().keySet().stream()
                                .filter(thread -> thread.getName().equals("meowscope-registration"))
                                .count());
                return state;
            });
            java.io.File fault = new java.io.File(param.getApplicationInfo().dataDir, "cache/endpoint-setup-fail-once");
            java.io.File repeatedFault =
                    new java.io.File(param.getApplicationInfo().dataDir, "cache/endpoint-setup-fail-five");
            if (repeatedFault.isFile() && repeatedFault.delete()) failureBudget.set(5);
            else if (fault.isFile() && fault.delete()) failureBudget.set(1);
            if (failureBudget.get() > 0) {
                module.hook(Class.forName("android.app.ContextImpl").getDeclaredMethod("getPackageManager"))
                        .setId("meowscope:fixture-endpoint-setup-failure")
                        .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PASSTHROUGH)
                        .intercept(chain -> {
                            boolean constructor = java.util.Arrays.stream(
                                            Thread.currentThread().getStackTrace())
                                    .anyMatch(frame -> frame.getClassName().equals(TargetEndpoint.class.getName())
                                            && frame.getMethodName().equals("<init>"));
                            if (constructor && failureBudget.getAndUpdate(count -> Math.max(0, count - 1)) > 0) {
                                injectedFailures.incrementAndGet();
                                Log.w(
                                        "meowscope-lifecycle-probe",
                                        "FAULT_INJECTED endpoint constructor getPackageManager once");
                                throw new SecurityException("FIXTURE_ENDPOINT_SETUP_FAILURE_ONCE");
                            }
                            return chain.proceed();
                        });
            }
            java.io.File startFault =
                    new java.io.File(param.getApplicationInfo().dataDir, "cache/endpoint-start-fail-once");
            if (startFault.isFile() && startFault.delete()) {
                var armed = new java.util.concurrent.atomic.AtomicBoolean(true);
                module.hook(java.util.concurrent.ScheduledThreadPoolExecutor.class.getDeclaredMethod(
                                "scheduleWithFixedDelay",
                                Runnable.class,
                                long.class,
                                long.class,
                                java.util.concurrent.TimeUnit.class))
                        .setId("meowscope:fixture-endpoint-start-failure")
                        .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PASSTHROUGH)
                        .intercept(chain -> {
                            boolean starting = java.util.Arrays.stream(
                                            Thread.currentThread().getStackTrace())
                                    .anyMatch(frame -> frame.getClassName().equals(TargetEndpoint.class.getName())
                                            && frame.getMethodName().equals("start"));
                            if (starting && armed.compareAndSet(true, false)) {
                                Log.w(
                                        "meowscope-lifecycle-probe",
                                        "FAULT_INJECTED endpoint schedule after listener registration once");
                                throw new java.util.concurrent.RejectedExecutionException(
                                        "FIXTURE_ENDPOINT_START_FAILURE_ONCE");
                            }
                            return chain.proceed();
                        });
            }
        } catch (Throwable failure) {
            throw new IllegalStateException("Lifecycle fixture setup failed", failure);
        }
        try (ZipFile apk = new ZipFile(module.getModuleApplicationInfo().sourceDir)) {
            var entry = apk.getEntry("assets/hello-runtime.dexs");
            if (entry == null) throw new IllegalStateException("Missing embedded fixture");
            session = FixtureBootstrap.start(
                    apk.getInputStream(entry),
                    new ScriptTarget(param.getPackageName(), processName, param.getClassLoader()),
                    message -> module.log(Log.INFO, "meowscope-RUNTIME", message));
            param.getClassLoader()
                    .loadClass("io.github.xiaotong6666.meowscope.testtarget.RuntimeProbe")
                    .getMethod("markLsp", String.class)
                    .invoke(null, session.sessionId());
            var lifecycle = apk.getEntry("assets/hook-lifecycle.dexs");
            if (lifecycle == null) throw new IllegalStateException("Missing HOOK_LIFECYCLE fixture");
            var bundle = new DexsBundleReader().read(apk.getInputStream(lifecycle), DexsBundleReader.LOCAL_FIXTURE);
            Class<?> probe =
                    param.getClassLoader().loadClass("io.github.xiaotong6666.meowscope.testtarget.HookLifecycleProbe");
            probe.getField("bridge")
                    .set(
                            null,
                            new HookLifecycleHarness(
                                    new ScriptTarget(param.getPackageName(), processName, param.getClassLoader()),
                                    new LspBackend(module),
                                    bundle,
                                    message -> module.log(Log.INFO, "meowscope-HOOK_LIFECYCLE", message)));

            List<String> sources = new ArrayList<>();
            sources.add(param.getApplicationInfo().sourceDir);
            if (param.getApplicationInfo().splitSourceDirs != null)
                Collections.addAll(sources, param.getApplicationInfo().splitSourceDirs);
            ScriptTarget lookupTarget =
                    new ScriptTarget(param.getPackageName(), processName, param.getClassLoader(), sources);
            var lookupEntry = apk.getEntry("assets/method-lookup.dexs");
            if (lookupEntry == null) throw new IllegalStateException("Missing LOOKUP fixture");
            var lookupBundle =
                    new DexsBundleReader().read(apk.getInputStream(lookupEntry), DexsBundleReader.LOCAL_FIXTURE);
            param.getClassLoader()
                    .loadClass("io.github.xiaotong6666.meowscope.testtarget.MethodLookupProbe")
                    .getField("bridge")
                    .set(
                            null,
                            new MethodLookupHarness(
                                    lookupTarget,
                                    new LspBackend(module),
                                    lookupBundle,
                                    new DexKitNativeLoader(module.getModuleApplicationInfo().nativeLibraryDir),
                                    new java.io.File(param.getApplicationInfo().dataDir, "cache"),
                                    message -> module.log(Log.INFO, "meowscope-LOOKUP", message)));

        } catch (Throwable error) {
            module.log(Log.ERROR, "meowscope-RUNTIME", "Fixture failed", error);
        }
    }
}
