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

import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.Executable;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/** Admission and resource lifetime are independent of the framework's Hook-chain snapshot lifetime. */
public final class ScriptSession implements ScriptContext {
    public enum State {
        CREATED,
        LOADING,
        ACTIVE,
        STOPPING,
        STOPPED,
        FAILED
    }

    public interface EntryFactory {
        LoadedEntry load(String entry, ByteBuffer[] dexes) throws Exception;

        default LoadedEntry load(
                String entry,
                ByteBuffer[] dexes,
                List<io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile> libraries)
                throws Exception {
            if (!libraries.isEmpty()) throw new UnsupportedOperationException("Native payload loader unavailable");
            return load(entry, dexes);
        }
    }

    public static final class LoadedEntry {
        final DynamicScript script;
        final ClassLoader loader;

        public LoadedEntry(DynamicScript script, ClassLoader loader) {
            this.script = script;
            this.loader = loader;
        }
    }

    static final EntryFactory DEX = (entry, dexes) -> {
        ClassLoader loader = new ScriptClassLoaderFactory().create(dexes);
        return new LoadedEntry(new ScriptEntryLoader().load(loader, entry), loader);
    };
    private final Object gate = new Object();
    private final ReentrantLock control = new ReentrantLock();
    private final ThreadLocal<Integer> depth = ThreadLocal.withInitial(() -> 0);
    private final ThreadLocal<Boolean> lifecycleReplay = ThreadLocal.withInitial(() -> false);
    private final String sessionId = UUID.randomUUID().toString();
    private final String scriptId;
    private final long generation;
    private final ScriptTarget target;
    private final Consumer<String> logger;
    private final ScriptHookRegistry registry;
    private final EntryFactory factory;
    private final LookupEngine lookup;
    private final ResourceBackend resourceBackend;
    private final List<ReadySubscription> readiness = new ArrayList<>();
    private SessionObservations observations;
    private final java.util.concurrent.atomic.AtomicLong observationWindowSequence =
            new java.util.concurrent.atomic.AtomicLong();

    long nextObservationWindow() {
        return observationWindowSequence.incrementAndGet();
    }

    private String activationSource = "LIVE";
    private long profileRevision;

    /** Bootstrap provenance, assigned before onStart; never changed by controller reconnection. */
    public void startupSource(String source, long revision) {
        synchronized (gate) {
            if (state != State.CREATED
                    || revision < 1
                    || !(source.equals("PACKAGE_LOADED") || source.equals("PACKAGE_READY")))
                throw new IllegalStateException("Invalid startup provenance");
            activationSource = source;
            profileRevision = revision;
        }
    }

    public String activationSource() {
        synchronized (gate) {
            return activationSource;
        }
    }

    public void frameworkReloadSource() {
        synchronized (gate) {
            if (state != State.CREATED) throw new IllegalStateException("Session already started");
            activationSource = "HOT_RELOAD";
        }
    }

    public long profileRevision() {
        synchronized (gate) {
            return profileRevision;
        }
    }

    private final Consumer<ScriptSession> terminated;
    private final Consumer<ScriptSession> activated;
    private final LinkedHashMap<String, ScriptHookRegistry.Spec> specs = new LinkedHashMap<>();
    // Old framework snapshots/tokens may still own replaced specs. Do not retain an unbounded revision history.
    private final Set<ScriptHookRegistry.Spec> revisions = Collections.newSetFromMap(new WeakHashMap<>());
    private final List<AutoCloseable> resources = new ArrayList<>();
    private final Set<AutoCloseable> resourceSet = Collections.newSetFromMap(new IdentityHashMap<>());
    private State state = State.CREATED;
    private int inFlight;
    private boolean detached, cleanupStarted, complete;
    private Throwable failure;
    private String failureType, failurePhase;
    private long failureCount;
    private DynamicScript script;
    private ClassLoader loader;
    private ThreadPoolExecutor executor;
    private ThreadPoolExecutor drainingExecutor;
    private Thread cleanupThread;

    public ScriptSession(
            String scriptId, long generation, int sdkVersion, ScriptTarget target, Consumer<String> logger) {
        this(
                scriptId,
                generation,
                sdkVersion,
                target,
                logger,
                new ScriptHookRegistry(HookBackend.UNAVAILABLE),
                DEX,
                ignored -> {},
                ignored -> {},
                LookupEngine.UNAVAILABLE);
    }

    ScriptSession(
            String scriptId,
            long generation,
            int sdkVersion,
            ScriptTarget target,
            Consumer<String> logger,
            ScriptHookRegistry registry,
            EntryFactory factory,
            Consumer<ScriptSession> terminated,
            Consumer<ScriptSession> activated,
            LookupEngine lookup) {
        this(
                scriptId,
                generation,
                sdkVersion,
                target,
                logger,
                registry,
                factory,
                terminated,
                activated,
                lookup,
                ResourceBackend.UNAVAILABLE);
    }

    ScriptSession(
            String scriptId,
            long generation,
            int sdkVersion,
            ScriptTarget target,
            Consumer<String> logger,
            ScriptHookRegistry registry,
            EntryFactory factory,
            Consumer<ScriptSession> terminated,
            Consumer<ScriptSession> activated,
            LookupEngine lookup,
            ResourceBackend resourceBackend) {
        validate(scriptId, generation, sdkVersion);
        this.resourceBackend = Objects.requireNonNull(resourceBackend);
        this.scriptId = scriptId;
        this.generation = generation;
        this.target = Objects.requireNonNull(target);
        this.logger = Objects.requireNonNull(logger);
        this.registry = registry;
        this.factory = factory;
        this.terminated = terminated;
        this.activated = activated;
        this.lookup = Objects.requireNonNull(lookup);
    }

    static void validate(String id, long generation, int sdk) {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}") || generation < 1 || sdk != SDK_VERSION)
            throw new IllegalArgumentException("Invalid script ID/generation/SDK version");
    }

    private void mutable() {
        synchronized (gate) {
            if (state != State.LOADING && state != State.ACTIVE)
                throw new IllegalStateException("Session does not accept work: " + state);
        }
    }

    public void start(String entryClass, ByteBuffer[] dexes) throws Exception {
        start(entryClass, dexes, List.of());
    }

    void start(
            String entryClass,
            ByteBuffer[] dexes,
            List<io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile> libraries)
            throws Exception {
        start(entryClass, dexes, libraries, ignored -> {});
    }

    void start(
            String entryClass,
            ByteBuffer[] dexes,
            List<io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile> libraries,
            Consumer<ScriptSession> initialized)
            throws Exception {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            synchronized (gate) {
                if (state != State.CREATED) throw new IllegalStateException("Session already started");
                depth.set(depth.get() + 1);
                state = State.LOADING;
                inFlight++;
            }
            try {
                LoadedEntry entry = factory.load(entryClass, dexes, libraries);
                synchronized (gate) {
                    script = entry.script;
                    loader = entry.loader;
                    mutable();
                }
                RuntimeScope.user(() -> {
                    entry.script.onStart(this);
                    return null;
                });
                initialized.accept(this);
                control.lock();
                try {
                    mutable();
                    registry.publish(this, specs.values());
                    activated.accept(this);
                    synchronized (gate) {
                        state = State.ACTIVE;
                    }
                } finally {
                    control.unlock();
                }
                List<ReadySubscription> ready;
                synchronized (gate) {
                    ready = new ArrayList<>(readiness);
                }
                for (ReadySubscription subscription : ready) subscription.dispatch();
                try {
                    log("ACTIVE");
                } catch (Throwable loggingError) {
                    recordFailure(loggingError, "log", true);
                }
            } catch (Throwable error) {
                recordFailure(error, "start", true);
                stop();
                if (error instanceof Exception) throw (Exception) error;
                throw (Error) error;
            } finally {
                leave();
            }
        }
    }

    HookCallback guard(String key, ScriptHookRegistry.Spec spec) {
        return chain -> {
            if (RuntimeScope.suppressed(key)) return chain.proceed();
            try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                if (!enter(false)) return RuntimeScope.user(chain::proceed);
                try (RuntimeScope.Frame frame = RuntimeScope.callback(key)) {
                    ScopedHookChain scoped = new ScopedHookChain(chain);
                    try {
                        HookCallback callback = spec.callback;
                        Object result = RuntimeScope.user(() -> callback.intercept(scoped));
                        return HookResults.validate(chain.executable(), result);
                    } catch (Throwable error) {
                        // Observers preserve the original business exception; recorder failures are counted separately.
                        if (spec.observation) throw error;
                        // Keep PASSTHROUGH behavior. Status retains only safe, bounded scalar diagnostics.
                        long count = recordFailure(error, "callback", false);
                        if ((count & (count - 1)) == 0)
                            try {
                                log("ERROR phase=callback type="
                                        + error.getClass().getName() + " count=" + count);
                            } catch (Throwable ignoredLog) {
                                // Diagnostics must not replace the business exception.
                            }
                        throw error;
                    } finally {
                        scoped.finish();
                    }
                } finally {
                    leave();
                }
            }
        };
    }

    private boolean enter(boolean allowLoading) {
        synchronized (gate) {
            if (state != State.ACTIVE && !(allowLoading && state == State.LOADING)) return false;
            depth.set(depth.get() + 1);
            inFlight++;
            return true;
        }
    }

    /** Optional official lifecycle callbacks share the session's stop/drain lease. */
    public boolean hasLspLifecycle() {
        synchronized (gate) {
            return script instanceof io.github.libxposed.api.XposedModuleInterface;
        }
    }

    public <T> T dispatchLspLifecycle(
            java.util.function.Function<io.github.libxposed.api.XposedModuleInterface, T> callback,
            T unavailable,
            boolean replay)
            throws Throwable {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            if (!enter(true)) return unavailable;
            boolean previous = lifecycleReplay.get();
            try {
                if (!(script instanceof io.github.libxposed.api.XposedModuleInterface listener)) return unavailable;
                lifecycleReplay.set(replay);
                return RuntimeScope.user(() -> callback.apply(listener));
            } catch (Throwable failure) {
                recordFailure(failure, "lsp-lifecycle", false);
                throw failure;
            } finally {
                lifecycleReplay.set(previous);
                leave();
            }
        }
    }

    @Override
    public boolean lspLifecycleReplay() {
        return lifecycleReplay.get();
    }

    private void leave() {
        depth.set(depth.get() - 1);
        synchronized (gate) {
            inFlight--;
            maybeCleanup();
        }
    }

    @Override
    public ScriptHook hook(Executable executable, String id, HookCallback callback) {
        return registerHook(executable, id, callback, false);
    }

    ScriptHook observeHook(Executable executable, String id, HookCallback callback) {
        return registerHook(executable, id, callback, true);
    }

    String observationRejectionReason(Executable executable) {
        String policy = HookTargetPolicy.observationRejectionReason(executable, target.classLoader());
        return policy == null ? registry.observationRejectionReason(executable) : policy;
    }

    private ScriptHook registerHook(Executable executable, String id, HookCallback callback, boolean observe) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            Objects.requireNonNull(executable);
            if (observe) {
                String rejection = observationRejectionReason(executable);
                if (rejection != null) throw new IllegalArgumentException(rejection);
            } else validateHookTarget(executable);
            Objects.requireNonNull(callback);
            validate(id, 1, SDK_VERSION);
            control.lock();
            try {
                mutable();
                ScriptHookRegistry.Spec prior = specs.get(id);
                if (prior != null && !prior.executable.equals(executable))
                    throw new IllegalArgumentException("Hook ID changed executable");
                if (prior == null && specs.size() >= 128) throw new IllegalStateException("Hook limit exceeded");
                ScriptHookRegistry.Spec spec = new ScriptHookRegistry.Spec(id, executable, callback, observe);
                revisions.add(spec);
                if (state() == State.ACTIVE) registry.install(this, spec);
                specs.put(id, spec);
                return new ScriptHook() {
                    public String id() {
                        return id;
                    }

                    public boolean isActive() {
                        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
                            control.lock();
                            try {
                                return state() == State.ACTIVE
                                        && specs.get(id) == spec
                                        && registry.isCurrent(ScriptSession.this, spec);
                            } finally {
                                control.unlock();
                            }
                        }
                    }

                    public void close() {
                        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
                            closeSpec(spec);
                        }
                    }
                };
            } finally {
                control.unlock();
            }
        }
    }

    @Override
    public io.github.libxposed.api.XposedInterface lsp() {
        mutable();
        return registry.lsp();
    }

    @Override
    public MethodSearchResult findMethods(MethodQuery query) throws LookupException {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            Objects.requireNonNull(query);
            if (!enter(true))
                throw new LookupException(LookupException.Code.SESSION_STOPPED, "Session does not accept lookup");
            try {
                return lookup.find(query, target);
            } finally {
                leave();
            }
        }
    }

    @Override
    public ScriptHook hookUnique(MethodQuery query, String id, HookCallback callback) throws LookupException {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            Objects.requireNonNull(query);
            Objects.requireNonNull(callback);
            if (!enter(true))
                throw new LookupException(LookupException.Code.SESSION_STOPPED, "Session does not accept lookup");
            try {
                MethodCandidate candidate = lookup.find(query, target).requireUnique();
                java.lang.reflect.Method method = lookup.resolve(candidate, target);
                control.lock();
                try {
                    synchronized (gate) {
                        if (state != State.LOADING && state != State.ACTIVE)
                            throw new LookupException(
                                    LookupException.Code.SESSION_STOPPED, "Session stopped during lookup");
                    }
                    return hook(method, id, callback);
                } finally {
                    control.unlock();
                }
            } finally {
                leave();
            }
        }
    }

    private void validateHookTarget(Executable executable) {
        HookTargetPolicy.validate(executable, target.classLoader());
    }

    private void closeSpec(ScriptHookRegistry.Spec spec) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            control.lock();
            try {
                if (specs.get(spec.id) != spec || (state() != State.ACTIVE && state() != State.LOADING)) return;
                registry.remove(this, spec);
                specs.remove(spec.id);
            } finally {
                control.unlock();
            }
        }
    }

    @Override
    public void unhook(String id) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            control.lock();
            try {
                mutable();
                ScriptHookRegistry.Spec spec = specs.get(id);
                if (spec != null) closeSpec(spec);
            } finally {
                control.unlock();
            }
        }
    }

    @Override
    public <T extends AutoCloseable> T own(T resource) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            Objects.requireNonNull(resource);
            synchronized (gate) {
                mutable();
                if (!resourceSet.contains(resource)) {
                    if (resources.size() >= 128) throw new IllegalStateException("Resource limit exceeded");
                    resources.add(resource);
                    resourceSet.add(resource);
                }
            }
            return resource;
        }
    }

    @Override
    public ResourceSubscription whenReady(ResourceRequest request, Consumer<Object> callback) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            Objects.requireNonNull(request);
            ReadySubscription subscription = new ReadySubscription(Objects.requireNonNull(callback));
            synchronized (gate) {
                mutable();
                if (readiness.size() >= 64) throw new IllegalStateException("Readiness subscription limit exceeded");
                own(subscription);
                readiness.add(subscription);
            }
            try {
                subscription.bind(resourceBackend.subscribe(target, request, subscription::offer));
                return subscription;
            } catch (RuntimeException | Error error) {
                subscription.close();
                throw error;
            }
        }
    }

    @Override
    public ObservationTrace observations() {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            synchronized (gate) {
                mutable();
                if (observations == null) observations = own(new SessionObservations(this));
                return observations;
            }
        }
    }

    public ObservationPage observationPage(long cursor, int limit) {
        if (cursor < 0 || limit < 1 || limit > 64)
            throw new IllegalArgumentException("Invalid observation cursor/limit");
        SessionObservations trace;
        synchronized (gate) {
            trace = observations;
        }
        return trace == null
                ? new ObservationPage(Collections.emptyList(), 1, 0, 0, 0, false)
                : trace.read(cursor, limit);
    }

    private final class ReadySubscription implements ResourceSubscription {
        private Consumer<Object> callback;
        private AutoCloseable source;
        private Object value;
        private boolean closed, offered, queued, delivered;

        ReadySubscription(Consumer<Object> callback) {
            this.callback = callback;
        }

        void bind(AutoCloseable source) {
            Objects.requireNonNull(source);
            synchronized (this) {
                if (!closed) {
                    this.source = source;
                    return;
                }
            }
            closeSource(source);
        }

        void offer(Object value) {
            synchronized (this) {
                if (closed || offered) return;
                this.value = Objects.requireNonNull(value);
                offered = true;
            }
            dispatch();
        }

        void dispatch() {
            synchronized (this) {
                if (closed || !offered || queued || state() != State.ACTIVE) return;
                queued = true;
            }
            try {
                execute(() -> {
                    Consumer<Object> action;
                    Object item;
                    synchronized (this) {
                        if (closed) return;
                        delivered = true;
                        action = callback;
                        item = value;
                        callback = null;
                        value = null;
                    }
                    try {
                        action.accept(item);
                    } finally {
                        close();
                    }
                });
            } catch (RuntimeException error) {
                close();
                if (state() == State.ACTIVE) recordFailure(error, "resource-dispatch", true);
            }
        }

        public synchronized boolean isPending() {
            return !closed && !delivered;
        }

        @Override
        public void close() {
            AutoCloseable closing;
            synchronized (this) {
                if (closed) return;
                closed = true;
                callback = null;
                value = null;
                closing = source;
                source = null;
            }
            if (closing != null) closeSource(closing);
        }

        private void closeSource(AutoCloseable closing) {
            try {
                closing.close();
            } catch (Exception error) {
                recordFailure(error, "resource-close", true);
            }
        }
    }

    @Override
    public void execute(Runnable task) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            Objects.requireNonNull(task);
            synchronized (gate) {
                mutable();
                if (executor == null)
                    executor = new ThreadPoolExecutor(
                            1,
                            1,
                            0,
                            TimeUnit.MILLISECONDS,
                            new ArrayBlockingQueue<>(64),
                            runnable -> {
                                Thread thread = new Thread(runnable, "meowscope-session-" + sessionId);
                                thread.setDaemon(true);
                                thread.setContextClassLoader(ScriptSession.class.getClassLoader());
                                return thread;
                            },
                            new ThreadPoolExecutor.AbortPolicy());
                executor.execute(() -> {
                    try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                        if (enter(true))
                            try {
                                RuntimeScope.user(() -> {
                                    task.run();
                                    return null;
                                });
                            } catch (Throwable error) {
                                recordFailure(error, "task", true);
                            } finally {
                                leave();
                            }
                    }
                });
            }
        }
    }
    /** Non-blocking revocation. Retry stop() if backend detachment failed; resources remain retained meanwhile. */
    public void stop() {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            control.lock();
            try {
                ThreadPoolExecutor worker;
                SessionObservations trace;
                List<ReadySubscription> subscriptions;
                synchronized (gate) {
                    if (complete) return;
                    state = State.STOPPING;
                    worker = executor;
                    if (worker != null) drainingExecutor = worker;
                    trace = observations;
                    subscriptions = new ArrayList<>(readiness);
                }
                for (ReadySubscription subscription : subscriptions) subscription.close();
                if (trace != null) trace.close();
                if (worker != null) worker.shutdownNow();
                Throwable error = registry.detach(this);
                if (error != null) recordFailure(error, "detach", true);
                boolean allDetached = !registry.owns(this);
                synchronized (gate) {
                    detached = allDetached;
                    maybeCleanup();
                }
            } finally {
                control.unlock();
            }
        }
    }
    // gate is held, but user code never runs under it. Cleanup starts only after all admitted users return.
    private void maybeCleanup() {
        if (state != State.STOPPING || !detached || inFlight != 0 || cleanupStarted) return;
        cleanupStarted = true;
        Thread cleanup = new Thread(this::cleanup, "meowscope-cleanup-" + sessionId);
        cleanupThread = cleanup;
        cleanup.setDaemon(true);
        cleanup.setContextClassLoader(ScriptSession.class.getClassLoader());
        try {
            cleanup.start();
        } catch (Throwable error) {
            cleanupStarted = false;
            recordFailure(error, "cleanup-start", true);
        }
    }

    private void cleanup() {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            depth.set(depth.get() + 1);
            try {
                if (script != null)
                    try {
                        RuntimeScope.user(() -> {
                            script.onStop(this);
                            return null;
                        });
                    } catch (Throwable error) {
                        recordFailure(error, "stop", true);
                    }
                for (int i = resources.size() - 1; i >= 0; i--)
                    try {
                        AutoCloseable resource = resources.get(i);
                        RuntimeScope.user(() -> {
                            resource.close();
                            return null;
                        });
                    } catch (Throwable error) {
                        recordFailure(error, "close", true);
                    }
            } finally {
                control.lock();
                try {
                    for (ScriptHookRegistry.Spec spec : revisions) spec.callback = null;
                    revisions.clear();
                    specs.clear();
                    resources.clear();
                    resourceSet.clear();
                    readiness.clear();
                    script = null;
                    synchronized (gate) {
                        loader = null;
                        executor = null;
                    }
                } finally {
                    control.unlock();
                }
                try {
                    terminated.accept(this);
                } catch (Throwable error) {
                    recordFailure(error, "terminate", true);
                } finally {
                    synchronized (gate) {
                        depth.set(depth.get() - 1);
                        state = failure == null ? State.STOPPED : State.FAILED;
                        complete = true;
                        gate.notifyAll();
                    }
                }
            }
        }
    }

    void failAndStop(Throwable error) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            synchronized (gate) {
                if (complete) return;
                recordFailure(error, "publication", true);
            }
            stop();
        }
    }

    private static final class FailureSummary extends RuntimeException {
        FailureSummary(String type, String phase) {
            // Neither ART backtrace nor cause/suppressed graphs may pin a user ClassLoader in history.
            super(phase + ": " + type, null, false, false);
        }
    }

    private long recordFailure(Throwable error, String phase, boolean terminal) {
        synchronized (gate) {
            String type = error.getClass().getName();
            failureType = type.substring(0, Math.min(512, type.length()));
            failurePhase = phase;
            if (failureCount < Long.MAX_VALUE) failureCount++;
            if (terminal && failure == null) failure = new FailureSummary(failureType, phase);
            return failureCount;
        }
    }

    public boolean awaitStopped(long timeoutMillis) throws InterruptedException {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            if (timeoutMillis < 0) throw new IllegalArgumentException("Negative timeout");
            if (depth.get() > 0) throw new IllegalStateException("Cannot wait for own callback/task/start");
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            synchronized (gate) {
                while (!complete) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) return false;
                    TimeUnit.NANOSECONDS.timedWait(gate, remaining);
                }
                return true;
            }
        }
    }

    /** Framework retirement additionally joins the cleanup thread and the stopped executor. */
    public boolean awaitQuiescent(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        if (!awaitStopped(timeoutMillis)) return false;
        Thread cleanup;
        ThreadPoolExecutor worker;
        synchronized (gate) {
            cleanup = cleanupThread;
            worker = drainingExecutor;
        }
        if (cleanup != null && cleanup.isAlive()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
            TimeUnit.NANOSECONDS.timedJoin(cleanup, remaining);
            if (cleanup.isAlive()) return false;
        }
        return worker == null
                || worker.isTerminated()
                || worker.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    }

    public static final class Snapshot {
        public final State state;
        public final boolean complete;
        public final String failureType;
        public final String failurePhase;
        public final long failureCount;

        private Snapshot(State state, boolean complete, String failureType, String failurePhase, long failureCount) {
            this.state = state;
            this.complete = complete;
            this.failureType = failureType;
            this.failurePhase = failurePhase;
            this.failureCount = failureCount;
        }
    }
    /** Atomic control-plane view; never invoke a script Throwable's overridable diagnostics. */
    public Snapshot snapshot() {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            synchronized (gate) {
                return new Snapshot(state, complete, failureType, failurePhase, failureCount);
            }
        }
    }

    public State state() {
        synchronized (gate) {
            return state;
        }
    }

    /** Runtime-owned first terminal diagnostic; never exposes or retains a script Throwable. */
    public Throwable failure() {
        synchronized (gate) {
            return failure;
        }
    }

    public ClassLoader scriptClassLoader() {
        synchronized (gate) {
            return loader;
        }
    }

    public boolean isTerminated() {
        synchronized (gate) {
            return complete;
        }
    }

    public String sessionId() {
        return sessionId;
    }

    public String scriptId() {
        return scriptId;
    }

    public long generation() {
        return generation;
    }

    public ScriptTarget target() {
        return target;
    }

    public Class<?> findClass(String name) throws ClassNotFoundException {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            return Class.forName(name, false, target.classLoader());
        }
    }

    public void log(String message) {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            String text = String.valueOf(message);
            logger.accept("session=" + sessionId + " script=" + scriptId + " generation=" + generation + " target="
                    + target.packageName() + " process=" + target.processName() + " "
                    + text.substring(0, Math.min(4096, text.length())));
        }
    }
}
