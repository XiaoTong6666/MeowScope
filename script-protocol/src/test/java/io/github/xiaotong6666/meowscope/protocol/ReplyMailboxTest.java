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

import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class ReplyMailboxTest {
    @Test
    public void coalescesPendingAndCompletedUntilConsumed() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        var first = mailbox.acquire("instance|result", 1000);
        var retry = mailbox.acquire("instance|result", 1001);
        assertTrue(first.isNew);
        assertFalse(retry.isNew);
        assertSame(first.ticket, retry.ticket);
        assertNull(mailbox.await(first.ticket, 0));
        assertEquals(1, mailbox.size());
        assertTrue(mailbox.complete(first.ticket, "done"));
        assertFalse(mailbox.complete(first.ticket, "different"));
        assertSame(first.ticket, mailbox.acquire("instance|result", 1002).ticket);
        assertEquals("done", mailbox.await(retry.ticket, 0));
        assertTrue(mailbox.consume(first.ticket));
        assertEquals("done", mailbox.await(retry.ticket, 0));
        assertFalse(first.ticket.isValid());
        assertEquals(0, mailbox.size());
    }

    @Test
    public void lateOldReplyCannotCompleteReplacementTicket() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        var old = mailbox.acquire("instance|status", 0).ticket;
        var replacement = mailbox.acquire("instance|status", 30_000).ticket;
        assertNotEquals(old.id, replacement.id);
        assertNull(mailbox.await(old, 0));
        assertFalse(old.isValid());
        assertFalse(mailbox.complete(old, "stale"));
        assertNull(replacement.response());
        assertTrue(mailbox.complete(replacement, "current"));
        assertEquals("current", mailbox.await(replacement, 0));
        assertFalse(mailbox.consume(old));
        assertEquals(1, mailbox.size());
    }

    @Test
    public void capacityRejectsPendingOverflowAndEvictsCompletedFirst() throws Exception {
        var mailbox = new ReplyMailbox<String>(2);
        var one = mailbox.acquire("one|status", 0).ticket;
        var two = mailbox.acquire("two|status", 1).ticket;
        try {
            mailbox.acquire("three|status", 2);
            fail("Unbounded pending queue");
        } catch (ReplyMailbox.BusyException expected) {
        }
        assertEquals(2, mailbox.size());
        assertTrue(mailbox.complete(one, "done"));
        var three = mailbox.acquire("three|status", 3);
        assertTrue(three.isNew);
        assertFalse(one.isValid());
        assertEquals("done", mailbox.await(one, 0));
        assertTrue(two.isValid());
        assertFalse(mailbox.complete(one, "late"));
        assertEquals(2, mailbox.size());
    }

    @Test
    public void expiryMakesRoomAndRejectsExpiredCompletedValues() throws Exception {
        var mailbox = new ReplyMailbox<String>(2);
        var first = mailbox.acquire("first|status", 0).ticket;
        var newer = mailbox.acquire("newer|status", 1).ticket;
        assertTrue(mailbox.complete(first, "old snapshot"));
        var third = mailbox.acquire("third|status", 30_000);
        assertTrue(third.isNew);
        assertTrue(newer.isValid());
        assertNull(first.response());
        assertNull(mailbox.await(first, 0));
        assertEquals(2, mailbox.size());
    }

    @Test
    public void invalidationAndClearWakeWaitersWithoutPublishingStaleResponses() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        var first = mailbox.acquire("target-a|status", 0).ticket;
        var second = mailbox.acquire("target-a|logs", 0).ticket;
        var other = mailbox.acquire("target-b|status", 0).ticket;
        mailbox.complete(first, "old success");
        assertEquals(2, mailbox.invalidatePrefix("target-a|"));
        assertNull(first.response());
        assertNull(mailbox.await(first, 0));
        assertNull(mailbox.await(second, 0));
        assertFalse(second.isValid());
        assertTrue(other.isValid());
        assertFalse(mailbox.complete(second, "late"));
        mailbox.complete(other, "other success");
        mailbox.clear();
        assertEquals(0, mailbox.size());
        assertNull(other.response());
        assertNull(mailbox.await(other, 0));
        assertTrue(mailbox.acquire("target-b|status", 1).isNew);
    }

    @Test
    public void timeoutRetainsThePendingTicketForLaterPolls() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        var first = mailbox.acquire("target|submit", 0).ticket;
        long start = System.nanoTime();
        assertNull(mailbox.await(first, 10));
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 5);
        assertEquals(1, mailbox.size());
        assertSame(first, mailbox.acquire("target|submit", 100).ticket);
        mailbox.complete(first, "eventual");
        assertEquals("eventual", mailbox.await(first, 0));
    }

    @Test
    public void concurrentAcquisitionDispatchesOnlyOnce() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        ExecutorService workers = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger dispatches = new AtomicInteger();
        Set<String> ids = ConcurrentHashMap.newKeySet();
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < 32; i++)
                jobs.add(workers.submit(() -> {
                    try {
                        start.await();
                        var acquired = mailbox.acquire("target|submit", 1000);
                        if (acquired.isNew) dispatches.incrementAndGet();
                        ids.add(acquired.ticket.id);
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }));
            start.countDown();
            for (var job : jobs) job.get(5, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }
        assertEquals(1, dispatches.get());
        assertEquals(1, ids.size());
        assertEquals(1, mailbox.size());
    }

    @Test
    public void clearAndPendingConsumptionReleaseBlockedWaits() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        for (boolean clear : new boolean[] {false, true}) {
            var ticket = mailbox.acquire("target|status", 0).ticket;
            CountDownLatch entered = new CountDownLatch(1);
            AtomicReference<String> result = new AtomicReference<>("not returned");
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread waiter = new Thread(() -> {
                entered.countDown();
                try {
                    result.set(mailbox.await(ticket, 30_000));
                } catch (Throwable error) {
                    failure.set(error);
                }
            });
            waiter.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            if (clear) mailbox.clear();
            else assertTrue(mailbox.consume(ticket));
            waiter.join(5000);
            assertFalse(waiter.isAlive());
            assertNull(failure.get());
            assertNull(result.get());
        }
    }

    @Test
    public void interruptedWaitDoesNotCancelOtherCallersTicket() throws Exception {
        var mailbox = new ReplyMailbox<String>();
        var ticket = mailbox.acquire("target|status", 0).ticket;
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            Thread.currentThread().interrupt();
            try {
                mailbox.await(ticket, 1000);
                outcome.set(new AssertionError("Interrupted wait succeeded"));
            } catch (Throwable error) {
                outcome.set(error);
            }
        });
        waiter.start();
        waiter.join(5000);
        assertTrue(outcome.get() instanceof InterruptedException);
        assertTrue(ticket.isValid());
        assertTrue(mailbox.complete(ticket, "still usable"));
        assertEquals("still usable", mailbox.await(ticket, 0));
    }

    @Test
    public void validatesBoundsAndUsesOverflowSafeClockDifferences() throws Exception {
        for (int capacity : new int[] {0, 129}) {
            try {
                new ReplyMailbox<>(capacity);
                fail();
            } catch (IllegalArgumentException expected) {
            }
        }
        var mailbox = new ReplyMailbox<String>();
        for (String key : Arrays.asList(null, "", String.join("", Collections.nCopies(4097, "x")))) {
            try {
                mailbox.acquire(key, 0);
                fail();
            } catch (IllegalArgumentException expected) {
            }
        }
        var ticket = mailbox.acquire("key", Long.MAX_VALUE - 1).ticket;
        assertSame(ticket, mailbox.acquire("key", Long.MAX_VALUE).ticket);
        for (long wait : new long[] {-1, 30_001}) {
            try {
                mailbox.await(ticket, wait);
                fail();
            } catch (IllegalArgumentException expected) {
            }
        }
        try {
            mailbox.acquire("key", -1);
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }
}
