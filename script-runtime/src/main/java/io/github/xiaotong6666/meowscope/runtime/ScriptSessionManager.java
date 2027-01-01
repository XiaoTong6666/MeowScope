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

import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Consumer;

/** Commands use exact identities; no lock is held across onStart/onStop or admitted script callbacks. */
public final class ScriptSessionManager implements AutoCloseable {
    private static final class Slot {
        long highWater;
        ScriptSession current, pending;
    }

    public static final class DeployException extends Exception {
        public final ScriptSession session;

        DeployException(ScriptSession session, Throwable error) {
            super("Script deployment failed: " + session.sessionId(), error);
            this.session = session;
        }
    }

    private final Map<String, Slot> slots = new HashMap<>();
    private final Set<ScriptSession> retired = new HashSet<>();
    private final Set<ScriptSession> alive = new HashSet<>();
    private final ScriptTarget target;
    private final Consumer<String> logger;
    private final ScriptHookRegistry registry;
    private final ScriptSession.EntryFactory factory;
    private final LookupEngine lookup;
    private final ResourceBackend resourceBackend;
    private boolean closed;

    public ScriptSessionManager(ScriptTarget target, Consumer<String> logger, HookBackend backend) {
        this(target, logger, backend, ScriptSession.DEX, LookupEngine.UNAVAILABLE, ResourceBackend.UNAVAILABLE);
    }

    public ScriptSessionManager(
            ScriptTarget target, Consumer<String> logger, HookBackend backend, LookupEngine lookup) {
        this(target, logger, backend, ScriptSession.DEX, lookup, ResourceBackend.UNAVAILABLE);
    }

    public ScriptSessionManager(
            ScriptTarget target,
            Consumer<String> logger,
            HookBackend backend,
            LookupEngine lookup,
            ResourceBackend resources) {
        this(target, logger, backend, ScriptSession.DEX, lookup, resources);
    }

    ScriptSessionManager(
            ScriptTarget target, Consumer<String> logger, HookBackend backend, ScriptSession.EntryFactory factory) {
        this(target, logger, backend, factory, LookupEngine.UNAVAILABLE, ResourceBackend.UNAVAILABLE);
    }

    ScriptSessionManager(
            ScriptTarget target,
            Consumer<String> logger,
            HookBackend backend,
            ScriptSession.EntryFactory factory,
            LookupEngine lookup) {
        this(target, logger, backend, factory, lookup, ResourceBackend.UNAVAILABLE);
    }

    public ScriptSessionManager(
            ScriptTarget target,
            Consumer<String> logger,
            HookBackend backend,
            ScriptSession.EntryFactory factory,
            LookupEngine lookup,
            ResourceBackend resourceBackend) {
        this.resourceBackend = Objects.requireNonNull(resourceBackend);
        this.target = target;
        this.logger = logger;
        registry = new ScriptHookRegistry(backend);
        this.factory = factory;
        this.lookup = Objects.requireNonNull(lookup);
    }

    public ScriptSession deploy(String id, long generation, int sdk, DexsBundleReader.Bundle bundle)
            throws DeployException {
        return deploy(id, generation, sdk, bundle, ignored -> {});
    }

    /** Trusted bootstrap admission callback can cancel a revoked startup before user entry runs. */
    public ScriptSession deploy(
            String id, long generation, int sdk, DexsBundleReader.Bundle bundle, Consumer<ScriptSession> admitted)
            throws DeployException {
        return deploy(id, generation, sdk, bundle, admitted, ignored -> {});
    }

    public ScriptSession deploy(
            String id,
            long generation,
            int sdk,
            DexsBundleReader.Bundle bundle,
            Consumer<ScriptSession> admitted,
            Consumer<ScriptSession> initialized)
            throws DeployException {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            if (!"onStart".equals(bundle.meta().method))
                throw new IllegalArgumentException("Unsupported script method");
            return deployCode(
                    id,
                    generation,
                    sdk,
                    bundle.meta().entryPoint,
                    bundle.buffers(),
                    bundle.nativeLibraries(),
                    admitted,
                    initialized);
        }
    }

    ScriptSession deployCode(String id, long generation, int sdk, String entry, ByteBuffer[] dexes)
            throws DeployException {
        return deployCode(id, generation, sdk, entry, dexes, List.of(), ignored -> {}, ignored -> {});
    }

    private ScriptSession deployCode(
            String id,
            long generation,
            int sdk,
            String entry,
            ByteBuffer[] dexes,
            List<io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile> libraries,
            Consumer<ScriptSession> admitted,
            Consumer<ScriptSession> initialized)
            throws DeployException {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            ScriptSession.validate(id, generation, sdk);
            ScriptSession session;
            Slot slot;
            java.util.concurrent.atomic.AtomicReference<ScriptSession> previous =
                    new java.util.concurrent.atomic.AtomicReference<>();
            synchronized (slots) {
                if (closed) throw new IllegalStateException("Session manager is closed");
                if (!slots.containsKey(id) && slots.size() >= 64)
                    throw new IllegalStateException("Script ID limit exceeded");
                slot = slots.computeIfAbsent(id, ignored -> new Slot());
                if (slot.pending != null || alive.size() >= 128)
                    throw new IllegalStateException("Deployment busy / retiring session limit");
                if (generation <= slot.highWater) throw new IllegalStateException("Stale generation");
                slot.highWater = generation;
                session = new ScriptSession(
                        id,
                        generation,
                        sdk,
                        target,
                        logger,
                        registry,
                        factory,
                        this::terminated,
                        next -> {
                            synchronized (slots) {
                                if (slot.pending != next)
                                    throw new IllegalStateException("Lost deployment reservation");
                                ScriptSession old = slot.current;
                                slot.current = next;
                                slot.pending = null;
                                previous.set(old);
                                if (old != null && alive.contains(old)) retired.add(old);
                            }
                        },
                        lookup,
                        resourceBackend);
                slot.pending = session;
                alive.add(session);
            }
            try {
                admitted.accept(session);
                session.start(entry, dexes, libraries, initialized);
                return session;
            } catch (Throwable error) {
                handleDeploymentFailure(session, error);
                throw new DeployException(session, error);
            } finally {
                ScriptSession old = previous.getAndSet(null);
                if (old != null) old.stop();
            }
        }
    }

    /** Recovery is bound to captured owners, never to whichever generation is current when it executes. */
    void handleDeploymentFailure(ScriptSession session, Throwable error) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            java.util.Set<ScriptSession> quarantine = java.util.Collections.emptySet();
            synchronized (slots) {
                Slot slot = slots.get(session.scriptId());
                if (slot.pending == session) slot.pending = null;
                if (alive.contains(session)) retired.add(session);
                if (error instanceof ScriptHookRegistry.PublicationFailure
                        && !((ScriptHookRegistry.PublicationFailure) error).restored)
                    quarantine = ((ScriptHookRegistry.PublicationFailure) error).affectedOwners;
            }
            session.stop();
            for (ScriptSession affected : quarantine) affected.failAndStop(error);
        }
    }

    private void terminated(ScriptSession session) {
        synchronized (slots) {
            retired.remove(session);
            alive.remove(session);
            Slot slot = slots.get(session.scriptId());
            if (slot.current == session) slot.current = null;
            if (slot.pending == session) slot.pending = null;
        }
    }

    /** Permanently closes deployment admission, then revokes every admitted session without holding slots. */
    @Override
    public void close() {
        synchronized (slots) {
            closed = true;
        }
        stopAll();
    }

    /** Snapshot under the manager monitor, revoke outside it; includes pending onStart calls. */
    public void stopAll() {
        List<ScriptSession> snapshot;
        synchronized (slots) {
            snapshot = new ArrayList<>(alive);
        }
        for (ScriptSession session : snapshot) session.stop();
    }

    public void stopThrough(String id, long generation) {
        List<ScriptSession> snapshot = new ArrayList<>();
        synchronized (slots) {
            for (ScriptSession session : alive)
                if (session.scriptId().equals(id) && session.generation() <= generation) snapshot.add(session);
        }
        for (ScriptSession session : snapshot) session.stop();
    }

    public ScriptSession pending(String id) {
        synchronized (slots) {
            Slot slot = slots.get(id);
            return slot == null ? null : slot.pending;
        }
    }

    public ScriptSession current(String id) {
        synchronized (slots) {
            Slot slot = slots.get(id);
            return slot == null ? null : slot.current;
        }
    }

    private ScriptSession expected(String id, String sessionId, long generation) {
        synchronized (slots) {
            Slot slot = slots.get(id);
            for (ScriptSession session :
                    slot == null ? new ScriptSession[0] : new ScriptSession[] {slot.current, slot.pending})
                if (session != null && session.sessionId().equals(sessionId) && session.generation() == generation)
                    return session;
            throw new IllegalStateException("Stale session identity");
        }
    }

    public ScriptSession stop(String id, String sessionId, long generation) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            ScriptSession session = expected(id, sessionId, generation);
            session.stop();
            return session;
        }
    }

    public void unhook(String id, String sessionId, long generation, String hookId) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            expected(id, sessionId, generation).unhook(hookId);
        }
    }

    public int retiringCount() {
        synchronized (slots) {
            return retired.size();
        }
    }

    public List<ScriptSession> liveSessions() {
        synchronized (slots) {
            return List.copyOf(alive);
        }
    }

    /** Older generations still owned by the runtime; ACTIVE says nothing about their cleanup. */
    public int retiringCount(String scriptId, long beforeGeneration) {
        synchronized (slots) {
            int count = 0;
            for (ScriptSession session : retired)
                if (session.scriptId().equals(scriptId) && session.generation() < beforeGeneration) count++;
            return count;
        }
    }
}
