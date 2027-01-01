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

package io.github.xiaotong6666.meowscope.protocol;

import java.util.*;
import java.util.concurrent.*;

/**
 * Bounded bridge from one-way Binder replies to finite caller waits. A timeout does not consume the
 * ticket: the next poll of the same key reuses it instead of queuing another transaction into a
 * frozen process. Keys should begin with instance + "|" for instance-wide invalidation.
 */
public final class ReplyMailbox<T> {
    public static final int MAX_CAPACITY = 128;
    public static final long MAX_AGE_MILLIS = 30_000;
    private static final int MAX_KEY_LENGTH = 4096;

    public static final class BusyException extends IllegalStateException {
        public BusyException() {
            super("Too many in-flight control requests");
        }
    }

    public static final class Acquisition<T> {
        public final Ticket<T> ticket;
        public final boolean isNew;

        private Acquisition(Ticket<T> ticket, boolean isNew) {
            this.ticket = ticket;
            this.isNew = isNew;
        }
    }

    public static final class Ticket<T> {
        public final String id = UUID.randomUUID().toString();
        public final String key;
        public final long createdAt;
        private final CountDownLatch ready = new CountDownLatch(1);
        private volatile T response;
        private volatile boolean complete;
        private volatile boolean retained = true;
        private volatile boolean invalidated;

        private Ticket(String key, long createdAt) {
            this.key = key;
            this.createdAt = createdAt;
        }

        /** Completed values remain available to existing waiters after consume, but not invalidation. */
        public T response() {
            return invalidated ? null : response;
        }

        /** Whether this ticket is still retained by its mailbox and has not been invalidated. */
        public boolean isValid() {
            return retained && !invalidated;
        }

        private void retire(boolean invalidate) {
            retained = false;
            invalidated = invalidate;
            ready.countDown();
        }
    }

    private final int capacity;
    private final LinkedHashMap<String, Ticket<T>> pending = new LinkedHashMap<>();

    public ReplyMailbox() {
        this(MAX_CAPACITY);
    }

    public ReplyMailbox(int capacity) {
        if (capacity < 1 || capacity > MAX_CAPACITY) throw new IllegalArgumentException("Capacity must be 1..128");
        this.capacity = capacity;
    }

    /**
     * Expires retained tickets at 30 seconds, coalesces an existing key, then allocates if capacity
     * permits. A full mailbox may evict a completed ticket, but never another unexpired pending one.
     * The supplied clock must be nonnegative and monotonic (elapsed realtime on Android).
     */
    public synchronized Acquisition<T> acquire(String key, long now) {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY_LENGTH || now < 0)
            throw new IllegalArgumentException("Invalid mailbox key/time");
        Iterator<Ticket<T>> stale = pending.values().iterator();
        while (stale.hasNext()) {
            Ticket<T> ticket = stale.next();
            if (now >= ticket.createdAt && now - ticket.createdAt >= MAX_AGE_MILLIS) {
                stale.remove();
                ticket.retire(true);
            }
        }
        Ticket<T> current = pending.get(key);
        if (current != null) return new Acquisition<>(current, false);
        if (pending.size() == capacity) {
            Iterator<Ticket<T>> completed = pending.values().iterator();
            boolean removed = false;
            while (completed.hasNext()) {
                Ticket<T> ticket = completed.next();
                if (ticket.complete) {
                    completed.remove();
                    ticket.retire(false);
                    removed = true;
                    break;
                }
            }
            if (!removed) throw new BusyException();
        }
        Ticket<T> ticket = new Ticket<>(key, now);
        pending.put(key, ticket);
        return new Acquisition<>(ticket, true);
    }

    /** Only the first reply to the still-current ticket may publish a value. */
    public synchronized boolean complete(Ticket<T> ticket, T response) {
        Objects.requireNonNull(ticket);
        Objects.requireNonNull(response);
        if (pending.get(ticket.key) != ticket || ticket.invalidated || ticket.complete) return false;
        ticket.response = response;
        ticket.complete = true;
        ticket.ready.countDown();
        return true;
    }

    /**
     * Returns null on timeout or invalidation; it never removes the ticket. Explicit caller waits
     * must be in 0..30000 ms, and interruption propagates without consuming another caller's reply.
     */
    public T await(Ticket<T> ticket, long timeoutMillis) throws InterruptedException {
        Objects.requireNonNull(ticket);
        if (timeoutMillis < 0 || timeoutMillis > MAX_AGE_MILLIS)
            throw new IllegalArgumentException("Wait must be 0..30000 ms");
        if (!ticket.ready.await(timeoutMillis, TimeUnit.MILLISECONDS)) return null;
        return ticket.response();
    }

    /**
     * Removes only this exact ticket. Completed values stay readable by waiters which already held
     * it; consuming a pending ticket instead cancels it and wakes waiters with null.
     */
    public synchronized boolean consume(Ticket<T> ticket) {
        Objects.requireNonNull(ticket);
        if (pending.get(ticket.key) != ticket) return false;
        pending.remove(ticket.key);
        ticket.retire(!ticket.complete);
        return true;
    }

    /** Invalidates retained tickets, including completed responses, and wakes all affected waiters. */
    public synchronized int invalidatePrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) throw new IllegalArgumentException("Empty invalidation prefix");
        int removed = 0;
        Iterator<Ticket<T>> iterator = pending.values().iterator();
        while (iterator.hasNext()) {
            Ticket<T> ticket = iterator.next();
            if (ticket.key.startsWith(prefix)) {
                iterator.remove();
                ticket.retire(true);
                removed++;
            }
        }
        return removed;
    }

    public synchronized void clear() {
        for (Ticket<T> ticket : pending.values()) ticket.retire(true);
        pending.clear();
    }

    public synchronized int size() {
        return pending.size();
    }
}
