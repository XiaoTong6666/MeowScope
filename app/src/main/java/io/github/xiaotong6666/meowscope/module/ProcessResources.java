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

import io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost;
import io.github.xiaotong6666.meowscope.runtime.ResourceBackend;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Readiness production is separate from session callback admission. No user code runs on this worker. */
final class ProcessResources implements ResourceBackend, AutoCloseable {
    private final Set<Watch> watches = new HashSet<>();
    private Object application;
    private ScheduledExecutorService worker;
    private boolean closed;
    private final String moduleNativeDirectory;

    ProcessResources(String moduleNativeDirectory) {
        this.moduleNativeDirectory = moduleNativeDirectory;
    }

    private final class Watch implements AutoCloseable {
        final ScriptTarget target;
        final ResourceRequest request;
        Consumer<Object> ready;

        Watch(ScriptTarget target, ResourceRequest request, Consumer<Object> ready) {
            this.target = target;
            this.request = request;
            this.ready = ready;
        }

        public void close() {
            synchronized (watches) {
                watches.remove(this);
                ready = null;
            }
        }
    }

    @Override
    public AutoCloseable subscribe(ScriptTarget target, ResourceRequest request, Consumer<Object> ready) {
        if (request.kind == ResourceRequest.Kind.LIBRARY) LspNativeHost.initialize(moduleNativeDirectory);
        synchronized (watches) {
            if (closed) throw new IllegalStateException("Resource producer closed");
            if (watches.size() >= 128) throw new IllegalStateException("Process readiness limit exceeded");
            if (request.kind == ResourceRequest.Kind.LIBRARY && LspNativeHost.apiVersion() == 0)
                throw new IllegalStateException("Native library discovery unavailable");
            Watch watch = new Watch(target, request, ready);
            watches.add(watch);
            if (worker == null) {
                worker = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "meowscope-resources");
                    thread.setDaemon(true);
                    thread.setContextClassLoader(ProcessResources.class.getClassLoader());
                    return thread;
                });
                worker.scheduleWithFixedDelay(this::poll, 0, 100, TimeUnit.MILLISECONDS);
            }
            return watch;
        }
    }

    void applicationReady(Object context) {
        synchronized (watches) {
            if (closed) return;
            application = Objects.requireNonNull(context);
        }
    }

    Object application() {
        synchronized (watches) {
            return application;
        }
    }

    boolean awaitTermination(long timeoutMillis) throws InterruptedException {
        ScheduledExecutorService current;
        synchronized (watches) {
            current = worker;
        }
        return current == null || current.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    private void poll() {
        try (io.github.xiaotong6666.meowscope.runtime.RuntimeScope.Internal ignored =
                io.github.xiaotong6666.meowscope.runtime.RuntimeScope.internal()) {
            List<Watch> snapshot;
            Object app;
            synchronized (watches) {
                snapshot = new ArrayList<>(watches);
                app = application;
            }
            for (Watch watch : snapshot) {
                Object value = null;
                try {
                    switch (watch.request.kind) {
                        case APPLICATION:
                            value = app;
                            break;
                        case CLASS:
                            value = Class.forName(watch.request.name, false, watch.target.classLoader());
                            break;
                        case LIBRARY:
                            if (LspNativeHost.isLibraryLoaded(watch.request.name)) value = watch.request.name;
                            break;
                    }
                } catch (ClassNotFoundException | LinkageError unavailable) {
                    // Dynamic target classes may appear later. The caller can cancel the pending subscription.
                }
                if (value == null) continue;
                Consumer<Object> callback;
                synchronized (watches) {
                    if (!watches.remove(watch)) continue;
                    callback = watch.ready;
                    watch.ready = null;
                }
                if (callback != null) callback.accept(value);
            }
        } catch (Throwable failure) {
            android.util.Log.w(
                    "meowscope-resources",
                    "Readiness poll failed: " + failure.getClass().getName());
        }
    }

    @Override
    public void close() {
        ScheduledExecutorService executor;
        synchronized (watches) {
            closed = true;
            for (Watch watch : watches) watch.ready = null;
            watches.clear();
            application = null;
            executor = worker;
        }
        if (executor != null) executor.shutdownNow();
    }
}
