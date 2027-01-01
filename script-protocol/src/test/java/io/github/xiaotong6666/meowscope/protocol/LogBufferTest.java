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
import org.junit.Test;

public class LogBufferTest {
    @Test
    public void evictionKeepsMonotonicCursorsAndDetachedSnapshots() {
        var log = new LogBuffer(2);
        log.add("one");
        var before = log.after(0, 32);
        log.add("two");
        log.add("three");
        assertEquals(2, log.oldest());
        assertEquals(3, log.latest());
        assertEquals("one", before.get(0).text);
        assertEquals("three", log.after(2, 32).get(0).text);
        assertTrue(log.after(3, 32).isEmpty());
        assertEquals(1, log.after(0, 1).size());
        try {
            before.clear();
            fail();
        } catch (UnsupportedOperationException expected) {
        }
    }

    @Test
    public void lineAndResponseBoundsAreEnforced() {
        var log = new LogBuffer(64);
        log.add(String.join("", Collections.nCopies(5000, "x")));
        assertEquals(4096, log.after(0, 32).get(0).text.length());
        for (int i = 0; i < 64; i++) log.add("line");
        assertEquals(32, log.after(0, 32).size());
        for (Runnable invalid : Arrays.<Runnable>asList(
                () -> log.after(-1, 1), () -> log.after(0, 33), () -> log.after(0, 0), () -> new LogBuffer(0))) {
            try {
                invalid.run();
                fail();
            } catch (IllegalArgumentException expected) {
            }
        }
    }

    @Test
    public void concurrentWritersShareOneOrderedSequence() throws Exception {
        var log = new LogBuffer(64);
        ExecutorService writers = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < 4; i++)
                jobs.add(writers.submit(() -> {
                    for (int j = 0; j < 200; j++) log.add("line");
                }));
            for (var job : jobs) job.get(5, TimeUnit.SECONDS);
        } finally {
            writers.shutdownNow();
        }
        assertEquals(800, log.latest());
        assertEquals(737, log.oldest());
        var first = log.after(0, 32);
        var second = log.after(first.get(31).sequence, 32);
        assertEquals(769, second.get(0).sequence);
        assertEquals(800, second.get(31).sequence);
    }
}
