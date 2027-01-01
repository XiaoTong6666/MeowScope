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

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;
import io.github.xiaotong6666.meowscope.bundle.*;
import io.github.xiaotong6666.meowscope.lookup.*;
import io.github.xiaotong6666.meowscope.protocol.*;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.*;

/** Owned by the injected process, before an Android Context or controller connection exists. */
final class ProcessRuntime implements AutoCloseable {
    final String instance = UUID.randomUUID().toString();
    final ScriptTarget target;
    final ScriptSessionManager manager;
    final LogBuffer log = new LogBuffer(256);
    final Map<String, ScriptSession> sessions = new LinkedHashMap<>();
    private final Map<String, Bundle> artifacts = new HashMap<>();
    final ProcessResources resources;
    private final XposedModule module;
    private final LspLifecycleDispatcher lifecycle;
    private final ActivationRegistry<ScriptSession> activations = new ActivationRegistry<>();
    private final SharedPreferences profiles;
    private final Map<String, StartupAttempt> startup = new LinkedHashMap<>();
    private final Map<String, Long> revokedGenerations = new HashMap<>();
    private volatile boolean closed;
    private final Object admission = new Object();
    private boolean reloading;
    private boolean handoffCommitted, controllerRevoked;
    private final Set<String> stoppedSessions = new HashSet<>();
    private int activationsInFlight;
    volatile boolean finalLoaderMatches = true;
    private final ExecutorService configWorker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "meowscope-startup-config");
        thread.setDaemon(true);
        thread.setContextClassLoader(ProcessRuntime.class.getClassLoader());
        return thread;
    });
    private final java.util.concurrent.atomic.AtomicBoolean configQueued =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
        if (StartupProfile.KEY.equals(key) && !closed && configQueued.compareAndSet(false, true)) {
            try {
                configWorker.execute(() -> {
                    configQueued.set(false);
                    try {
                        reconcile();
                    } catch (Throwable failure) {
                        report("CONFIG_FAILED " + failure.getClass().getName());
                    }
                });
            } catch (RejectedExecutionException stopped) {
                configQueued.set(false);
            }
        }
    };

    private final class StartupAttempt {
        final StartupProfile profile;
        private boolean revoked;
        private ScriptSession admitted;

        StartupAttempt(StartupProfile profile) {
            this.profile = profile;
        }

        void admit(ScriptSession session) {
            session.startupSource(profile.stage.name(), profile.revision);
            boolean cancel;
            synchronized (this) {
                admitted = session;
                cancel = revoked || closed;
            }
            if (!present(profile, true)) {
                synchronized (this) {
                    revoked = true;
                }
                cancel = true;
            }
            if (cancel) session.stop();
        }

        void revoke() {
            ScriptSession pending;
            synchronized (this) {
                revoked = true;
                pending = admitted;
            }
            if (pending != null) pending.stop();
            manager.stopThrough(profile.scriptId, profile.generation);
        }

        void restore(ScriptSession session) {
            session.startupSource(profile.stage.name(), profile.revision);
            session.frameworkReloadSource();
            boolean cancel;
            synchronized (this) {
                admitted = session;
                cancel = revoked || closed;
            }
            if (cancel || !present(profile, false)) session.stop();
        }
    }

    ProcessRuntime(ScriptTarget target, XposedModule module, String dataDirectory, LspLifecycleDispatcher lifecycle) {
        this.target = target;
        this.module = module;
        this.lifecycle = lifecycle;
        resources = new ProcessResources(module.getModuleApplicationInfo().nativeLibraryDir);
        manager = new ScriptSessionManager(
                target,
                this::report,
                new LspBackend(module),
                new LspPayloadLoader(dataDirectory, module.getModuleApplicationInfo().nativeLibraryDir),
                new DexKitLookupEngine(new DexKitNativeLoader(module.getModuleApplicationInfo().nativeLibraryDir)),
                resources);
        profiles = module.getRemotePreferences(StartupProfile.GROUP);
        profiles.registerOnSharedPreferenceChangeListener(listener);
    }

    void report(String line) {
        String bounded = line.substring(0, Math.min(line.length(), 4096));
        log.add(bounded);
        module.log(android.util.Log.INFO, "meowscope-script", bounded);
    }

    private boolean present(StartupProfile expected, boolean exact) {
        for (StartupProfile current : StartupProfile.decode(profiles.getString(StartupProfile.KEY, "")))
            if (current.key().equals(expected.key())
                    && (!exact
                            || current.revision == expected.revision
                                    && current.generation == expected.generation
                                    && current.artifactIdentity().equals(expected.artifactIdentity())
                                    && current.stage == expected.stage)) return true;
        return false;
    }

    private void reconcile() {
        List<StartupAttempt> attempts;
        synchronized (startup) {
            attempts = new ArrayList<>(startup.values());
        }
        for (StartupAttempt attempt : attempts)
            if (!present(attempt.profile, false)) {
                attempt.revoke();
                report("STARTUP_DISABLED " + attempt.profile.scriptId);
                synchronized (startup) {
                    startup.remove(attempt.profile.key(), attempt);
                }
            }
    }

    void startProfiles(List<StartupProfile> snapshot, StartupProfile.Stage stage) {
        for (StartupProfile p : snapshot) {
            if (!p.matches(target.packageName(), target.processName())
                    || p.stage != stage
                    || p.userId != android.os.Process.myUid() / 100000) continue;
            StartupAttempt attempt;
            synchronized (startup) {
                attempt = startup.get(p.key());
                if (attempt != null) continue;
                attempt = new StartupAttempt(p);
                startup.put(p.key(), attempt);
            }
            try {
                if (!present(p, true)) {
                    report("STARTUP_REVOKED " + p.scriptId);
                    continue;
                }
                var activation = activate(p.scriptId, p.generation, 1, p.file, p.sha256, p.size, attempt::admit);
                if (!activation.complete() || activation.failure() != null || activation.value() == null)
                    throw new IllegalStateException("Startup activation did not complete successfully");
                ScriptSession session = activation.value();
                report("STARTUP_" + session.state() + " stage=" + stage + " script=" + p.scriptId + " generation="
                        + p.generation + " session=" + session.sessionId());
            } catch (Throwable failure) {
                report("STARTUP_FAILED stage=" + stage + " script=" + p.scriptId + " type="
                        + failure.getClass().getName());
            }
        }
    }

    ActivationRegistry.Activation<ScriptSession> activate(
            String id,
            long generation,
            int sdk,
            String file,
            String digest,
            int size,
            java.util.function.Consumer<ScriptSession> admitted)
            throws Exception {
        return activate(id, generation, sdk, file, digest, size, admitted, ignored -> {}, true);
    }

    private ActivationRegistry.Activation<ScriptSession> activate(
            String id,
            long generation,
            int sdk,
            String file,
            String digest,
            int size,
            java.util.function.Consumer<ScriptSession> admitted,
            java.util.function.Consumer<ScriptSession> initialized,
            boolean replayLifecycle)
            throws Exception {
        synchronized (admission) {
            if (closed || reloading) throw new IllegalStateException("Runtime is retiring");
            activationsInFlight++;
        }
        try {
            if (sdk != 1
                    || digest == null
                    || !digest.matches("[a-f0-9]{64}")
                    || !ArtifactFile.matches(file, digest)
                    || size < 1
                    || size > ControlProtocol.MAX_UPLOAD)
                throw new IllegalArgumentException("Invalid activation artifact");
            ActivationRegistry.Activation<ScriptSession> result =
                    activations.activate(id, generation, digest + ":" + size + ":" + sdk, () -> {
                        DexsBundleReader.Bundle bundle;
                        try (InputStream in =
                                new ParcelFileDescriptor.AutoCloseInputStream(module.openRemoteFile(file))) {
                            bundle = ArtifactVerifier.read(in, size, digest);
                        }
                        try {
                            ScriptSession session = manager.deploy(
                                    id,
                                    generation,
                                    sdk,
                                    bundle,
                                    next -> {
                                        Bundle artifact = new Bundle();
                                        artifact.putString("scriptId", id);
                                        artifact.putLong("generation", generation);
                                        artifact.putString("file", file);
                                        artifact.putString("sha256", digest);
                                        artifact.putInt("size", size);
                                        synchronized (sessions) {
                                            artifacts.put(next.sessionId(), artifact);
                                        }
                                        boolean canceled;
                                        synchronized (revokedGenerations) {
                                            canceled = generation <= revokedGenerations.getOrDefault(id, 0L);
                                        }
                                        if (canceled) next.stop();
                                        admitted.accept(next);
                                    },
                                    next -> {
                                        if (replayLifecycle) {
                                            lifecycle.attach(next);
                                            initialized.accept(next);
                                        } else {
                                            initialized.accept(next);
                                            lifecycle.attach(next, false);
                                        }
                                    });
                            remember(session);
                            return session;
                        } catch (ScriptSessionManager.DeployException failure) {
                            remember(failure.session);
                            throw failure;
                        }
                    });
            return result;
        } finally {
            synchronized (admission) {
                activationsInFlight--;
            }
        }
    }

    static final class ReloadPlan {
        final List<ScriptSession> sessions;
        final Object[] artifacts;
        final Object[] states;

        ReloadPlan(List<ScriptSession> sessions) {
            this.sessions = sessions;
            artifacts = new Object[sessions.size()];
            states = new Object[sessions.size()];
        }
    }

    ReloadPlan prepareReload(XposedModuleInterface.HotReloadingParam param) throws Throwable {
        synchronized (admission) {
            if (closed || reloading || activationsInFlight != 0) return null;
            reloading = true;
        }
        boolean approved = false;
        try {
            ReloadPlan plan = new ReloadPlan(manager.liveSessions());
            for (int i = 0; i < plan.sessions.size(); i++) {
                ScriptSession session = plan.sessions.get(i);
                if (session.state() != ScriptSession.State.ACTIVE || !session.hasLspLifecycle()) return null;
                synchronized (sessions) {
                    Bundle artifact = artifacts.get(session.sessionId());
                    if (artifact == null) return null;
                    plan.artifacts[i] = new Bundle(artifact);
                }
                synchronized (startup) {
                    for (StartupAttempt attempt : startup.values())
                        if (attempt.profile.scriptId.equals(session.scriptId())
                                && attempt.profile.generation == session.generation())
                            ((Bundle) plan.artifacts[i])
                                    .putString("startupProfile", StartupProfile.encode(List.of(attempt.profile)));
                }
            }
            for (int i = 0; i < plan.sessions.size(); i++) {
                final int index = i;
                XposedModuleInterface.HotReloadingParam forwarded = new XposedModuleInterface.HotReloadingParam() {
                    public Bundle getExtras() {
                        return param.getExtras();
                    }

                    public void setSavedInstanceState(Object state) {
                        LspReloadState.validate(state, ProcessRuntime.class.getClassLoader());
                        plan.states[index] = state;
                    }
                };
                if (!plan.sessions
                        .get(i)
                        .dispatchLspLifecycle(listener -> listener.onHotReloading(forwarded), false, false))
                    return null;
            }
            // Recheck mutable containers after every callback has returned.
            LspReloadState.validate(plan.states, ProcessRuntime.class.getClassLoader());
            approved = true;
            return plan;
        } finally {
            if (!approved)
                synchronized (admission) {
                    reloading = false;
                }
        }
    }

    void cancelReload() {
        synchronized (admission) {
            if (!closed) reloading = false;
        }
    }

    /** Serialize acknowledged stop intents with the final handoff, after command workers have exited. */
    Object[][] commitReload(ReloadPlan plan) {
        synchronized (admission) {
            handoffCommitted = true;
            List<Object> keptArtifacts = new ArrayList<>(), keptStates = new ArrayList<>();
            for (int i = 0; i < plan.sessions.size(); i++) {
                ScriptSession session = plan.sessions.get(i);
                if (controllerRevoked || stoppedSessions.contains(session.sessionId())) continue;
                synchronized (revokedGenerations) {
                    if (session.generation() <= revokedGenerations.getOrDefault(session.scriptId(), 0L)) continue;
                }
                keptArtifacts.add(plan.artifacts[i]);
                keptStates.add(plan.states[i]);
            }
            return new Object[][] {keptArtifacts.toArray(), keptStates.toArray()};
        }
    }

    ScriptSession stop(String id, String sessionId, long generation) {
        synchronized (admission) {
            if (handoffCommitted) throw new IllegalStateException("Framework generation already handed off");
            ScriptSession session = find(id, generation);
            if (session == null || !session.sessionId().equals(sessionId))
                throw new IllegalStateException("Stale session identity");
            // History and live sessions are bounded. Prune while holding admission, never from remember()
            // under the sessions monitor: that would invert stop's admission -> sessions lock order.
            Set<String> retained;
            synchronized (sessions) {
                retained = new HashSet<>(sessions.keySet());
            }
            for (ScriptSession live : manager.liveSessions()) retained.add(live.sessionId());
            stoppedSessions.retainAll(retained);
            stoppedSessions.add(sessionId);
        }
        return manager.stop(id, sessionId, generation);
    }

    void revokeController() {
        synchronized (admission) {
            if (handoffCommitted) throw new IllegalStateException("Framework generation already handed off");
            controllerRevoked = true;
        }
    }

    void restoreReload(Object[] artifacts, Object[] states, XposedModuleInterface.HotReloadedParam param)
            throws Exception {
        if (artifacts.length != states.length || artifacts.length > 128)
            throw new IllegalArgumentException("Invalid reload manifest");
        for (int i = 0; i < artifacts.length; i++) {
            Bundle artifact = (Bundle) artifacts[i];
            Object state = states[i];
            StartupAttempt startupAttempt = null;
            if (artifact.containsKey("startupProfile")) {
                List<StartupProfile> profiles = StartupProfile.decode(artifact.getString("startupProfile"));
                if (profiles.size() != 1) throw new IllegalArgumentException("Invalid reload startup provenance");
                StartupProfile profile = profiles.get(0);
                if (!present(profile, false)) {
                    report("HOT_RELOAD_STARTUP_REVOKED " + profile.scriptId);
                    continue;
                }
                startupAttempt = new StartupAttempt(profile);
                synchronized (startup) {
                    startup.put(profile.key(), startupAttempt);
                }
            }
            StartupAttempt restoredStartup = startupAttempt;
            XposedModuleInterface.HotReloadedParam forwarded = new XposedModuleInterface.HotReloadedParam() {
                public boolean isSystemServer() {
                    return param.isSystemServer();
                }

                public String getProcessName() {
                    return param.getProcessName();
                }

                public Bundle getExtras() {
                    return param.getExtras();
                }

                public Object getSavedInstanceState() {
                    return state;
                }

                public List<io.github.libxposed.api.XposedInterface.HookHandle> getOldHookHandles() {
                    return param.getOldHookHandles();
                }
            };
            var activation = activate(
                    artifact.getString("scriptId"),
                    artifact.getLong("generation"),
                    1,
                    artifact.getString("file"),
                    artifact.getString("sha256"),
                    artifact.getInt("size"),
                    next -> {
                        if (restoredStartup == null) next.frameworkReloadSource();
                        else restoredStartup.restore(next);
                    },
                    session -> {
                        try {
                            session.dispatchLspLifecycle(
                                    listener -> {
                                        listener.onHotReloaded(forwarded);
                                        return null;
                                    },
                                    null,
                                    false);
                        } catch (RuntimeException | Error failure) {
                            throw failure;
                        } catch (Throwable failure) {
                            throw new IllegalStateException("Reload callback failed", failure);
                        }
                    },
                    false);
            if (!activation.complete()
                    || activation.failure() != null
                    || activation.value() == null
                    || activation.value().state() != ScriptSession.State.ACTIVE)
                throw new IllegalStateException("Script restore failed after framework reload");
        }
    }

    boolean awaitQuiescent(ReloadPlan plan, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for (ScriptSession session : plan.sessions)
            if (!session.awaitQuiescent(remainingMillis(deadline)) || session.state() != ScriptSession.State.STOPPED)
                return false;
        return configWorker.awaitTermination(remainingMillis(deadline), TimeUnit.MILLISECONDS)
                && resources.awaitTermination(remainingMillis(deadline));
    }

    private static long remainingMillis(long deadline) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    long highWater(String id) {
        ActivationRegistry.Activation<ScriptSession> activation = activations.latest(id);
        return activation == null ? 0 : activation.generation;
    }

    void disableThrough(String id, long generation) {
        // Only existing activation IDs can acquire a cancellation fence; the process-wide 64-ID bound remains.
        if (generation > highWater(id)) throw new IllegalArgumentException("Unobserved activation generation");
        synchronized (admission) {
            if (handoffCommitted) throw new IllegalStateException("Framework generation already handed off");
            if (generation > 0)
                synchronized (revokedGenerations) {
                    revokedGenerations.merge(id, generation, Math::max);
                }
        }
        manager.stopThrough(id, generation);
    }

    ScriptSession find(String id, long generation) {
        ScriptSession pending = manager.pending(id);
        if (pending != null && pending.generation() == generation) return pending;
        synchronized (sessions) {
            for (ScriptSession item : sessions.values())
                if (item.scriptId().equals(id) && item.generation() == generation) return item;
        }
        return null;
    }

    void remember(ScriptSession session) {
        synchronized (sessions) {
            if (sessions.size() >= 128) {
                Iterator<ScriptSession> it = sessions.values().iterator();
                while (it.hasNext())
                    if (it.next().isTerminated()) {
                        it.remove();
                        break;
                    }
                if (sessions.size() >= 128 && !sessions.containsKey(session.sessionId()))
                    throw new IllegalStateException("Session history full");
            }
            sessions.put(session.sessionId(), session);
            Set<String> retained = new HashSet<>(sessions.keySet());
            for (ScriptSession live : manager.liveSessions()) retained.add(live.sessionId());
            artifacts.keySet().retainAll(retained);
        }
    }

    @Override
    public void close() {
        closed = true;
        activations.close();
        profiles.unregisterOnSharedPreferenceChangeListener(listener);
        configWorker.shutdownNow();
        manager.close();
        resources.close();
    }
}
