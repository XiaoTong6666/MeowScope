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

import io.github.libxposed.api.XposedModuleInterface;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/** Ordered official startup callbacks; late sessions receive explicitly marked snapshots. */
public final class LspLifecycleDispatcher implements XposedModuleInterface, AutoCloseable {
    private static final int MAX_EVENTS = 256;
    private final List<Event> events = new ArrayList<>();
    private final List<Subscription> subscriptions = new ArrayList<>();
    private boolean closed;
    private boolean historyRestored;
    private int restoredHistorySize;

    /** Called after onStart and before the session publishes its managed hooks. */
    public void attach(ScriptSession session) {
        attach(session, true);
    }

    /** Restored sessions skip startup history; later new deployments still receive that history. */
    public void attach(ScriptSession session, boolean replayHistory) {
        if (!session.hasLspLifecycle()) return;
        Subscription subscription = new Subscription(session);
        subscription.delivery.lock();
        try {
            session.own(subscription);
            synchronized (this) {
                if (closed || subscription.closed) throw new IllegalStateException("Lifecycle dispatcher closed");
                subscription.replayThrough = events.size();
                if (!replayHistory) {
                    subscription.cursor = restoredHistorySize;
                    subscription.replayThrough = restoredHistorySize;
                }
                subscriptions.add(subscription);
            }
            subscription.deliver();
        } finally {
            subscription.delivery.unlock();
        }
    }

    private void publish(Event event) {
        List<Subscription> current;
        synchronized (this) {
            if (closed) return;
            if (events.size() == MAX_EVENTS) throw new IllegalStateException("LSP lifecycle history limit exceeded");
            events.add(event);
            current = new ArrayList<>(subscriptions);
        }
        for (Subscription subscription : current) subscription.deliver();
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        publish(new Event(0, param));
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        publish(new Event(1, param));
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        publish(new Event(2, param));
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        publish(new Event(3, param));
    }

    /** Only platform/app values cross generations; framework parameter implementations may capture old modules. */
    public Object[] snapshotHistory() {
        List<Event> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(events);
        }
        return snapshot.stream().map(Event::snapshot).toArray();
    }

    public synchronized void restoreHistory(Object[] history) {
        if (closed || historyRestored || !subscriptions.isEmpty() || history.length + events.size() > MAX_EVENTS)
            throw new IllegalStateException("Cannot restore lifecycle history");
        List<Event> restored = new ArrayList<>();
        for (Object row : history) restored.add(Event.restore((Object[]) row));
        // Framework publication precedes onHotReloaded: newly received events follow old history,
        // but remain real callbacks for restored scripts, even if they preceded subscription.
        events.addAll(0, restored);
        restoredHistorySize = restored.size();
        historyRestored = true;
    }

    private record Event(int kind, Object param) {
        void dispatch(XposedModuleInterface listener) {
            switch (kind) {
                case 0 -> listener.onModuleLoaded((ModuleLoadedParam) param);
                case 1 -> listener.onPackageLoaded((PackageLoadedParam) param);
                case 2 -> listener.onPackageReady((PackageReadyParam) param);
                case 3 -> listener.onSystemServerStarting((SystemServerStartingParam) param);
                default -> throw new IllegalArgumentException("Invalid lifecycle kind");
            }
        }

        Object[] snapshot() {
            if (kind == 0) {
                ModuleLoadedParam p = (ModuleLoadedParam) param;
                return new Object[] {kind, p.isSystemServer(), p.getProcessName()};
            }
            if (kind == 3) return new Object[] {kind, ((SystemServerStartingParam) param).getClassLoader()};
            PackageLoadedParam p = (PackageLoadedParam) param;
            Object[] row = new Object[] {
                kind,
                p.getPackageName(),
                p.getApplicationInfo(),
                p.isFirstPackage(),
                p.getDefaultClassLoader(),
                null,
                null,
                false
            };
            if (kind == 2) {
                PackageReadyParam ready = (PackageReadyParam) p;
                row[5] = ready.getClassLoader();
                try {
                    row[6] = ready.getAppComponentFactory();
                } catch (UnsupportedOperationException unavailable) {
                    row[7] = true;
                }
            }
            return row;
        }

        static Event restore(Object[] row) {
            int kind = (Integer) row[0];
            if (kind == 0 && row.length == 3)
                return new Event(kind, new ModuleLoadedParam() {
                    public boolean isSystemServer() {
                        return (Boolean) row[1];
                    }

                    public String getProcessName() {
                        return (String) row[2];
                    }
                });
            if (kind == 3 && row.length == 2)
                return new Event(kind, (SystemServerStartingParam) () -> (ClassLoader) row[1]);
            if ((kind == 1 || kind == 2) && row.length == 8)
                return new Event(kind, new PackageReadyParam() {
                    public String getPackageName() {
                        return (String) row[1];
                    }

                    public android.content.pm.ApplicationInfo getApplicationInfo() {
                        return (android.content.pm.ApplicationInfo) row[2];
                    }

                    public boolean isFirstPackage() {
                        return (Boolean) row[3];
                    }

                    public ClassLoader getDefaultClassLoader() {
                        return (ClassLoader) row[4];
                    }

                    public ClassLoader getClassLoader() {
                        return (ClassLoader) row[5];
                    }

                    public android.app.AppComponentFactory getAppComponentFactory() {
                        if ((Boolean) row[7])
                            throw new UnsupportedOperationException("AppComponentFactory unavailable");
                        return (android.app.AppComponentFactory) row[6];
                    }
                });
            throw new IllegalArgumentException("Invalid lifecycle snapshot");
        }
    }

    private final class Subscription implements AutoCloseable {
        private final ReentrantLock delivery = new ReentrantLock();
        private ScriptSession session;
        private int cursor, replayThrough;
        private boolean closed;

        Subscription(ScriptSession session) {
            this.session = session;
        }

        void deliver() {
            delivery.lock();
            try {
                while (true) {
                    Event event;
                    ScriptSession owner;
                    boolean replay;
                    synchronized (LspLifecycleDispatcher.this) {
                        if (closed || cursor == events.size()) return;
                        event = events.get(cursor);
                        replay = cursor++ < replayThrough;
                        owner = session;
                    }
                    try {
                        owner.dispatchLspLifecycle(
                                listener -> {
                                    event.dispatch(listener);
                                    return null;
                                },
                                null,
                                replay);
                    } catch (Throwable failure) {
                        // Match the framework's log-and-continue lifecycle contract.
                        try {
                            owner.log(
                                    "LSP_LIFECYCLE_FAILED " + failure.getClass().getName());
                        } catch (Throwable ignored) {
                            // A failed logger must not replace the original lifecycle diagnostic.
                        }
                    }
                }
            } finally {
                delivery.unlock();
            }
        }

        @Override
        public void close() {
            synchronized (LspLifecycleDispatcher.this) {
                closed = true;
                session = null;
                subscriptions.remove(this);
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        for (Subscription subscription : new ArrayList<>(subscriptions)) subscription.close();
        events.clear();
    }
}
