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

package io.github.xiaotong6666.meowscope.testtarget;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-only cross-loader boundary: only boot-classloader types cross it. */
public final class HookLifecycleProbe {
    public static volatile Callable<String> bridge;
    public static volatile Object savedChain;
    public static volatile String blockingSession;
    public static volatile String blockingThreadName;
    public static volatile Runnable insideCallback;
    public static volatile CountDownLatch callbackEntered = new CountDownLatch(1),
            callbackRelease = new CountDownLatch(1);
    public static volatile CountDownLatch taskEntered = new CountDownLatch(1), taskRelease = new CountDownLatch(1);
    public static final AtomicInteger originals = new AtomicInteger();
    public static final Map<String, List<String>> events = new ConcurrentHashMap<>();

    public static String value(String arg) {
        originals.incrementAndGet();
        return "original:" + arg;
    }

    public static String extra(String arg) {
        return "extra:" + arg;
    }

    public static void opened(String session) {
        events.put(session, new CopyOnWriteArrayList<>(Arrays.asList("opened")));
    }

    public static void closed(String session) {
        events.get(session).add("closed");
    }

    public static void secondClosed(String session) {
        events.get(session).add("secondClosed");
    }

    public static void stopped(String session) {
        events.get(session).add("onStop");
    }

    public static void entered(String session) throws InterruptedException {
        if (events.get(session).contains("closed")) throw new AssertionError("Callback used closed resource");
        if (session.equals(blockingSession)
                && (blockingThreadName == null
                        || blockingThreadName.equals(Thread.currentThread().getName()))) {
            callbackEntered.countDown();
            if (!callbackRelease.await(10, TimeUnit.SECONDS)) throw new AssertionError("Callback latch timeout");
        }
        Runnable action = insideCallback;
        if (action != null) action.run();
        if (events.get(session).contains("closed"))
            throw new AssertionError("Callback resource closed during invocation");
    }

    public static void task(String session) {
        taskEntered.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (taskRelease.getCount() != 0 && System.nanoTime() < deadline)
            try {
                taskRelease.await(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
            }
        if (events.get(session).contains("closed")) throw new AssertionError("Task resource closed while running");
    }

    public static volatile java.io.File systemFile, missingFile;
    public static volatile android.content.ContextWrapper primaryContext, alternateContext;
    public static final Map<String, AtomicInteger> systemCalls = new ConcurrentHashMap<>();
    public static final Map<String, String> systemStartValues = new ConcurrentHashMap<>();

    public static void systemStart(String record) {
        int at = record.indexOf(':');
        systemStartValues.put(record.substring(0, at), record.substring(at + 1));
    }

    public static void systemHit(String key) {
        systemCalls.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
    }

    public static int systemCount(String key) {
        AtomicInteger value = systemCalls.get(key);
        return value == null ? 0 : value.get();
    }

    public static void systemFileEntered(String session) throws InterruptedException {
        entered(session);
    }

    public static void prepareSystem(android.content.Context context) throws java.io.IOException {
        systemFile = java.io.File.createTempFile("meowscope-system-hook-", ".fixture", context.getCacheDir());
        missingFile = new java.io.File(context.getCacheDir(), systemFile.getName() + ".missing");
        primaryContext = new android.content.ContextWrapper(new NamedContext("primary"));
        alternateContext = new android.content.ContextWrapper(new NamedContext("alternate"));
    }

    public static void finishSystem() {
        if (systemFile != null) systemFile.delete();
    }

    private static final class NamedContext extends android.content.ContextWrapper {
        private final String name;

        NamedContext(String name) {
            super(null);
            this.name = name;
        }

        @Override
        public String getPackageName() {
            return name;
        }
    }

    private HookLifecycleProbe() {}
}
