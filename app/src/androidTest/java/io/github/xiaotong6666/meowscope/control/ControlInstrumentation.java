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
import android.util.Log;
import io.github.xiaotong6666.meowscope.protocol.*;
import io.github.xiaotong6666.meowscope.test.R;
import java.io.*;
import java.util.*;

/** Runs in the controller UID, against a separately launched target process. */
public final class ControlInstrumentation extends Instrumentation {
    private static final String PKG = MODULE + ".testtarget";
    private static final Uri CONTROL = Uri.parse("content://" + AUTHORITY),
            PROBE = Uri.parse("content://" + PKG + ".deployment");
    private String phase, run;
    private Bundle helperArguments;
    private int checks;
    private String scopePackage = PKG;
    private Bundle artifact, target;
    private String lastSession;
    private final Set<String> traced = new HashSet<>();

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        helperArguments = new Bundle(args);
        phase = args.getString("phase", "seed");
        scopePackage = args.getString("scopePackage", PKG);
        start();
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private Bundle call(String method, String arg, Bundle input) {
        return getTargetContext().getContentResolver().call(CONTROL, method, arg, input);
    }

    private Bundle probe(String method) {
        return getTargetContext().getContentResolver().call(PROBE, method, null, null);
    }

    private String value() {
        return probe("value").getString("value");
    }

    private void code(Bundle result, String code) {
        check(code.equals(result.getString("code")), "Expected " + code + ", got " + result);
    }

    private Bundle waitTarget(String different) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        do {
            Bundle inventory = call("targets", null, null);
            ArrayList<Bundle> list = inventory.getParcelableArrayList("targets");
            if (list != null)
                for (Bundle b : list)
                    if (PKG.equals(b.getString("package"))
                            && !b.getString("instance").equals(different)) return b;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("No registered target: " + call("framework", null, null));
    }

    private Bundle execute(Bundle command) throws Exception {
        Bundle result = call("submit", null, command);
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (Arrays.asList("QUEUED", "RUNNING", "WAITING_FOR_TARGET").contains(result.getString("code"))
                && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(30);
            result = call("result", null, command);
        }
        return result;
    }

    private Bundle deploy(String id, long generation) throws Exception {
        Bundle command = command("DEPLOY", target.getString("instance"), id, generation);
        command.putAll(artifact);
        Bundle result = execute(command);
        code(result, "OK");
        check("ACTIVE".equals(result.getString("state")), "Deployment not active");
        lastSession = result.getString("sessionId");
        verifyTrace(lastSession);
        return result;
    }

    private void verifyTrace(String id) throws Exception {
        if (traced.contains(id)) return;
        Bundle query = new Bundle();
        query.putString("instance", target.getString("instance"));
        query.putInt("limit", 32);
        long cursor = 0;
        for (int page = 0; page < 8; page++) {
            query.putLong("cursor", cursor);
            Bundle result;
            long until = SystemClock.elapsedRealtime() + 5000;
            do {
                result = call("logs", null, query);
                if (!"WAITING_FOR_TARGET".equals(result.getString("code"))) break;
                Thread.sleep(30);
            } while (SystemClock.elapsedRealtime() < until);
            if (!"OK".equals(result.getString("code")))
                throw new AssertionError("Runtime trace unavailable: " + result);
            ArrayList<Bundle> lines = result.getParcelableArrayList("lines");
            if (lines == null || lines.isEmpty()) break;
            for (Bundle line : lines) {
                cursor = line.getLong("sequence");
                String text = line.getString("text", "");
                if (text.contains("session=" + id + " ") && text.endsWith(" ACTIVE")) {
                    check(true, "Authenticated runtime trace");
                    traced.add(id);
                    return;
                }
            }
        }
        throw new AssertionError("Missing authenticated target runtime ACTIVE trace for " + id);
    }

    private void stop(Bundle session) throws Exception {
        Bundle command = command(
                "STOP", target.getString("instance"), session.getString("scriptId"), session.getLong("generation"));
        command.putString("sessionId", session.getString("sessionId"));
        code(execute(command), "OK");
        Bundle query = new Bundle(session);
        query.putString("instance", target.getString("instance"));
        long deadline = SystemClock.elapsedRealtime() + 5000;
        Bundle status;
        do {
            status = call("status", null, query);
            if (status.getBoolean("complete")) break;
            Thread.sleep(30);
        } while (SystemClock.elapsedRealtime() < deadline);
        check(
                "STOPPED".equals(status.getString("state")) && status.getBoolean("complete"),
                "Stop did not drain: " + status);
    }

    private void seed() throws Exception {
        target = waitTarget(null);
        code(call("framework", null, null), "OK");
        code(call("scopeRemove", "", null), "BAD_REQUEST");
        code(call("scopeRemove", "invalid/package", null), "BAD_REQUEST");
        check(
                !target.getString("instance").isEmpty() && target.getInt("pid") != android.os.Process.myPid(),
                "Same-process test fallback");
        Bundle security = probe("security");
        check(security.getBoolean("endpointDenied"), "Target UID could call script endpoint");
        check(security.getBoolean("providerDenied"), "Target UID could issue controller commands");
        check(security.getBoolean("sdkProviderDenied"), "Target could spoof framework service delivery");
        try {
            Bundle forged = new Bundle(target);
            forged.putBinder("endpoint", new Binder());
            call("register", null, forged);
            throw new AssertionError("Forged target registered");
        } catch (SecurityException expected) {
            checks++;
        }
        Bundle missing = command("STOP", UUID.randomUUID().toString(), "deployment", 1);
        missing.putString("sessionId", UUID.randomUUID().toString());
        code(execute(missing), "TARGET_UNAVAILABLE");
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Baseline");
        Bundle firstCommand = command("DEPLOY", target.getString("instance"), "deployment", 1);
        firstCommand.putAll(artifact);
        Bundle first = execute(firstCommand);
        code(first, "OK");
        check(value().equals("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "IPC deploy did not Hook target");
        Bundle retry = execute(firstCommand);
        check(first.getString("sessionId").equals(retry.getString("sessionId")), "Retry created another session");
        Bundle conflict = new Bundle(firstCommand);
        conflict.putLong("generation", 2);
        code(execute(conflict), "REQUEST_CONFLICT");
        Bundle second = deploy("deployment", 2);
        check(value().equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Replacement stacked Hook");
        Bundle stale = command("STOP", target.getString("instance"), "deployment", 1);
        stale.putString("sessionId", first.getString("sessionId"));
        code(execute(stale), "STALE_SESSION");
        check(value().equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Stale stop changed new generation");
        Bundle invalid = command("DEPLOY", target.getString("instance"), "deployment", 3);
        invalid.putAll(artifact);
        invalid.putInt("size", artifact.getInt("size") + 1);
        code(execute(invalid), "INVALID_BUNDLE");
        check(value().equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Bad artifact replaced active Hook");
        Bundle badZip = command("DEPLOY", target.getString("instance"), "deployment", 3);
        badZip.putAll(ControlState.get(getTargetContext()).stage(new ByteArrayInputStream(new byte[] {1, 2, 3})));
        code(execute(badZip), "INVALID_BUNDLE");
        Bundle expired = new Bundle(firstCommand);
        expired.putString("requestId", UUID.randomUUID().toString());
        expired.putLong("deadline", SystemClock.elapsedRealtime() - 1);
        code(execute(expired), "BAD_REQUEST");
        Bundle invalidTypes = new Bundle(firstCommand);
        invalidTypes.putBinder("binder", new Binder());
        code(execute(invalidTypes), "BAD_REQUEST");
        stop(second);
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Stop did not restore original");
        code(call("result", null, firstCommand), "OK");
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Old request replay redeployed code");
        freezerTransport();
        Bundle failFirst = deploy("deployment-fail", 1);
        Bundle failCommand = command("DEPLOY", target.getString("instance"), "deployment-fail", 2);
        failCommand.putAll(artifact);
        Bundle failed = execute(failCommand);
        code(failed, "DEPLOY_FAILED");
        check(value().equals("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Failed deployment displaced current session");
        stop(failFirst);
        Bundle explosive = command("DEPLOY", target.getString("instance"), "deployment-explosive", 1);
        explosive.putAll(artifact);
        Bundle failure = execute(explosive);
        code(failure, "DEPLOY_FAILED");
        check(failure.getString("message").endsWith("ExplosiveException"), "Unsafe/missing exception diagnosis");
        Bundle bundleHook = deploy("deployment-bundle", 1);
        check("USER_BUNDLE_HOOK".equals(probe("bundle").getString("value")), "Business Bundle Hook missing");
        Bundle bundleStatus = new Bundle(bundleHook);
        bundleStatus.putString("instance", target.getString("instance"));
        code(call("status", null, bundleStatus), "OK");
        Bundle bundleLogs = new Bundle(target);
        bundleLogs.putLong("cursor", 0);
        bundleLogs.putInt("limit", 1);
        code(call("logs", null, bundleLogs), "OK");
        stop(bundleHook);
        check("BUSINESS".equals(probe("bundle").getString("value")), "System Bundle Hook survived stop");
        Bundle logs = new Bundle(target);
        logs.putInt("limit", 32);
        logs.putLong("cursor", 0);
        Bundle lines = call("logs", null, logs);
        code(lines, "OK");
        check(
                lines.getParcelableArrayList("lines").size() > 0 && lines.getLong("latest") > 0,
                "No returned script logs");
        logs.putLong("cursor", lines.getLong("latest"));
        check(call("logs", null, logs).getParcelableArrayList("lines").isEmpty(), "Log cursor repeated lines");
        if (PKG.equals(scopePackage)) {
            try {
                getTargetContext().getPackageManager().getPackageInfo(MODULE + ".secondary", 0);
                scopePackage = MODULE + ".secondary";
            } catch (android.content.pm.PackageManager.NameNotFoundException legacySnapshot) {
                /* Optional legacy fixture. */
            }
        }
        if (!PKG.equals(scopePackage)) scopeRemoval(scopePackage);
        scopeDecision(false);
        scopeDecision(true);
        queueAndStopDuringStart();
        Bundle active = deploy("deployment", 4);
        check(value().equals("g4[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Reconnect fixture missing");
        getTargetContext()
                .getSharedPreferences("deployment-acceptance", 0)
                .edit()
                .putString("instance", target.getString("instance"))
                .putString("sessionId", active.getString("sessionId"))
                .putString("run", run)
                .commit();
    }

    private android.view.accessibility.AccessibilityNodeInfo find(
            android.view.accessibility.AccessibilityNodeInfo root, String text) {
        if (root == null) return null;
        if (root.getText() != null && text.equalsIgnoreCase(root.getText().toString())) return root;
        for (int i = 0; i < root.getChildCount(); i++) {
            var result = find(root.getChild(i), text);
            if (result != null) return result;
        }
        return null;
    }

    private android.view.accessibility.AccessibilityNodeInfo scopeContent(
            android.view.accessibility.AccessibilityNodeInfo node) {
        if (node == null) return null;
        String text = node.getText() == null ? "" : node.getText().toString().trim();
        boolean chinese = text.startsWith(getContext().getString(R.string.scope_user_zh))
                && (text.endsWith(getContext().getString(R.string.scope_suffix_zh, MODULE, scopePackage))
                        || text.endsWith(
                                getContext().getString(R.string.scope_suffix_zh, MODULE, "[" + scopePackage + "]")));
        boolean english = text.startsWith(MODULE + " on user ")
                && (text.endsWith(" requests to add " + scopePackage + " to its scope.")
                        || text.endsWith(" requests to add [" + scopePackage + "] to its scope."));
        if (chinese || english) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            var found = scopeContent(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }

    private void notificationAction(boolean approve) throws Exception {
        var automation = getUiAutomation();
        var serviceInfo = automation.getServiceInfo();
        serviceInfo.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        automation.setServiceInfo(serviceInfo);
        // Wake only; never dismiss a credential-protected keyguard or change the user's sleep policy.
        try (var fd = automation.executeShellCommand("input keyevent KEYCODE_WAKEUP")) {}
        try (var fd = automation.executeShellCommand("cmd statusbar expand-notifications")) {}
        automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
        // On a cold-boot AVD SystemUI may expose the notification only after ten seconds.
        long deadline = SystemClock.elapsedRealtime() + 20000;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = automation.getRootInActiveWindow();
            if (root == null) {
                Thread.sleep(150);
                continue;
            }
            var content = scopeContent(root);
            android.view.accessibility.AccessibilityNodeInfo row = null;
            if (content != null) {
                var candidate = content;
                while (candidate != null) {
                    String id = candidate.getViewIdResourceName();
                    var parent = candidate.getParent();
                    String parentId = parent == null ? null : parent.getViewIdResourceName();
                    boolean namedRow = id != null && id.endsWith(":id/expandableNotificationRow");
                    boolean rowBoundary = parentId != null
                            && (parentId.endsWith(":id/notification_children_container")
                                    || parentId.endsWith(":id/notification_stack_scroller"));
                    if (namedRow || rowBoundary) {
                        // A whole notification group is not an action owner. Its child row must be found instead.
                        if (candidate
                                .findAccessibilityNodeInfosByViewId(
                                        "com.android.systemui:id/notification_children_container")
                                .isEmpty()) {
                            row = candidate;
                            break;
                        }
                    }
                    candidate = parent;
                }
            }
            if (row != null && scopeContent(row) != null) {
                var action = find(row, getContext().getString(approve ? R.string.allow_zh : R.string.deny_zh));
                if (action == null) action = find(row, approve ? "Approve" : "Deny");
                if (action == null) action = find(row, approve ? "Allow" : "Reject");
                if (action != null && action.isVisibleToUser()) {
                    var click = action;
                    while (!click.isClickable() && !click.equals(row) && click.getParent() != null)
                        click = click.getParent();
                    if (click.isClickable()
                            && click.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                        return;
                }
                for (var expand : row.findAccessibilityNodeInfosByViewId("android:id/expand_button")) {
                    String description = String.valueOf(expand.getContentDescription());
                    if (description.contains(getContext().getString(R.string.expand_zh))
                            || description.toLowerCase(java.util.Locale.ROOT).contains("expand"))
                        expand.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                }
                row.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_EXPAND);
            }
            // Collapsed groups may hide child body text. Expand only framework/LSPosed groups;
            // an authorization action still requires the exact issuer, requested package and smallest child row above.
            for (var expand : root.findAccessibilityNodeInfosByViewId("android:id/expand_button")) {
                String description = String.valueOf(expand.getContentDescription());
                boolean closed = description.contains(getContext().getString(R.string.expand_zh))
                        || description.toLowerCase(java.util.Locale.ROOT).contains("expand");
                if (!closed) continue;
                var group = expand.getParent();
                for (int level = 0; group != null && level < 5; level++, group = group.getParent()) {
                    String id = group.getViewIdResourceName();
                    if (id != null && id.endsWith(":id/notification_stack_scroller")) break;
                    boolean frameworkGroup = find(group, "LSPosed") != null
                            || find(group, "Vector") != null // Actual upstream notification label.
                            || find(group, getContext().getString(R.string.system_zh)) != null
                            || find(group, getContext().getString(R.string.system_compact_zh)) != null
                            || find(group, "Android System") != null;
                    if (frameworkGroup) {
                        expand.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                        break;
                    }
                }
            }
            Thread.sleep(150);
        }
        throw new AssertionError("Scope notification action unavailable for " + MODULE + " -> " + scopePackage);
    }

    private void scopeDecision(boolean approve) throws Exception {
        boolean before =
                call("framework", null, null).getStringArrayList("scope").contains(scopePackage);
        Log.i(
                "meowscope-DEPLOYMENT",
                "SCOPE_REQUEST run=" + run + " requestedPkg=" + scopePackage + " beforeAuthorized=" + before
                        + " wanted=" + (approve ? "APPROVED" : "DENIED"));
        Bundle request = call("scopeRequest", scopePackage, null);
        check(request.getString("requestId") != null, "No scope request ID: " + request);
        Thread.sleep(80);
        Bundle response = call("scopeResult", request.getString("requestId"), null);
        if ("PENDING".equals(response.getString("code"))) {
            try {
                notificationAction(approve);
            } catch (AssertionError missingUi) {
                response = call("scopeResult", request.getString("requestId"), null);
                if ("PENDING".equals(response.getString("code")))
                    throw new AssertionError("Scope UI unavailable; request=" + response, missingUi);
            }
        } else
            Log.i(
                    "meowscope-DEPLOYMENT",
                    "SCOPE_CALLBACK run=" + run + " immediate=" + response.getString("code") + " message="
                            + response.getString("message"));
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            response = call("scopeResult", request.getString("requestId"), null);
            if (!"PENDING".equals(response.getString("code"))) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        boolean after =
                call("framework", null, null).getStringArrayList("scope").contains(scopePackage);
        Log.i(
                "meowscope-DEPLOYMENT",
                "SCOPE_RESULT run=" + run + " requestedPkg=" + scopePackage + " afterAuthorized=" + after + " result="
                        + response.getString("code") + " message=" + response.getString("message"));
        code(response, approve ? "APPROVED" : "DENIED");
        try (var fd = getUiAutomation().executeShellCommand("cmd statusbar collapse")) {}
    }

    private void queueAndStopDuringStart() throws Exception {
        probe("reset");
        Bundle blocked = command("DEPLOY", target.getString("instance"), "deployment-block", 1);
        blocked.putAll(artifact);
        check(
                Arrays.asList("QUEUED", "RUNNING", "WAITING_FOR_TARGET")
                        .contains(call("submit", null, blocked).getString("code")),
                "Blocking start not accepted");
        Bundle pending = null;
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (SystemClock.elapsedRealtime() < deadline) {
            pending = call("result", null, blocked);
            if (pending.getString("sessionId") != null && probe("entered").getBoolean("entered")) break;
            Thread.sleep(30);
        }
        check(pending != null && "LOADING".equals(pending.getString("state")), "No pending session identity");
        Bundle wrongSession = new Bundle(target);
        wrongSession.putString("scriptId", "deployment-block");
        wrongSession.putString("sessionId", UUID.randomUUID().toString());
        wrongSession.putLong("generation", 1);
        code(call("status", null, wrongSession), "UNKNOWN_SESSION");
        Bundle stop = command("STOP", target.getString("instance"), "deployment-block", 1);
        stop.putString("sessionId", pending.getString("sessionId"));
        Bundle stopping = execute(stop);
        code(stopping, "OK");
        check(
                "STOPPING".equals(stopping.getString("state")) && !stopping.getBoolean("complete"),
                "Stop blocked behind onStart or claimed cleanup");
        List<Bundle> queued = new ArrayList<>();
        int busy = 0;
        try {
            for (int i = 0; i < 18; i++) {
                Bundle next = command("DEPLOY", target.getString("instance"), "queue", i + 1);
                next.putAll(artifact);
                next.putLong("deadline", SystemClock.elapsedRealtime() + 1200);
                Bundle response = call("submit", null, next);
                if ("BUSY".equals(response.getString("code"))) busy++;
                else queued.add(next);
            }
            check(busy > 0, "Unbounded command queue");
            Thread.sleep(1400);
        } finally {
            probe("release");
        }
        code(execute(blocked), "DEPLOY_FAILED");
        for (Bundle next : queued) code(call("result", null, next), "EXPIRED");
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Stopped/expired command installed Hook");
    }

    private void reconnect() throws Exception {
        var saved = getTargetContext().getSharedPreferences("deployment-acceptance", 0);
        String old = saved.getString("instance", null);
        target = waitTarget(null);
        check(old != null && old.equals(target.getString("instance")), "Controller restart lost live target identity");
        check(value().equals("g4[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Controller death was treated as script stop");
        Bundle session = new Bundle();
        session.putString("scriptId", "deployment");
        session.putString("sessionId", saved.getString("sessionId", null));
        session.putLong("generation", 4);
        stop(session);
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Reconnected stop failed");
        probe("die");
        Thread.sleep(500);
        Bundle stale = command("STOP", old, "deployment", 4);
        stale.putString("sessionId", session.getString("sessionId"));
        code(execute(stale), "TARGET_UNAVAILABLE");
        // The fixture restart is a test-driver action, not a background launch feature of the product.
        // Some OEMs silently suppress Context.startActivity from an instrumentation-only controller process.
        String restarted = shell("am start -W -n " + PKG + "/" + PKG + ".MainActivity");
        check(
                restarted.contains("Status: ok") && !restarted.contains("Error:"),
                "Explicit fixture restart failed: " + restarted);
        target = waitTarget(old);
        check(!old.equals(target.getString("instance")), "Target restart reused instance");
        code(execute(stale), "TARGET_UNAVAILABLE");
        Bundle fresh = deploy("deployment", 1);
        check(value().equals("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Fresh process generation not independent");
        stop(fresh);
        Bundle revokeActive = deploy("deployment", 2);
        check(value().equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Scope revoke fixture missing");
        boolean frozen = freezeBegin();
        try {
            if (frozen) {
                code(call("scopeRemove", PKG, null), "REVOKE_PENDING");
                check(isFrozen(), "Asynchronous scope revoke killed/unfroze target");
            }
        } finally {
            if (frozen) unfreeze();
        }
        scopeRemoval();
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Scope removal left active Hook");
        check(!call("framework", null, null).getStringArrayList("scope").contains(PKG), "Scope removal failed");
        code(execute(command("DEPLOY", target.getString("instance"), "deployment", 2)), "TARGET_UNAVAILABLE");
    }

    private void secondary() throws Exception {
        String pkg = MODULE + ".secondary";
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            ArrayList<Bundle> list = call("targets", null, null).getParcelableArrayList("targets");
            if (list != null)
                for (Bundle candidate : list) if (pkg.equals(candidate.getString("package"))) target = candidate;
            if (target != null) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        check(target != null, "Separate no-SDK target did not register");
        Uri observation = Uri.parse("content://" + pkg + ".observe");
        check(
                getTargetContext()
                        .getContentResolver()
                        .call(observation, "value", null, null)
                        .getString("value")
                        .equals("MEOWSCOPE_DEPLOYMENT_TARGETx"),
                "Secondary baseline");
        Bundle first = deploy("external-api", 1);
        check(
                getTargetContext()
                        .getContentResolver()
                        .call(observation, "value", null, null)
                        .getString("value")
                        .equals("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]"),
                "Generic package deployment did not Hook");
        Bundle second = deploy("external-api", 2);
        check(
                getTargetContext()
                        .getContentResolver()
                        .call(observation, "value", null, null)
                        .getString("value")
                        .equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"),
                "Generic package replacement stacked");
        check(
                !first.getString("sessionId").equals(second.getString("sessionId")),
                "Generic generation identity reused");
        stop(second);
        check(
                getTargetContext()
                        .getContentResolver()
                        .call(observation, "value", null, null)
                        .getString("value")
                        .equals("MEOWSCOPE_DEPLOYMENT_TARGETx"),
                "Generic target stop did not restore original");
    }

    private String shell(String command) throws Exception {
        try (InputStream input =
                new ParcelFileDescriptor.AutoCloseInputStream(getUiAutomation().executeShellCommand(command))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (out.size() + n > 65536) throw new AssertionError("Shell output too large");
                out.write(buffer, 0, n);
            }
            return out.toString(java.nio.charset.StandardCharsets.UTF_8.name()).trim();
        }
    }

    private boolean isFrozen() throws Exception {
        return "true".equals(shell("am isfrozen " + target.getInt("pid")));
    }

    private boolean freezeBegin() throws Exception {
        String available = shell("am isfrozen " + target.getInt("pid"));
        if (!"false".equals(available) && !"true".equals(available)) {
            check(Build.VERSION.SDK_INT < 36, "Expected deterministic freezer control on AVD");
            Log.i("meowscope-DEPLOYMENT", "FREEZER_TEST run=" + run + " unavailable on this platform");
            return false;
        }
        shell("am freeze --sticky " + target.getInt("pid"));
        long until = SystemClock.elapsedRealtime() + 3000;
        while (!isFrozen() && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        if (!isFrozen()) {
            if (Build.VERSION.SDK_INT >= 36) throw new AssertionError("AVD freezer did not engage");
            Log.i("meowscope-DEPLOYMENT", "FREEZER_TEST run=" + run + " shell freeze unsupported");
            return false;
        }
        checks++;
        return true;
    }

    private void unfreeze() throws Exception {
        shell("am unfreeze " + target.getInt("pid"));
        long until = SystemClock.elapsedRealtime() + 3000;
        while (isFrozen() && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        check(!isFrozen(), "Target did not thaw");
    }

    private void freezerTransport() throws Exception {
        Bundle active = deploy("deployment-freeze", 1);
        if (!freezeBegin()) {
            stop(active);
            return;
        }
        Bundle stop = command("STOP", target.getString("instance"), "deployment-freeze", 1);
        stop.putString("sessionId", active.getString("sessionId"));
        try {
            Bundle query = new Bundle(active);
            query.putString("instance", target.getString("instance"));
            code(call("status", null, query), "WAITING_FOR_TARGET");
            code(call("status", null, query), "WAITING_FOR_TARGET");
            Bundle logs = new Bundle(target);
            logs.putLong("cursor", 0);
            logs.putInt("limit", 1);
            code(call("logs", null, logs), "WAITING_FOR_TARGET");
            code(call("submit", null, stop), "WAITING_FOR_TARGET");
            code(call("result", null, stop), "WAITING_FOR_TARGET");
            check(isFrozen(), "One-way control killed frozen target");
        } finally {
            unfreeze();
        }
        code(execute(stop), "OK");
        Bundle query = new Bundle(active);
        query.putString("instance", target.getString("instance"));
        long until = SystemClock.elapsedRealtime() + 5000;
        Bundle status;
        do {
            status = call("status", null, query);
            if (status.getBoolean("complete")) break;
            Thread.sleep(30);
        } while (SystemClock.elapsedRealtime() < until);
        check("STOPPED".equals(status.getString("state")), "Frozen STOP did not finish after thaw");
        check(shell("pidof " + PKG).equals(String.valueOf(target.getInt("pid"))), "Frozen transport restarted target");
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Frozen STOP retained Hook");
        Log.i("meowscope-DEPLOYMENT", "FREEZER_TEST run=" + run + " one-way request/reply/thaw/stop PASS");
    }

    private void scopeRemoval() throws Exception {
        scopeRemoval(PKG);
    }

    private void scopeRemoval(String pkg) throws Exception {
        long until = SystemClock.elapsedRealtime() + 5000;
        Bundle result;
        do {
            result = call("scopeRemove", pkg, null);
            if (!"REVOKE_PENDING".equals(result.getString("code"))) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        code(result, "OK");
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        run = UUID.randomUUID().toString();
        try {
            if ("mcp-package-control".equals(phase)) {
                finish(
                        Activity.RESULT_OK,
                        io.github.xiaotong6666.meowscope.mcp.McpHarness.packageControl(this, helperArguments));
                return;
            }
            if ("mcp-cleanup".equals(phase)) {
                finish(
                        Activity.RESULT_OK,
                        io.github.xiaotong6666.meowscope.mcp.McpHarness.cleanup(this, helperArguments));
                return;
            }
            if ("mcp".equals(phase)) {
                finish(Activity.RESULT_OK, io.github.xiaotong6666.meowscope.mcp.McpHarness.run(this, helperArguments));
                return;
            }
            if ("artifact-upload".equals(phase)) {
                finish(Activity.RESULT_OK, ArtifactUploadHarness.run(this));
                return;
            }
            if ("module-lifecycle".equals(phase)) {
                finish(Activity.RESULT_OK, ModuleLifecycleHarness.run(this));
                return;
            }
            if ("flutter".equals(phase)) {
                finish(Activity.RESULT_OK, FlutterInteropHarness.run(this));
                return;
            }
            if ("dartplant".equals(phase)) {
                finish(Activity.RESULT_OK, LspApiHarness.dartPlant(this));
                return;
            }
            if ("lsp-api".equals(phase)) {
                finish(Activity.RESULT_OK, LspApiHarness.run(this));
                return;
            }
            if (phase != null && phase.startsWith("recovery-")) {
                finish(
                        Activity.RESULT_OK,
                        StartupDeploymentHarness.recovery(this, phase.substring("recovery-".length())));
                return;
            }
            if ("syscall".equals(phase)) {
                finish(Activity.RESULT_OK, SyscallTraceHarness.run(this));
                return;
            }
            if ("syscall-rejection".equals(phase)) {
                finish(Activity.RESULT_OK, SyscallTraceHarness.unsupported(this));
                return;
            }

            if ("multiprocess".equals(phase)) {
                finish(Activity.RESULT_OK, StartupDeploymentHarness.multiprocess(this));
                return;
            }
            if ("process-rejection".equals(phase)) {
                finish(Activity.RESULT_OK, StartupDeploymentHarness.processExtensionUnsupported(this));
                return;
            }
            if ("isolated".equals(phase) || "zygote-child".equals(phase)) {
                finish(
                        Activity.RESULT_OK,
                        StartupDeploymentHarness.isolated(
                                this,
                                "zygote-child".equals(phase),
                                Boolean.parseBoolean(helperArguments.getString("scopeWasAdded", "false"))));
                return;
            }

            if ("observation-rejection".equals(phase)) {
                finish(Activity.RESULT_OK, MethodObservationHarness.unsupported(this));
                return;
            }
            if ("observation".equals(phase)) {
                finish(Activity.RESULT_OK, MethodObservationHarness.run(this));
                return;
            }
            if ("startup-cleanup".equals(phase)) {
                finish(
                        Activity.RESULT_OK,
                        StartupDeploymentHarness.cleanup(this, helperArguments.getString("artifacts", "")));
                return;
            }
            if ("startup".equals(phase)) {
                finish(Activity.RESULT_OK, StartupDeploymentHarness.run(this));
                return;
            }

            if (phase.startsWith("stability-")) {
                finish(Activity.RESULT_OK, RuntimeStabilityHarness.run(this, phase));
                return;
            }
            if (phase.startsWith("compiler-")) {
                finish(
                        Activity.RESULT_OK,
                        io.github.xiaotong6666.meowscope.editor.CompilerProcessHarness.run(this, phase));
                return;
            }
            if (phase.startsWith("editor-")) {
                finish(Activity.RESULT_OK, EditorWorkflowHarness.run(this, phase));
                return;
            }
            if ("scope-handoff".equals(phase)) {
                finish(Activity.RESULT_OK, ScopeHandoffHarness.execute(this));
                return;
            }
            if ("registration-lifecycle".equals(phase)) {
                finish(Activity.RESULT_OK, RegistrationLifecycleHarness.run(this, helperArguments));
                return;
            }
            if ("native-update-delayed".equals(phase)) {
                finish(Activity.RESULT_OK, NativeUpdateDeviceHarness.delayed(this, helperArguments));
                return;
            }
            if ("native-update-probe".equals(phase)) {
                finish(Activity.RESULT_OK, NativeUpdateDeviceHarness.run(this));
                return;
            }
            if ("connection-review".equals(phase)) {
                finish(Activity.RESULT_OK, ConnectionReviewHarness.run(this, helperArguments));
                return;
            }
            if ("registration-diagnostics".equals(phase)) {
                finish(Activity.RESULT_OK, RegistrationDiagnosticsDeviceHarness.run(this, helperArguments));
                return;
            }
            if ("registration-recovery".equals(phase)) {
                finish(Activity.RESULT_OK, ScopeHandoffHarness.registrationRecovery(this));
                return;
            }
            if ("import-cancel".equals(phase) || "observe".equals(phase)) {
                Bundle helper = ImportCancellationInstrumentation.run(this, helperArguments);
                finish(Activity.RESULT_OK, helper);
                return;
            }
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (!"OK".equals(call("framework", null, null).getString("code"))
                    && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
            code(call("framework", null, null), "OK");
            if ("scopeCleanup".equals(phase)) {
                scopeRemoval(scopePackage);
                result.putString("stream", "INTEGRATION SCOPE CLEANUP PASS\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if ("scopeSetup".equals(phase)) {
                scopeDecision(true);
                String verdict = "DEPLOYMENT PASS phase=scopeSetup checks=" + checks + " run=" + run;
                result.putString("stream", verdict + "\n");
                Log.i("meowscope-DEPLOYMENT", verdict);
                finish(Activity.RESULT_OK, result);
                return;
            }
            try (InputStream in = getTargetContext().getAssets().open("deployment-hook.dexs")) {
                artifact = ControlState.get(getTargetContext()).stage(in);
            }
            if ("seed".equals(phase)) seed();
            else if ("reconnect".equals(phase)) reconnect();
            else if ("secondary".equals(phase)) secondary();
            else if ("ui-state".equals(phase)) {
                DeploymentUiHarness.Result ui = DeploymentUiHarness.run(this);
                checks += ui.checks;
                lastSession = ui.sessionId;
                target = new Bundle();
                target.putString("instance", ui.instance);
                Log.i("meowscope-DEPLOYMENT", ui.summary + " run=" + run);
            } else throw new IllegalArgumentException("Unknown acceptance phase");
            verifyTrace(lastSession);
            String verdict = "DEPLOYMENT PASS phase=" + phase + " checks=" + checks + " run=" + run + " session="
                    + lastSession + " instance=" + target.getString("instance") + " trace=verified";
            Log.i("meowscope-DEPLOYMENT", verdict);
            result.putString("stream", verdict + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "DEPLOYMENT FAIL phase=" + phase + " " + Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
