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
import java.lang.ref.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.IntSupplier;

/** Pure Java/JNI boundary recorder. Summaries contain no target references or user-overridable diagnostics. */
final class SessionObservations implements ObservationTrace {
    private static final int CAPACITY = 512, OBJECTS = 256;
    private final Object gate = new Object();
    private ScriptSession owner;
    private final IntSupplier threadId;
    private final ArrayDeque<ObservationEvent> events = new ArrayDeque<>();
    private final List<ScriptHook> hooks = new ArrayList<>();
    private final ReferenceQueue<Object> expired = new ReferenceQueue<>();
    private final Map<Identity, Long> objects = new HashMap<>();
    private final Map<Long, Window> windows = new HashMap<>();
    private final ThreadLocal<Frame> frames = new ThreadLocal<>();
    private final ThreadLocal<Window> scopes = new ThreadLocal<>();
    private long sequence, dropped, errors, nextObject, nextCall;
    private boolean closed;
    private int registrations;

    private static final class Identity extends WeakReference<Object> {
        final int hash;

        Identity(Object value, ReferenceQueue<Object> queue) {
            super(value, queue);
            hash = System.identityHashCode(value);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Identity)) return false;
            Object value = get();
            return value != null && value == ((Identity) other).get();
        }
    }

    private static final class Frame {
        final Frame parent;
        final long id, window, start, javaThread;
        final int tid;

        Frame(Frame parent, long id, long window, int tid) {
            this.parent = parent;
            this.id = id;
            this.window = window;
            this.tid = tid;
            start = System.nanoTime();
            javaThread = Thread.currentThread().getId();
        }
    }

    private static final class Window implements ObservationWindow {
        final WeakReference<SessionObservations> trace;
        final long id, thread = Thread.currentThread().getId();
        final String label;
        final Window previous;
        boolean ended;

        Window(SessionObservations trace, long id, String label, Window previous) {
            this.trace = new WeakReference<>(trace);
            this.id = id;
            this.label = label;
            this.previous = previous;
        }

        @Override
        public long id() {
            return id;
        }

        @Override
        public void close() {
            if (thread != Thread.currentThread().getId())
                throw new IllegalStateException("Window belongs to another thread");
            SessionObservations owner = trace.get();
            if (owner != null) owner.end(this);
        }
    }

    private void end(Window window) {
        synchronized (gate) {
            if (window.ended) return;
            if (scopes.get() != window) throw new IllegalStateException("Close nested windows in reverse order");
            window.ended = true;
            windows.remove(window.id);
            if (window.previous == null) scopes.remove();
            else scopes.set(window.previous);
        }
        noteEvent("WINDOW_END", window.label, window.id, null, "");
    }

    SessionObservations(ScriptSession owner) {
        this(owner, SessionObservations::currentTid);
    }

    private static int currentTid() {
        try {
            return android.os.Process.myTid();
        } catch (RuntimeException unavailable) {
            return -1;
        } // JVM validation has no Android TID; never substitute a Java thread ID.
    }

    SessionObservations(ScriptSession owner, IntSupplier threadId) {
        this.owner = owner;
        this.threadId = threadId;
    }

    @Override
    public String rejectionReason(Executable executable) {
        ScriptSession session;
        synchronized (gate) {
            requireOpen();
            session = owner;
        }
        return session.observationRejectionReason(executable);
    }

    @Override
    public ScriptHook observe(Executable executable, String id) {
        return observe(executable, id, false);
    }

    @Override
    public ScriptHook observeInWindow(Executable executable, String id) {
        return observe(executable, id, true);
    }

    private ScriptHook observe(Executable executable, String id, boolean inWindow) {
        ScriptSession session;
        synchronized (gate) {
            requireOpen();
            session = owner;
            if (registrations >= 128) throw new IllegalStateException("Observation registration limit exceeded");
            registrations++;
        }
        ScriptHook hook;
        try {
            hook = session.observeHook(executable, id, chain -> {
                if (inWindow && scopes.get() == null) return chain.proceed();
                return invoke(id, chain);
            });
        } catch (RuntimeException | Error failure) {
            synchronized (gate) {
                registrations--;
            }
            throw failure;
        }
        boolean revoked;
        synchronized (gate) {
            revoked = closed;
            if (!revoked) hooks.add(hook);
        }
        if (revoked) hook.close();
        return hook;
    }

    private Object invoke(String label, HookChain chain) throws Throwable {
        Frame frame = null;
        try {
            frame = begin();
        } catch (Throwable error) {
            error();
        }
        recordSafely(frame, "ENTER", label, chain, null, null);
        Object result = null;
        Throwable thrown = null;
        try {
            result = chain.proceed();
            return result;
        } catch (Throwable original) {
            thrown = original;
            throw original;
        } finally {
            if (frame != null) {
                if (frame.parent == null) frames.remove();
                else frames.set(frame.parent);
                recordSafely(frame, thrown == null ? "RETURN" : "THROW", label, chain, result, thrown);
            }
        }
    }

    private Frame begin() {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            Frame next;
            synchronized (gate) {
                if (closed) return null;
                Window window = scopes.get();
                next = new Frame(frames.get(), ++nextCall, window == null ? 0 : window.id, threadId.getAsInt());
            }
            frames.set(next);
            return next;
        }
    }

    private void recordSafely(
            Frame frame, String kind, String label, HookChain chain, Object result, Throwable thrown) {
        if (frame == null) return;
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            long now = System.nanoTime();
            synchronized (gate) {
                if (closed) return;
                List<ObservationValue> args = new ArrayList<>();
                List<Object> values = chain.arguments();
                for (int i = 0; i < Math.min(8, values.size()); i++) args.add(value(values.get(i)));
                append(new ObservationEvent(
                        ++sequence,
                        now,
                        "ENTER".equals(kind) ? 0 : now - frame.start,
                        frame.id,
                        frame.parent == null ? 0 : frame.parent.id,
                        frame.window,
                        frame.javaThread,
                        frame.tid,
                        kind,
                        label,
                        thrown == null ? "" : bounded(thrown.getClass().getName(), 255),
                        value(chain.thisObject()),
                        value(result),
                        args,
                        values.size() > 8));
            }
        } catch (Throwable observerFailure) {
            error();
        }
    }

    private void error() {
        synchronized (gate) {
            if (errors < Long.MAX_VALUE) errors++;
        }
    }

    private void append(ObservationEvent event) {
        if (events.size() == CAPACITY) {
            events.removeFirst();
            if (dropped < Long.MAX_VALUE) dropped++;
        }
        events.addLast(event);
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("Observation trace closed");
    }

    private static String bounded(String value, int limit) {
        return value.substring(0, Math.min(value.length(), limit));
    }

    private static String label(String value) {
        if (value == null || value.isEmpty() || value.length() > 128)
            throw new IllegalArgumentException("Invalid observation label");
        return value;
    }

    private long identity(Object object) {
        if (object == null) return 0;
        Reference<?> reference;
        while ((reference = expired.poll()) != null) objects.remove(reference);
        Identity key = new Identity(object, expired);
        Long existing = objects.get(key);
        if (existing != null) return existing;
        if (objects.size() >= OBJECTS) return 0;
        long id = ++nextObject;
        objects.put(key, id);
        return id;
    }

    private ObservationValue value(Object object) {
        if (object == null) return new ObservationValue("null", "", 0, -1, false);
        Class<?> type = object.getClass();
        String text = "";
        int length = -1;
        boolean truncated = false;
        if (type == String.class) {
            String string = (String) object;
            length = string.length();
            text = bounded(string, 160);
            truncated = length > 160;
        } else if (type == Integer.class
                || type == Long.class
                || type == Short.class
                || type == Byte.class
                || type == Float.class
                || type == Double.class
                || type == Boolean.class
                || type == Character.class)
            text = object.toString(); // Only final bootstrap wrappers, never an app override.
        else if (type.isArray()) {
            length = Array.getLength(object);
            if (type.getComponentType().isPrimitive() || type == String[].class) {
                StringBuilder sample = new StringBuilder();
                int count = Math.min(16, length);
                for (int i = 0; i < count && sample.length() < 160; i++) {
                    if (i > 0) sample.append(',');
                    Object item = Array.get(object, i);
                    String rendered = item == null ? "null" : item.toString();
                    truncated |= rendered.length() > 32;
                    sample.append(bounded(rendered, 32));
                }
                text = bounded(sample.toString(), 160);
                truncated |= length > count || sample.length() >= 160;
            }
        }
        return new ObservationValue(bounded(type.getName(), 255), text, identity(object), length, truncated);
    }

    @Override
    public long objectId(Object object) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            synchronized (gate) {
                requireOpen();
                return identity(object);
            }
        }
    }

    @Override
    public ObservationWindow window(String name) {
        label(name);
        Window window;
        synchronized (gate) {
            requireOpen();
            if (windows.size() >= 32) throw new IllegalStateException("Observation window limit exceeded");
            window = new Window(this, owner.nextObservationWindow(), name, scopes.get());
            windows.put(window.id, window);
            scopes.set(window);
        }
        noteEvent("WINDOW_BEGIN", name, window.id, null, "");
        return window;
    }

    @Override
    public void note(String name, Object subject, String detail) {
        label(name);
        Objects.requireNonNull(detail);
        synchronized (gate) {
            requireOpen();
        }
        Window window = scopes.get();
        noteEvent("NOTE", name, window == null ? 0 : window.id, subject, detail);
    }

    private void noteEvent(String kind, String name, long window, Object subject, String detail) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            synchronized (gate) {
                if (closed) return;
                Frame frame = frames.get();
                append(new ObservationEvent(
                        ++sequence,
                        System.nanoTime(),
                        0,
                        0,
                        frame == null ? 0 : frame.id,
                        window,
                        Thread.currentThread().getId(),
                        threadId.getAsInt(),
                        kind,
                        name,
                        "",
                        value(subject),
                        new ObservationValue("detail", bounded(detail, 256), 0, detail.length(), detail.length() > 256),
                        Collections.emptyList(),
                        false));
            }
        } catch (Throwable observerFailure) {
            error();
        }
    }

    @Override
    public ObservationPage read(long cursor, int limit) {
        if (cursor < 0 || limit < 1 || limit > 64)
            throw new IllegalArgumentException("Invalid observation cursor/limit");
        synchronized (gate) {
            List<ObservationEvent> result = new ArrayList<>();
            for (ObservationEvent event : events)
                if (event.sequence > cursor && result.size() < limit) result.add(event);
            long oldest = events.isEmpty() ? sequence + 1 : events.getFirst().sequence;
            return new ObservationPage(result, oldest, sequence, dropped, errors, cursor < oldest - 1);
        }
    }

    @Override
    public void close() {
        List<ScriptHook> registered;
        synchronized (gate) {
            if (closed) return;
            closed = true;
            owner = null;
            objects.clear();
            windows.clear();
            registered = new ArrayList<>(hooks);
            hooks.clear();
        }
        for (ScriptHook hook : registered)
            try {
                hook.close();
            } catch (Throwable closeFailure) {
                error();
            }
    }
}
