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

package io.github.xiaotong6666.meowscope.secondary;

import android.os.Bundle;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Fixture-only barriers and weak observations. No runtime/SDK dependency and no script execution transport. */
public final class StabilityProbe {
    private static final List<WeakReference<ClassLoader>> loaders = new ArrayList<>();
    private static final AtomicInteger closed = new AtomicInteger(),
            stopped = new AtomicInteger(),
            queued = new AtomicInteger(),
            interrupted = new AtomicInteger();
    private static volatile CountDownLatch callback = new CountDownLatch(1), task = new CountDownLatch(1);
    private static volatile boolean armed, callbackEntered, taskEntered, callbackDone;
    private static volatile String heldResult = "";

    public static boolean armed() {
        return armed;
    }

    public static synchronized void register(ClassLoader loader) {
        if (loaders.size() < 128) loaders.add(new WeakReference<>(loader));
    }

    public static void closed() {
        closed.incrementAndGet();
    }

    public static void stopped() {
        stopped.incrementAndGet();
    }

    public static void queued() {
        queued.incrementAndGet();
    }

    public static void hold(String kind) {
        CountDownLatch barrier;
        if ("callback".equals(kind)) {
            barrier = callback;
            callbackEntered = true;
        } else {
            barrier = task;
            taskEntered = true;
        }
        // A finite watchdog prevents a failed acceptance run leaving an immortal fixture task.
        long deadline = android.os.SystemClock.elapsedRealtime() + 120000;
        while (barrier.getCount() != 0 && android.os.SystemClock.elapsedRealtime() < deadline)
            try {
                barrier.await(100, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                interrupted.incrementAndGet();
            }
    }

    static Bundle call(String operation) {
        switch (operation) {
            case "stability-arm":
                armed = true;
                break;
            case "stability-hold":
                new Thread(
                                () -> {
                                    try {
                                        heldResult = Probe.value("hold");
                                    } catch (Throwable failure) {
                                        heldResult = failure.getClass().getName();
                                    } finally {
                                        callbackDone = true;
                                    }
                                },
                                "stability-held-business-call")
                        .start();
                break;
            case "stability-release-callback":
                callback.countDown();
                break;
            case "stability-release-task":
                task.countDown();
                break;
            case "stability-throw":
                Bundle error = new Bundle();
                try {
                    error.putString("value", Probe.value("throw"));
                } catch (Throwable failure) {
                    error.putString("exception", failure.getClass().getName());
                }
                return error;
            case "stability-gc":
                System.gc();
                System.runFinalization();
                System.gc();
                break;
            case "stability-state":
                break;
            default:
                throw new IllegalArgumentException("Unknown observation");
        }
        Bundle result = new Bundle();
        result.putBoolean("callbackEntered", callbackEntered);
        result.putBoolean("taskEntered", taskEntered);
        result.putBoolean("callbackDone", callbackDone);
        result.putString("heldResult", heldResult);
        result.putInt("closed", closed.get());
        result.putInt("stopped", stopped.get());
        result.putInt("queued", queued.get());
        result.putInt("interrupted", interrupted.get());
        synchronized (StabilityProbe.class) {
            result.putInt("loaders", loaders.size());
            int live = 0;
            for (WeakReference<ClassLoader> loader : loaders) if (loader.get() != null) live++;
            result.putInt("liveLoaders", live);
        }
        return result;
    }
}
