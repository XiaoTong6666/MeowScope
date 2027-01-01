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

package io.github.xiaotong6666.meowscope.control;

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.ui.ComposeUi;
import io.github.xiaotong6666.meowscope.ui.UiNavigation;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/** Real Activity controls and separate-process fixtures, with no test deployment fallback. */
public final class DeploymentUiHarness {
    public static final class Result {
        public final int checks;
        public final String sessionId, instance, summary;

        private Result(int checks, String sessionId, String instance, boolean freezer) {
            this.checks = checks;
            this.sessionId = sessionId;
            this.instance = instance;
            this.summary = "DEPLOYMENT_UI_PENDING PASS checks=" + checks + " freezer=" + freezer;
        }
    }

    private static final String PACKAGE = MODULE + ".testtarget";
    private static final Uri CONTROL = Uri.parse("content://" + AUTHORITY);
    private static final Uri PROBE = Uri.parse("content://" + PACKAGE + ".deployment");
    private final Instrumentation instrumentation;
    private final Context context;
    private final SharedPreferences preferences;
    private final boolean freezerRequired;
    private ControlActivity activity;
    private Bundle target;
    private boolean frozen;
    private int checks;

    private DeploymentUiHarness(Instrumentation instrumentation, boolean freezerRequired) {
        this.instrumentation = instrumentation;
        this.context = instrumentation.getTargetContext();
        this.preferences = context.getSharedPreferences("ui-control", 0);
        this.freezerRequired = freezerRequired;
    }

    public static Result run(Instrumentation instrumentation) throws Exception {
        return run(instrumentation, Build.VERSION.SDK_INT >= 36);
    }

    public static Result run(Instrumentation instrumentation, boolean freezerRequired) throws Exception {
        return new DeploymentUiHarness(instrumentation, freezerRequired).run();
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private Bundle control(String method, Bundle arguments) {
        return context.getContentResolver().call(CONTROL, method, null, arguments);
    }

    private Bundle probe(String method) {
        if (frozen) throw new AssertionError("Do not make a synchronous provider call into the frozen target");
        return context.getContentResolver().call(PROBE, method, null, null);
    }

    private String value() {
        return probe("value").getString("value");
    }

    private Bundle waitTarget() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        do {
            Bundle inventory = control("targets", null);
            ArrayList<Bundle> targets = inventory.getParcelableArrayList("targets");
            if (targets != null) {
                for (Bundle item : targets)
                    if (PACKAGE.equals(item.getString("package")) && PACKAGE.equals(item.getString("process")))
                        return item;
            }
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("No primary test target ready for UI test");
    }

    private <T> T main(Callable<T> operation) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                result.set(operation.call());
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        Throwable error = failure.get();
        if (error instanceof Exception) throw (Exception) error;
        if (error instanceof Error) throw (Error) error;
        if (error != null) throw new AssertionError(error);
        return result.get();
    }

    private ComposeUi.Node button(String text) {
        return ComposeUi.button(activity, text);
    }

    private String visibleText() throws Exception {
        return main(() -> ComposeUi.text(activity));
    }

    /** Waits for the Activity's actual worker to restore the clicked control, not merely main-loop idle. */
    private void click(String text) throws Exception {
        var navigation = new UiNavigation(instrumentation);
        navigation.prepare(activity, text);
        main(() -> {
            var button = button(text);
            if (!button.isEnabled()) throw new AssertionError("UI operation still pending: " + text);
            if (!button.performClick()) throw new AssertionError("UI click not handled: " + text);
            return null;
        });
        Field busy = ControlActivity.class.getDeclaredField("actionBusy");
        busy.setAccessible(true);
        long deadline = SystemClock.elapsedRealtime() + 18000;
        while (main(() -> busy.getBoolean(activity))) {
            if (SystemClock.elapsedRealtime() >= deadline)
                throw new AssertionError("UI worker did not return: " + text + " text=" + visibleText());
            Thread.sleep(30);
        }
        navigation.settle();
    }

    private void prepareActivity() throws Exception {
        // This phase starts with a fresh fixture process. Preserve imported-artifact data, but no
        // preceding test's unresolved command may stand in for the UI interactions under test.
        SharedPreferences.Editor edit = preferences.edit().putString("selectedScriptId", "deployment-fail");
        for (String prefix : new String[] {"pending.", "latest."}) {
            for (String key : preferences.getAll().keySet()) if (key.startsWith(prefix)) edit.remove(key);
        }
        check(edit.commit(), "Could not prepare isolated UI session preferences");
        check(
                preferences.getLong("highWater." + target.getString("instance") + ".deployment-fail", 0) == 0,
                "UI fixture process was not fresh");
        Intent intent = new Intent(context, ControlActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = (ControlActivity) instrumentation.startActivitySync(intent);
        click(context.getString(R.string.refresh_targets));
        var navigation = new UiNavigation(instrumentation);
        navigation.select(activity, "target-picker", PACKAGE + " / " + target.getInt("pid"));
        navigation.prepare(activity, context.getString(R.string.deploy_selected));
        main(() -> {
            ComposeUi.tag(activity, "script-id").setText("deployment-fail");
            return null;
        });
        navigation.settle();
    }

    private String shell(String command) throws Exception {
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.getUiAutomation().executeShellCommand(command))) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > 65536 - output.size()) throw new AssertionError("Unbounded shell output");
                output.write(buffer, 0, count);
            }
            return output.toString(java.nio.charset.StandardCharsets.UTF_8.name())
                    .trim();
        }
    }

    private boolean freeze() throws Exception {
        int pid = target.getInt("pid");
        String available = shell("am isfrozen " + pid);
        if (!"true".equals(available) && !"false".equals(available)) {
            if (freezerRequired) throw new AssertionError("Deterministic per-process freezer is unavailable");
            return false;
        }
        shell("am freeze --sticky " + pid);
        frozen = true; // finally must thaw even if state verification fails.
        long deadline = SystemClock.elapsedRealtime() + 3000;
        while (!"true".equals(shell("am isfrozen " + pid)) && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(30);
        if (!"true".equals(shell("am isfrozen " + pid))) {
            thaw();
            if (freezerRequired) throw new AssertionError("Per-process freezer did not engage");
            return false;
        }
        checks++;
        return true;
    }

    private void thaw() throws Exception {
        if (!frozen) return;
        int pid = target.getInt("pid");
        shell("am unfreeze " + pid);
        long deadline = SystemClock.elapsedRealtime() + 3000;
        while ("true".equals(shell("am isfrozen " + pid)) && SystemClock.elapsedRealtime() < deadline) Thread.sleep(30);
        if ("true".equals(shell("am isfrozen " + pid))) throw new AssertionError("Target remained frozen");
        frozen = false;
        checks++;
    }

    private void healthyUnchanged(String session) {
        check(
                session.equals(preferences.getString("latest.sessionId", null)),
                "Pending operation replaced latest healthy session");
        check(
                "deployment-fail".equals(preferences.getString("latest.scriptId", null)),
                "Healthy script identity changed");
        check(
                target.getString("instance").equals(preferences.getString("latest.instance", null)),
                "Healthy target identity changed");
        check(preferences.getLong("latest.generation", 0) == 1, "Pending generation replaced healthy generation");
    }

    private void waitEntered() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (!probe("entered").getBoolean("entered") && SystemClock.elapsedRealtime() < deadline) Thread.sleep(30);
        check(probe("entered").getBoolean("entered"), "Delayed generation never entered onStart");
    }

    private void waitPendingSession() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            click(context.getString(R.string.check_script));
            if (preferences.getString("pending.sessionId", null) != null) return;
            Thread.sleep(30);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("UI did not retain RUNNING pending session identity: " + visibleText());
    }

    private void waitPendingCleared() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (preferences.contains("pending.requestId") && SystemClock.elapsedRealtime() < deadline) {
            click(context.getString(R.string.check_script));
            Thread.sleep(30);
        }
        check(
                !preferences.contains("pending.requestId"),
                "UI did not observe terminal command acknowledgement: " + visibleText());
    }

    private void cleanupHealthy(String healthy) {
        if (healthy == null) return;
        try {
            Bundle stop = command("STOP", target.getString("instance"), "deployment-fail", 1);
            stop.putString("sessionId", healthy);
            Bundle response = control("submit", stop);
            long deadline = SystemClock.elapsedRealtime() + 1000;
            while (Arrays.asList("QUEUED", "RUNNING", "WAITING_FOR_TARGET").contains(response.getString("code"))
                    && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(30);
                response = control("result", stop);
            }
            // A stale/unknown session means our own exact identity is already gone; never fall
            // back to whichever script generation happens to be current.
        } catch (Exception failure) {
            android.util.Log.w("meowscope-DEPLOYMENT", "UI fixture cleanup was not confirmed", failure);
        }
    }

    private Result run() throws Exception {
        target = waitTarget();
        check(target.getInt("pid") != android.os.Process.myPid(), "UI test target must be a separate process");
        check("MEOWSCOPE_DEPLOYMENT_TARGETx".equals(value()), "UI fixture target still has an active preceding Hook");
        String healthy = null;
        boolean usedFreezer = false;
        try {
            prepareActivity();
            click(context.getString(R.string.deploy_example));
            waitPendingCleared();
            healthy = preferences.getString("latest.sessionId", null);
            check(healthy != null, "UI did not publish a healthy generation-1 session");
            check("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]".equals(value()), "Actual cross-process generation-1 Hook missing");
            healthyUnchanged(healthy);
            probe("delayFailure");
            usedFreezer = freeze();
            click(context.getString(R.string.deploy_example));
            String deploymentRequest = preferences.getString("pending.requestId", null);
            check(deploymentRequest != null, "UI lost generation-2 request identity");
            check("DEPLOY".equals(preferences.getString("pending.action", null)), "Wrong pending action");
            check(preferences.getLong("pending.generation", 0) == 2, "Wrong pending deployment generation");
            healthyUnchanged(healthy);
            if (usedFreezer) {
                check(
                        preferences.getString("pending.sessionId", null) == null,
                        "Frozen target claimed a known session before responding");
                check(
                        visibleText().contains(context.getString(R.string.waiting_for_target)),
                        "Frozen deployment was shown as completed");
                click(context.getString(R.string.stop_script));
                check(
                        deploymentRequest.equals(preferences.getString("pending.requestId", null)),
                        "Unknown deployment STOP overwrote its requestId");
                check(
                        "DEPLOY".equals(preferences.getString("pending.action", null)),
                        "Unknown deployment STOP changed its action");
                healthyUnchanged(healthy);
                thaw();
            }
            waitEntered();
            waitPendingSession();
            String pendingSession = preferences.getString("pending.sessionId", null);
            check(!healthy.equals(pendingSession), "RUNNING deployment reused old healthy identity");
            check(
                    deploymentRequest.equals(preferences.getString("pending.requestId", null)),
                    "RUNNING identity changed deployment request");
            check("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]".equals(value()), "Blocked generation displaced old healthy Hook");
            healthyUnchanged(healthy);
            boolean stopFrozen = freeze();
            click(context.getString(R.string.stop_script));
            if (stopFrozen) {
                check(
                        "STOP".equals(preferences.getString("pending.action", null)),
                        "Known pending session was not stopped precisely");
                check(
                        pendingSession.equals(preferences.getString("pending.sessionId", null)),
                        "STOP targeted old healthy instead of RUNNING session");
                check(preferences.getLong("pending.generation", 0) == 2, "STOP used old generation");
                String stopRequest = preferences.getString("pending.requestId", null);
                check(
                        stopRequest != null && !stopRequest.equals(deploymentRequest),
                        "STOP did not have a distinct request identity");
                click(context.getString(R.string.stop_script));
                check(
                        stopRequest.equals(preferences.getString("pending.requestId", null)),
                        "Repeated STOP replaced its unconfirmed request");
                healthyUnchanged(healthy);
                thaw();
            }
            waitPendingCleared();
            probe("release");
            long failedDeadline = SystemClock.elapsedRealtime() + 5000;
            Bundle failedQuery = new Bundle();
            failedQuery.putString("instance", target.getString("instance"));
            failedQuery.putString("scriptId", "deployment-fail");
            failedQuery.putString("sessionId", pendingSession);
            failedQuery.putLong("generation", 2);
            Bundle failed;
            do {
                failed = control("status", failedQuery);
                if (failed.getBoolean("complete")) break;
                Thread.sleep(30);
            } while (SystemClock.elapsedRealtime() < failedDeadline);
            check(
                    failed.getBoolean("complete") && "FAILED".equals(failed.getString("state")),
                    "Stopped delayed failure did not drain");
            healthyUnchanged(healthy);
            check("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]".equals(value()), "Failed generation lost the old healthy Hook");
            click(context.getString(R.string.stop_script));
            waitPendingCleared();
            long stoppedDeadline = SystemClock.elapsedRealtime() + 5000;
            do {
                click(context.getString(R.string.check_script));
                if (visibleText().contains(context.getString(R.string.script_state, "STOPPED"))) break;
                Thread.sleep(30);
            } while (SystemClock.elapsedRealtime() < stoppedDeadline);
            check(
                    visibleText().contains(context.getString(R.string.script_state, "STOPPED")),
                    "UI could not stop its retained healthy session");
            check("MEOWSCOPE_DEPLOYMENT_TARGETx".equals(value()), "Old healthy Hook survived exact UI stop");
            return new Result(checks, healthy, target.getString("instance"), usedFreezer);
        } finally {
            try {
                thaw();
            } finally {
                try {
                    probe("release");
                    probe("reset");
                    cleanupHealthy(healthy);
                } finally {
                    if (activity != null)
                        main(() -> {
                            activity.finish();
                            return null;
                        });
                }
            }
        }
    }
}
