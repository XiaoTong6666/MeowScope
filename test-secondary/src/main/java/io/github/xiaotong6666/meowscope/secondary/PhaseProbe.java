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
import java.util.*;

/** Independent lifecycle evidence. No module SDK, injected bridge or fixture-only bootstrap. */
public final class PhaseProbe {
    private static final List<String> events = new ArrayList<>();
    private static int starts, stops, ready;
    private static boolean reloadWaiting, reloadReleased;
    private static boolean nativeSourceBeforeApplication;

    /** Test-only rendezvous: keep a lifecycle lease entered while the controller acknowledges STOP. */
    public static synchronized void awaitReloadRelease() throws InterruptedException {
        reloadReleased = false;
        reloadWaiting = true;
        long deadline = android.os.SystemClock.elapsedRealtime() + 15000;
        try {
            while (!reloadReleased) {
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new IllegalStateException("Reload barrier timed out");
                PhaseProbe.class.wait(remaining);
            }
        } finally {
            reloadWaiting = false;
        }
    }

    public static synchronized void releaseReload() {
        reloadReleased = true;
        PhaseProbe.class.notifyAll();
    }

    public static String phase(String name) {
        return "original";
    }

    public static native int firstJni();

    public static synchronized void mark(String name) {
        if (name.equals("application-constructor"))
            nativeSourceBeforeApplication = Boolean.getBoolean("meowscope.fixture.nativeSource");
        events.add(name + "=" + phase(name));
    }

    public static synchronized void jni() {
        events.add("jni=" + firstJni());
    }

    public static synchronized void started(long generation) {
        starts++;
        events.add("start=" + generation);
    }

    public static synchronized void stopped(long generation) {
        stops++;
        events.add("stop=" + generation);
    }

    public static synchronized void ready(String kind) {
        ready++;
        events.add("ready=" + kind);
    }

    public static synchronized Bundle snapshot() {
        Bundle result = new Bundle();
        result.putStringArrayList("events", new ArrayList<>(events));
        result.putInt("starts", starts);
        result.putInt("stops", stops);
        result.putInt("ready", ready);
        result.putBoolean("reloadWaiting", reloadWaiting);
        result.putBoolean("nativeSourceLoaded", Boolean.getBoolean("meowscope.fixture.nativeSource"));
        result.putBoolean("nativeSourceBeforeApplication", nativeSourceBeforeApplication);
        result.putString("nativeSourceLanguage", System.getProperty("meowscope.fixture.nativeLanguage", ""));
        result.putString("value", phase("query"));
        result.putInt("pid", android.os.Process.myPid());
        return result;
    }

    private PhaseProbe() {}
}
