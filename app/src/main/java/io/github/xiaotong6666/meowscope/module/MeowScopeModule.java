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
import io.github.xiaotong6666.meowscope.lookup.*;
import io.github.xiaotong6666.meowscope.protocol.StartupProfile;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptTarget;
import java.util.*;

public final class MeowScopeModule extends XposedModule {
    private String processName;
    private final ModuleTestHooks testHooks = new ModuleTestHooks(this);
    private TargetEndpoint endpoint;
    private boolean bootstrap;
    private java.util.concurrent.ScheduledExecutorService endpointRetry;
    private int endpointAttempts;
    private java.util.concurrent.ScheduledFuture<?> endpointRetryTask;
    private HookHandle bootstrapHook;
    private volatile boolean retiring;
    private volatile boolean coldStart;
    private ProcessRuntime runtime;
    private List<StartupProfile> startupProfiles;
    private android.os.IBinder debugProcessService;
    private android.os.Bundle debugIdentity;
    private final LspLifecycleDispatcher lifecycle = new LspLifecycleDispatcher();

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        android.util.Log.i(
                "meowscope-connect",
                "module_loaded sdk=" + android.os.Build.VERSION.SDK_INT
                        + " uid=" + android.os.Process.myUid() + " pid=" + android.os.Process.myPid()
                        + " process=" + processName + " version="
                        + io.github.xiaotong6666.meowscope.BuildConfig.VERSION_NAME
                        + " moduleUid=" + getModuleApplicationInfo().uid
                        + " nativeDir=" + getModuleApplicationInfo().nativeLibraryDir
                        + " apk=" + getModuleApplicationInfo().sourceDir);
        int appId = android.os.Process.myUid() % 100000;
        if (appId >= 90000) {
            try {
                debugProcessService = LspDebugProcess.from(param);
                debugIdentity = LspDebugProcess.request(debugProcessService, "identity", null);
                if (debugIdentity == null
                        || debugIdentity.getInt("uid") != android.os.Process.myUid()
                        || debugIdentity.getInt("pid") != android.os.Process.myPid()
                        || !processName.equals(debugIdentity.getString("process")))
                    throw new SecurityException("Unverified isolated identity");
            } catch (Exception failure) {
                throw new IllegalStateException("LSP isolated identity unavailable", failure);
            }
        }
        coldStart = true;
        lifecycle.onModuleLoaded(param);
    }

    private synchronized List<StartupProfile> startupProfiles() {
        if (startupProfiles == null) {
            try {
                startupProfiles = StartupProfile.decode(
                        getRemotePreferences(StartupProfile.GROUP).getString(StartupProfile.KEY, ""));
            } catch (Throwable failure) {
                startupProfiles = Collections.emptyList();
                log(
                        Log.ERROR,
                        "meowscope-startup",
                        "Startup configuration unavailable: "
                                + failure.getClass().getName());
            }
        }
        return startupProfiles;
    }

    private synchronized ProcessRuntime prepare(PackageLoadedParam param, ClassLoader loader) throws Exception {
        if (retiring) throw new IllegalStateException("Framework generation is retiring");
        if (debugIdentity != null && !param.getPackageName().equals(debugIdentity.getString("package")))
            throw new SecurityException("Loaded package differs from the AMS owner");
        if (runtime == null) {
            List<String> paths = new ArrayList<>();
            paths.add(param.getApplicationInfo().sourceDir);
            if (param.getApplicationInfo().splitSourceDirs != null)
                Collections.addAll(paths, param.getApplicationInfo().splitSourceDirs);
            runtime = new ProcessRuntime(
                    new ScriptTarget(
                            param.getPackageName(),
                            processName,
                            loader,
                            paths,
                            debugIdentity == null ? "app" : debugIdentity.getString("role")),
                    this,
                    param.getApplicationInfo().dataDir,
                    lifecycle);
        }
        if (!bootstrap) {
            bootstrapHook = hook(android.app.Application.class.getDeclaredMethod(
                            "attach", android.content.Context.class))
                    .setId("meowscope:control-bootstrap")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                            ProcessRuntime process = runtime;
                            process.resources.applicationReady(chain.getThisObject());
                            initializeEndpoint(
                                    (android.content.Context) chain.getArgs().get(0), process, loader);
                        } catch (Throwable failure) {
                            android.util.Log.w(
                                    "meowscope-connect",
                                    "target_registration stage=endpoint_setup package=" + param.getPackageName()
                                            + " process=" + processName + " apk="
                                            + getModuleApplicationInfo().sourceDir,
                                    failure);
                            log(
                                    Log.ERROR,
                                    "meowscope-control",
                                    "Endpoint setup failed: "
                                            + failure.getClass().getName());
                        }
                        return result;
                    });
            bootstrap = true;
        }
        return runtime;
    }

    /** Publication and retirement share this monitor; no registration producer precedes publication. */
    private synchronized void initializeEndpoint(
            android.content.Context context, ProcessRuntime process, ClassLoader loader) {
        if (retiring || endpoint != null || runtime != process || endpointRetryTask != null || endpointAttempts >= 5)
            return;
        TargetEndpoint candidate = null;
        endpointAttempts++;
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            candidate = new TargetEndpoint(context, process, this, debugProcessService, debugIdentity);
            endpoint = candidate;
            candidate.start(context);
            try {
                testHooks.onEndpoint(process.target.packageName(), loader, candidate);
            } catch (Exception fixtureFailure) {
                android.util.Log.w("meowscope-connect", "Endpoint fixture integration failed", fixtureFailure);
            }
            if (endpointRetry != null) {
                endpointRetry.shutdown();
                endpointRetry = null;
            }
        } catch (Throwable failure) {
            if (endpoint == candidate) endpoint = null;
            if (candidate != null) candidate.dispose();
            boolean retry = failure instanceof RuntimeException
                    && !(failure instanceof IllegalArgumentException)
                    && endpointAttempts < 5;
            if (retry) {
                if (endpointRetry == null)
                    endpointRetry = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task -> {
                        Thread thread = new Thread(task, "meowscope-endpoint-setup");
                        thread.setDaemon(true);
                        thread.setContextClassLoader(MeowScopeModule.class.getClassLoader());
                        return thread;
                    });
                endpointRetryTask = endpointRetry.schedule(
                        () -> {
                            synchronized (MeowScopeModule.this) {
                                endpointRetryTask = null;
                                initializeEndpoint(context, process, loader);
                            }
                        },
                        1L << (endpointAttempts - 1),
                        java.util.concurrent.TimeUnit.SECONDS);
            } else if (endpointRetry != null) {
                endpointRetry.shutdown();
                endpointRetry = null;
            }
            try {
                android.util.Log.w(
                        "meowscope-connect",
                        "target_registration stage=endpoint_setup attempt=" + endpointAttempts + " retry=" + retry
                                + " state=" + (retry ? "retry_pending" : "failed")
                                + " reason="
                                + (!retry && endpointAttempts >= 5
                                        ? "attempt_limit"
                                        : failure.getClass().getName())
                                + " package=" + process.target.packageName(),
                        failure);
            } catch (Throwable ignoredLog) {
                // Logging cannot cancel an already scheduled recovery.
            }
        }
    }

    @Override
    @android.annotation.TargetApi(29)
    public void onPackageLoaded(PackageLoadedParam param) {
        if (retiring) return;
        try {
            if (coldStart) startPackageLoaded(param);
        } finally {
            lifecycle.onPackageLoaded(param);
        }
    }

    @android.annotation.TargetApi(29)
    private void startPackageLoaded(PackageLoadedParam param) {
        if (!param.isFirstPackage() || param.getPackageName().equals("io.github.xiaotong6666.meowscope")) return;
        List<StartupProfile> profiles = startupProfiles();
        if (profiles.stream()
                .noneMatch(p -> p.matches(param.getPackageName(), processName)
                        && p.stage == StartupProfile.Stage.PACKAGE_LOADED)) return;
        try {
            prepare(param, param.getDefaultClassLoader()).startProfiles(profiles, StartupProfile.Stage.PACKAGE_LOADED);
        } catch (Throwable failure) {
            log(
                    Log.ERROR,
                    "meowscope-startup",
                    "Early bootstrap failed: " + failure.getClass().getName());
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (retiring) return;
        try {
            if (coldStart) startPackageReady(param);
        } finally {
            lifecycle.onPackageReady(param);
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        lifecycle.onSystemServerStarting(param);
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        ProcessRuntime process;
        android.app.Application application;
        synchronized (this) {
            // Do not observe an endpoint between its publication and successful start/rollback.
            if (retiring || debugIdentity != null || testHooks.active()) return false;
            process = runtime;
            application = process == null
                    ? null
                    : process.resources.application() instanceof android.app.Application app ? app : null;
            if (process != null
                    && (application == null
                            || endpoint == null
                            || !process.finalLoaderMatches
                            || process.target.classLoader() != application.getClassLoader())) return false;
        }
        if (!io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost.prepareJavaReload()) return false;
        if (!DexKitNativeLoader.prepareJavaReload()) {
            io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost.cancelJavaReload();
            return false;
        }
        try {
            ProcessRuntime.ReloadPlan plan = process == null ? null : process.prepareReload(param);
            if (process != null && plan == null) return false;
            Object[] state = new Object[] {
                2,
                application,
                plan == null ? new Object[0] : plan.artifacts,
                plan == null ? new Object[0] : plan.states,
                lifecycle.snapshotHistory()
            };
            LspReloadState.validate(state, getClass().getClassLoader());
            param.setSavedInstanceState(state);
            synchronized (this) {
                if (runtime != process || retiring) return false;
                retiring = true;
                if (endpointRetry != null) {
                    if (endpointRetryTask != null) endpointRetryTask.cancel(false);
                    endpointRetryTask = null;
                    endpointRetry.shutdownNow();
                    endpointRetry = null;
                }
            }
            if (bootstrapHook != null) {
                bootstrapHook.unhook();
                bootstrapHook = null;
            }
            lifecycle.close();
            if (process != null) {
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
                if (!endpoint.retireForReload(application, 10000)
                        || !process.awaitQuiescent(
                                plan,
                                Math.max(
                                        0,
                                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                                                deadline - System.nanoTime()))))
                    throw new IllegalStateException("HOT_RELOAD_DRAIN_INCOMPLETE: restart target");
            }
            if (process != null) {
                Object[][] handoff = process.commitReload(plan);
                state[2] = handoff[0];
                state[3] = handoff[1];
                LspReloadState.validate(state, getClass().getClassLoader());
                param.setSavedInstanceState(state);
            }
            endpoint = null;
            runtime = null;
            startupProfiles = null;
            return true;
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Framework retirement failed", failure);
        } finally {
            if (!retiring) {
                if (process != null) process.cancelReload();
                DexKitNativeLoader.cancelJavaReload();
                io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost.cancelJavaReload();
            }
        }
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        processName = param.getProcessName();
        if (!(param.getSavedInstanceState() instanceof Object[] state)
                || state.length != 5
                || !Integer.valueOf(2).equals(state[0]))
            throw new IllegalStateException("Missing meowscope reload handoff");
        Object[] artifacts = (Object[]) state[2], states = (Object[]) state[3];
        lifecycle.restoreHistory((Object[]) state[4]);
        if (state[1] == null) {
            param.getOldHookHandles().forEach(HookHandle::unhook);
            return;
        }
        android.app.Application application = (android.app.Application) state[1];
        var info = application.getApplicationInfo();
        List<String> sources = new ArrayList<>();
        sources.add(info.sourceDir);
        if (info.splitSourceDirs != null) Collections.addAll(sources, info.splitSourceDirs);
        runtime = new ProcessRuntime(
                new ScriptTarget(application.getPackageName(), processName, application.getClassLoader(), sources),
                this,
                info.dataDir,
                lifecycle);
        runtime.resources.applicationReady(application);
        bootstrap = true; // Application.attach already happened; framework does not replay startup.
        initializeEndpoint(application, runtime, application.getClassLoader());
        try {
            runtime.restoreReload(artifacts, states, param);
            if (artifacts.length == 0) param.getOldHookHandles().forEach(HookHandle::unhook);
        } catch (Exception failure) {
            throw new IllegalStateException("Framework generation changed but script restoration failed", failure);
        }
    }

    private void startPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage() || param.getPackageName().equals("io.github.xiaotong6666.meowscope")) return;
        try {
            ProcessRuntime process = prepare(param, param.getClassLoader());
            if (process.target.classLoader() != param.getClassLoader()) {
                process.finalLoaderMatches = false;
                process.report("STARTUP_STAGE_REJECTED FINAL_LOADER_MISMATCH");
            } else process.startProfiles(startupProfiles(), StartupProfile.Stage.PACKAGE_READY);
        } catch (Throwable error) {
            log(
                    Log.ERROR,
                    "meowscope-control",
                    "Bootstrap failed: " + error.getClass().getName());
        }
        testHooks.onPackageReady(param, processName);
    }
}
