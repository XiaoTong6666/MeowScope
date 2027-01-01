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

import android.app.Instrumentation;
import android.content.Context;
import android.os.*;
import java.io.*;
import java.util.*;
import org.json.JSONObject;

/** External ARM64 Flutter fixture: DartPlant owns its VM adapter and uses the actual LSP v2 pointers. */
final class FlutterInteropHarness {
    private static final String PKG = "dev.dartplant.dartplant_fixture.meowscope";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private final String id = "flutter-" + UUID.randomUUID();
    private Bundle artifact, target, active;
    private boolean armed, ownedUpload;
    private int checks;
    private int fixturePid;
    private String nativeLog = "";
    private final JSONObject evidence = new JSONObject();

    private FlutterInteropHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
    }

    private void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
        checks++;
    }

    private io.github.libxposed.service.XposedService service() throws Exception {
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (io.github.libxposed.service.XposedService) field.get(control);
    }

    @android.annotation.TargetApi(31)
    private String shell(String command) throws Exception {
        String marker = "__INTEGRATION_FLUTTER_" + UUID.randomUUID().toString().replace("-", "");
        ParcelFileDescriptor[] pipes = instrumentation.getUiAutomation().executeShellCommandRw("sh");
        try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]);
                InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
            output.write(
                    (command + " && echo " + marker + "\nexit\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.close();
            String result = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (!result.contains(marker)) throw new AssertionError("Fixture shell command failed: " + command);
            return result.substring(0, result.lastIndexOf(marker));
        }
    }

    private Bundle awaitTarget(int expectedPid) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 20000;
        do {
            if (service() != null) {
                control.pulse();
                for (Bundle candidate : control.inventory().<Bundle>getParcelableArrayList("targets"))
                    if (PKG.equals(candidate.getString("package"))
                            && PKG.equals(candidate.getString("process"))
                            && candidate.getInt("pid") == expectedPid) return candidate;
            }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Flutter target did not register");
    }

    private static JSONObject event(String logs, String kind, String name) throws Exception {
        JSONObject found = null;
        for (String line : logs.split("\\R")) {
            int marker = line.indexOf("DARTPLANT_CI ");
            if (marker < 0) continue;
            JSONObject object = new JSONObject(line.substring(marker + "DARTPLANT_CI ".length()));
            if (kind.equals(object.optString("event")) && (name == null || name.equals(object.optString("name"))))
                found = object;
        }
        return found;
    }

    private static String logsForRun(String logs, String scriptId) {
        int marker = logs.indexOf("DARTPLANT_DEPLOYMENT_RUN script=" + scriptId + ";");
        return marker < 0 ? "" : logs.substring(marker);
    }

    private JSONObject passedScenario(String name) throws Exception {
        JSONObject result = event(nativeLog, "scenario", name);
        check(result != null && "pass".equals(result.optString("state")), "Flutter scenario " + name + ": " + result);
        evidence.put(name, result);
        return result;
    }

    private void nativeEvidence(String marker) {
        check(nativeLog.contains(marker), "Missing native evidence: " + marker);
    }

    private void verifyScenarios() throws Exception {
        JSONObject main = passedScenario("external_module");
        check(main.getInt("java_value") == 107 && main.getInt("bootstrap") == 1, "Java/owner bootstrap failed");
        check(
                main.getInt("dart_result") == 115
                        && main.getInt("unhooked_result") == 5
                        && main.getInt("rebound_result") == 115,
                "Dart result rewrite/unhook/rebind failed");
        check(main.getInt("dart_enter") == 1 && main.getInt("dart_leave") == 1, "Initial callback pairing failed");
        check(
                main.getLong("counts_before_retire") == main.getLong("idle_counts"),
                "Callbacks continued after retirement");
        nativeEvidence("event=result_rewrite, state=pass, before=5, after=115, proof=result_only");
        nativeEvidence("rewrite_failures=0");

        JSONObject nulls = passedScenario("external_null_semantics");
        check(nulls.getBoolean("canonical_null") && nulls.getBoolean("rewritten_null"), "Null results differ");
        JSONObject bools = passedScenario("external_bool_semantics");
        check(
                bools.getBoolean("first_input") == bools.getBoolean("first_result")
                        && bools.getBoolean("second_input") == bools.getBoolean("second_result"),
                "Bool results differ");
        nativeEvidence(
                "event=semantic_probe, state=pass, null_enter=2, null_leave=2, null_override=1, null_failures=0, bool_true=1, bool_false=1, bool_failures=0");

        JSONObject exception = passedScenario("external_exception");
        check(exception.getInt("caught") == 2 && exception.getInt("native") == 1, "Dart exception was not caught");
        nativeEvidence(
                "event=exception_probe, state=pass, enter=1, leave=0, unwind=1, phase_safe=1, object_api_available=0, hook_idle=1");
        JSONObject root = passedScenario("external_object_root_gc");
        check(
                root.getBoolean("strong_root_alive")
                        && root.getInt("first_value") == 38
                        && root.getInt("second_value") == 39,
                "Strong object root did not survive GC");
        nativeEvidence("event=object_root_probe, state=pass, leave=2, failures=0, alive=1");
        // Record movement independently: keeping a root alive does not require this GC to move it.
        evidence.put("objectRootRelocated", root.getBoolean("root_address_changed"));
        passedScenario("external_generic_closure");
        passedScenario("external_generic_gc");
        nativeEvidence("event=typeargs_callback, state=pass, require_relocation=0");
        nativeEvidence("event=typeargs_callback, state=pass, require_relocation=1");
        nativeEvidence("parameter_relocated=1");
        nativeEvidence("event=typeargs_probe, state=pass, enter=1, failures=0, require_relocation=0");
        nativeEvidence("event=typeargs_probe, state=pass, enter=1, failures=0, require_relocation=1");
        check(nativeLog.split("type_args=1, named=2", -1).length >= 3, "ArgumentsDescriptor proof missing");

        JSONObject closure = passedScenario("external_closure_receiver");
        check(
                closure.getInt("install") == 0 && closure.getInt("value") == 78 && closure.getInt("probe") == 1,
                "Closure receiver behavior differs");
        nativeEvidence("event=closure_probe, state=pass, enter=1, failures=0, active=1");
        JSONObject ordinary = passedScenario("external_ordinary_aot");
        check(
                ordinary.getInt("install") == 0
                        && ordinary.getDouble("direct") == 16.125
                        && ordinary.getDouble("after_shared") == 6.25
                        && ordinary.getInt("probe") == 1,
                "Ordinary AOT/shared-code behavior differs");
        nativeEvidence("event=ordinary_probe, state=pass, enter=1, leave=1, observer=1, failures=0, cleanup=1");
        JSONObject shared = passedScenario("external_late_shared");
        check(
                shared.getInt("transition") == 1 && shared.getDouble("typed_after_shared") == 6.25,
                "Shared-code transition retained typed mutation");
        nativeEvidence("event=ordinary_mark_shared, state=pass");

        JSONObject p6 = passedScenario("external_p6_abi");
        check(p6.getInt("install") == 0 && p6.getInt("probe") == 1, "P6 native corpus failed");
        check(
                p6.getLong("int64_before") == 1000000000000000007L && p6.getLong("int64_after") == 3000000010000000113L,
                "P6 int64 differs");
        check(
                p6.getDouble("stack_before") == 108.0 && p6.getDouble("stack_after") == 1146.0,
                "P6 stack arguments differ");
        check(
                p6.getDouble("odd_before") == 91.0 && p6.getDouble("odd_after") == 217.0,
                "P6 odd stack arguments differ");
        check(
                p6.getInt("throw_path") == 2
                        && p6.getDouble("throw_before") == 108.0
                        && p6.getDouble("throw_after") == 125.0,
                "P6 exception path differs");
        check(p6.getInt("forced_before") == 34 && p6.getInt("forced_after") == 65, "P6 forced stack differs");
        check(
                p6.getInt("pair_before_first") == 21
                        && p6.getInt("pair_before_second") == 22
                        && p6.getInt("pair_after_first") == 32
                        && p6.getInt("pair_after_second") == 31,
                "P6 pair result differs");
        check(p6.getBoolean("object_pair_first") && p6.getBoolean("object_pair_second"), "P6 object pair differs");
        nativeEvidence("event=p6_probe, state=pass");
        nativeEvidence("exception_object=1");
        nativeEvidence("moving_pair=1");

        JSONObject deferred = passedScenario("external_deferred_lifecycle");
        check(
                deferred.getInt("refresh") == 1
                        && deferred.getInt("value") == 42
                        && deferred.getInt("post_refresh_hook") == 115
                        && deferred.getBoolean("mapping_retained"),
                "Deferred refresh failed");
        nativeEvidence("event=deferred_lifecycle, state=pass");
        nativeEvidence("event=changed_slotless_reject, state=pass");
        nativeEvidence("event=transition, state=pass");
        nativeEvidence("event=artifact_revalidate, state=pass");

        JSONObject owners = passedScenario("external_owner_lifecycle");
        check(
                owners.getLong("first_engine") > 0 && owners.getLong("second_engine") > owners.getLong("first_engine"),
                "Engine incarnation did not advance");
        check(
                owners.getInt("b_value") == 5
                        && owners.getInt("b2_value") == 5
                        && owners.getInt("a_after_b") == 115
                        && owners.getInt("a_after_b2") == 115,
                "Hooks crossed Flutter owners");
        check(
                owners.getLong("b2_counts") == owners.getLong("a_after_b_counts")
                        && owners.getLong("a_after_b_counts") == owners.getLong("b_counts") + 0x100000001L
                        && owners.getLong("a_after_b2_counts") == owners.getLong("b2_counts") + 0x100000001L,
                "Owner-specific callback counts differ");
        JSONObject gc = passedScenario("external_gc_pressure");
        check(
                gc.getInt("before") == 115
                        && gc.getInt("after") == 115
                        && gc.getLong("enter_after") == gc.getLong("enter_before") + 2
                        && gc.getLong("leave_after") == gc.getLong("leave_before") + 2,
                "GC pressure lost callback pairing");
        check(!gc.getBoolean("object_root_relocation_proven"), "GC pressure alone cannot prove root relocation");
        JSONObject drain = passedScenario("external_callback_drain");
        check(
                drain.getInt("runtime_retired") == 1
                        && drain.getInt("loader_callback_drained") == 1
                        && drain.getBoolean("nodelete_required"),
                "Native callback drain failed");
        nativeEvidence("event=loader_callback_drain, state=pass, in_flight=0");
    }

    private void run() throws Exception {
        String stale = "DARTPLANT_CI {\"event\":\"suite\",\"state\":\"pass\"}\n";
        check(logsForRun(stale, id).isEmpty(), "Logs without this deployment marker were admitted");
        check(
                event(logsForRun(stale + "DARTPLANT_DEPLOYMENT_RUN script=" + id + ";\n", id), "suite", null) == null,
                "A reused PID admitted the previous deployment's suite");
        long deadline = SystemClock.elapsedRealtime() + 15000;
        while (service() == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
        check(service() != null, "LSP service unavailable");
        Set<String> existing = new HashSet<>(Arrays.asList(service().listRemoteFiles()));
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(instrumentation
                .getUiAutomation()
                .executeShellCommand("cat /data/local/tmp/meowscope-dartplant.dexs"))) {
            artifact = control.stage(input);
        }
        ownedUpload = !existing.contains(artifact.getString("file"));
        Bundle profile = new Bundle(artifact);
        profile.putInt("startupSdk", 1);
        profile.putString("package", PKG);
        profile.putString("process", PKG);
        profile.putString("scriptId", id);
        profile.putLong("generation", 1);
        profile.putString("stage", "PACKAGE_READY");
        check("ARMED".equals(control.armStartup(profile).getString("code")), "Flutter startup profile not armed");
        armed = true;
        shell("am force-stop " + PKG);
        shell("am start -W -n " + PKG + "/dev.dartplant.dartplant_fixture.MainActivity");
        int pid = Integer.parseInt(shell("pidof " + PKG).trim());
        fixturePid = pid;
        target = awaitTarget(pid);
        Bundle query = new Bundle(target);
        query.putString("scriptId", id);
        active = control.route("current", query);
        check("ACTIVE".equals(active.getString("state")), "DartPlant startup deployment failed: " + active);
        check(control.route("describe", target).getInt("lspNativeApi") == 2, "Standard LSP Native API v2 unavailable");
        JSONObject suite = null;
        deadline = SystemClock.elapsedRealtime() + 90000;
        do {
            nativeLog = logsForRun(shell("logcat -d --pid=" + pid + " -s DartPlant:I DartPlantModule:I flutter:I"), id);
            suite = event(nativeLog, "suite", null);
            if (suite != null) break;
            Thread.sleep(500);
        } while (SystemClock.elapsedRealtime() < deadline);
        check(suite != null, "External Flutter suite did not complete");
        verifyScenarios();
        check("pass".equals(suite.getString("state")), "External Flutter suite: " + suite);
        check(
                "external_module_subset".equals(suite.getString("mode")) && !suite.getBoolean("dobby_parity_complete"),
                "Unexpected external corpus scope");
        evidence.put("suite", suite);
        check(
                nativeLog.split("event=native_v2_init, state=host_ready", -1).length == 2,
                "Expected exactly one native-v2 module initialization; check fixture scope isolation");
        check(
                !nativeLog.contains("event=translated_backend") && !nativeLog.contains("event=native_strict_backend"),
                "A fallback backend cannot validate native v2");
        nativeEvidence("event=native_v2_selftest, state=pass");
        nativeEvidence("event=package_ready, hook=installed, bootstrap=registered, callback_abi=2");
        check(nativeLog.contains("event=owner_retire, state=pass"), "Dart owner retirement missing");
        check(
                nativeLog.contains("event=physical_mapping_control, state=pass")
                        && nativeLog.contains("mapping_removed=1, same_va=1, different_inode=1, owner_reconciled=1"),
                "Mapping control missing");
        check(Integer.parseInt(shell("pidof " + PKG).trim()) == pid, "Flutter target exited or restarted");
        Bundle lines = new Bundle(target);
        lines.putInt("limit", 32);
        check(
                control.route("logs", lines).<Bundle>getParcelableArrayList("lines").stream()
                        .anyMatch(line ->
                                line.getString("text", "").contains("DARTPLANT_FLUTTER_CALLBACKS_READY replay=false")),
                "DartPlant registered after the package-ready callback");
        Bundle report = new Bundle();
        report.putString("stream", "INTEGRATION FLUTTER SCENARIOS " + evidence + "\n");
        instrumentation.sendStatus(0, report);
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        var test = new FlutterInteropHarness(instrumentation);
        try {
            test.run();
        } finally {
            if (test.nativeLog.isEmpty() && test.fixturePid > 0) {
                try {
                    test.nativeLog = test.shell("logcat -d --pid=" + test.fixturePid);
                } catch (Exception ignored) {
                    /* Keep the original acceptance failure. */
                }
            }
            for (int offset = 0; offset < test.nativeLog.length(); ) {
                int end = Math.min(offset + 20000, test.nativeLog.length());
                if (end < test.nativeLog.length()) {
                    int newline = test.nativeLog.lastIndexOf('\n', end - 1);
                    if (newline >= offset) end = newline + 1;
                }
                Bundle logs = new Bundle();
                logs.putString("stream", test.nativeLog.substring(offset, end));
                instrumentation.sendStatus(0, logs);
                offset = end;
            }
            if (test.armed) test.control.disableStartup(PKG, PKG, test.id);
            if (test.ownedUpload) test.service().deleteRemoteFile(test.artifact.getString("file"));
        }
        Bundle result = new Bundle();
        result.putString("stream", "INTEGRATION FLUTTER PASS checks=" + test.checks + " backend=native-v2\n");
        return result;
    }
}
