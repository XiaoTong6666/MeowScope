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
import java.util.*;

/** Registry lock protects handle ownership, never held while executing a script callback. */
final class ScriptHookRegistry {
    static final class PublicationFailure extends RuntimeException {
        final boolean restored;
        final Set<ScriptSession> affectedOwners;

        PublicationFailure(Throwable cause, boolean restored, Set<ScriptSession> affectedOwners) {
            super("Hook publication failed; rollback restored=" + restored, cause);
            this.restored = restored;
            this.affectedOwners = Collections.unmodifiableSet(new HashSet<>(affectedOwners));
        }
    }

    static final class Spec {
        final String id;
        final Executable executable;
        final boolean observation;
        volatile HookCallback callback;

        Spec(String id, Executable executable, HookCallback callback) {
            this(id, executable, callback, false);
        }

        Spec(String id, Executable executable, HookCallback callback, boolean observation) {
            this.id = id;
            this.executable = executable;
            this.callback = callback;
            this.observation = observation;
        }
    }

    private static final class Entry {
        final ScriptSession owner;
        final Spec spec;
        final HookBackend.Handle handle;

        Entry(ScriptSession owner, Spec spec, HookBackend.Handle handle) {
            this.owner = owner;
            this.spec = spec;
            this.handle = handle;
        }
    }

    io.github.libxposed.api.XposedInterface lsp() {
        return backend.lsp();
    }

    private final HookBackend backend;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, Long> generations = new HashMap<>();

    ScriptHookRegistry(HookBackend backend) {
        this.backend = Objects.requireNonNull(backend);
    }

    String observationRejectionReason(Executable executable) {
        return backend.observationRejectionReason(executable);
    }

    private String key(ScriptSession owner, String id) {
        return owner.scriptId() + ":" + id;
    }

    synchronized void publish(ScriptSession owner, Collection<Spec> specs) {
        long previousGeneration = generations.getOrDefault(owner.scriptId(), 0L);
        if (owner.generation() < previousGeneration) throw new IllegalStateException("Stale Hook generation");
        Map<String, Entry> before = new LinkedHashMap<>();
        for (var e : entries.entrySet())
            if (e.getValue().owner.scriptId().equals(owner.scriptId())) before.put(e.getKey(), e.getValue());
        for (Spec spec : specs) {
            Entry prior = before.get(key(owner, spec.id));
            if (prior != null && !prior.spec.executable.equals(spec.executable))
                throw new IllegalArgumentException("Hook ID changed executable: " + spec.id);
        }
        Set<String> desired = new HashSet<>();
        try {
            for (Spec spec : specs) {
                desired.add(key(owner, spec.id));
                install(owner, spec);
            }
            for (String key : before.keySet())
                if (!desired.contains(key)) {
                    entries.get(key).handle.unhook();
                    entries.remove(key);
                }
            generations.put(owner.scriptId(), owner.generation());
        } catch (Throwable error) {
            boolean restored = true;
            Set<String> affected = new LinkedHashSet<>(before.keySet());
            affected.addAll(desired);
            for (String key : affected) {
                try {
                    Entry prior = before.get(key), current = entries.get(key);
                    if (current == prior) continue;
                    if (prior == null) {
                        if (current != null) {
                            current.handle.unhook();
                            entries.remove(key);
                        }
                    } else {
                        HookCallback callback = prior.owner.guard(key, prior.spec);
                        HookBackend.Handle handle = current == null
                                ? backend.install(prior.spec.executable, key, callback)
                                : current.handle.replace(callback);
                        entries.put(key, new Entry(prior.owner, prior.spec, handle));
                    }
                } catch (Throwable rollbackError) {
                    restored = false;
                    if (rollbackError != error) error.addSuppressed(rollbackError);
                }
            }
            Set<ScriptSession> owners = new HashSet<>();
            for (Entry entry : before.values()) if (entry.owner != owner) owners.add(entry.owner);
            throw new PublicationFailure(error, restored, owners);
        }
    }

    synchronized void install(ScriptSession owner, Spec spec) {
        if (owner.generation() < generations.getOrDefault(owner.scriptId(), 0L))
            throw new IllegalStateException("Stale Hook generation");
        String key = key(owner, spec.id);
        Entry prior = entries.get(key);
        if (prior != null && !prior.spec.executable.equals(spec.executable))
            throw new IllegalArgumentException("Hook ID changed executable: " + spec.id);
        HookBackend.Handle handle = prior == null
                ? backend.install(spec.executable, key, owner.guard(key, spec))
                : prior.handle.replace(owner.guard(key, spec));
        entries.put(key, new Entry(owner, spec, handle));
    }

    synchronized void remove(ScriptSession owner, Spec spec) {
        String key = key(owner, spec.id);
        Entry entry = entries.get(key);
        if (entry != null && entry.owner == owner && entry.spec == spec) {
            entry.handle.unhook();
            entries.remove(key);
        }
    }

    synchronized boolean isCurrent(ScriptSession owner, Spec spec) {
        Entry entry = entries.get(key(owner, spec.id));
        return entry != null && entry.owner == owner && entry.spec == spec;
    }

    synchronized Throwable detach(ScriptSession owner) {
        Throwable failure = null;
        for (var iterator = entries.entrySet().iterator(); iterator.hasNext(); ) {
            Entry entry = iterator.next().getValue();
            if (entry.owner != owner) continue;
            try {
                entry.handle.unhook();
                iterator.remove();
            } catch (Throwable error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        return failure;
    }

    synchronized boolean owns(ScriptSession owner) {
        return entries.values().stream().anyMatch(e -> e.owner == owner);
    }
}
