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
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import io.github.libxposed.service.XposedService;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONObject;

/** Measures real discovery and authenticated IPC without substituting a framework service. */
final class ConnectionReviewHarness {
    private static XposedService service(ControlState state) throws Exception {
        Field field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (XposedService) field.get(state);
    }

    private static Bundle target(ControlState state, String pkg) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 20000;
        do {
            if (service(state) != null) {
                ArrayList<Bundle> rows = state.inventory().getParcelableArrayList("targets");
                if (rows != null)
                    for (Bundle row : rows)
                        if (pkg.equals(row.getString("package")) && pkg.equals(row.getString("process"))) return row;
            }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Fixture registration missing: " + state.connectionDiagnostics());
    }

    private static Bundle description(ControlState state, Bundle target) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        Bundle result;
        do {
            result = state.route("describe", target);
            if (!"WAITING_FOR_TARGET".equals(result.getString("code"))) break;
            Thread.sleep(20);
        } while (SystemClock.elapsedRealtime() < deadline);
        if (!"OK".equals(result.getString("code"))
                || !target.getString("instance").equals(result.getString("instance")))
            throw new AssertionError("Authenticated description failed: " + result);
        return result;
    }

    static Bundle run(Instrumentation instrumentation, Bundle arguments) throws Exception {
        ControlState state = ControlState.get(instrumentation.getTargetContext());
        String pkg = arguments.getString("targetPackage", MODULE + ".testtarget");
        if (!List.of(MODULE + ".testtarget", MODULE + ".secondary").contains(pkg))
            throw new IllegalArgumentException("Only project fixtures may be measured");
        int samples = Integer.parseInt(arguments.getString("samples", "50"));
        if (samples < 1 || samples > 200) throw new IllegalArgumentException("Sample count out of bounds");
        Bundle target = target(state, pkg);
        String expected = arguments.getString("expectedInstance");
        if (expected != null && !expected.equals(target.getString("instance")))
            throw new AssertionError("Controller restart replaced the target instance");
        // A target may register before the real bind callback's asynchronous pulse finishes.
        Field events = ControlState.class.getDeclaredField("events");
        events.setAccessible(true);
        ((java.util.concurrent.ExecutorService) events.get(state))
                .submit(() -> {})
                .get(5, java.util.concurrent.TimeUnit.SECONDS);
        XposedService sdk = service(state);
        String epoch = sdk.getRemotePreferences(GROUP).getString("epoch", null);
        Bundle first = description(state, target);
        ArrayList<String> before = state.connectionDiagnostics();
        Bundle ready = new Bundle();
        ready.putString(
                "stream",
                "CONNECTION_REVIEW READY controllerPid=" + Process.myPid() + " targetPid=" + target.getInt("pid")
                        + " instance=" + target.getString("instance") + "\n");
        instrumentation.sendStatus(0, ready);
        JSONArray elapsed = new JSONArray();
        for (int i = 0; i < samples; i++) {
            long start = SystemClock.elapsedRealtimeNanos();
            Bundle inventory = state.inventory();
            elapsed.put((SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0);
            if (!"OK".equals(inventory.getString("code"))) throw new AssertionError("Inventory failed");
            ArrayList<Bundle> rows = inventory.getParcelableArrayList("targets");
            boolean retained = false;
            if (rows != null)
                for (Bundle row : rows)
                    if (target.getString("instance").equals(row.getString("instance"))
                            && target.getInt("pid") == row.getInt("pid")) retained = true;
            if (!retained) throw new AssertionError("Discovery lost the existing target");
            Thread.sleep(50);
        }
        if (sdk != service(state)
                || !Objects.equals(epoch, sdk.getRemotePreferences(GROUP).getString("epoch", null)))
            throw new AssertionError("Read-only discovery changed the SDK connection or epoch");
        Bundle last = description(state, target);
        ArrayList<String> after = state.connectionDiagnostics();
        JSONObject proof = new JSONObject();
        proof.put("sdk", android.os.Build.VERSION.SDK_INT);
        proof.put("controllerPid", Process.myPid());
        proof.put("controllerUid", Process.myUid());
        proof.put("framework", sdk.getFrameworkName());
        proof.put("frameworkVersion", sdk.getFrameworkVersion());
        proof.put("frameworkVersionCode", sdk.getFrameworkVersionCode());
        proof.put("frameworkApi", sdk.getApiVersion());
        proof.put("scope", new JSONArray(sdk.getScope()));
        proof.put("connection", System.identityHashCode(sdk));
        proof.put("epoch", epoch);
        proof.put("targetPid", target.getInt("pid"));
        proof.put("targetUid", target.getInt("uid"));
        proof.put("instance", target.getString("instance"));
        proof.put("nativeApiBefore", first.getInt("lspNativeApi"));
        proof.put("nativeApiAfter", last.getInt("lspNativeApi"));
        proof.put("authenticatedBefore", true);
        proof.put("authenticatedAfter", true);
        if (pkg.equals(MODULE + ".testtarget")) {
            Bundle security = instrumentation
                    .getTargetContext()
                    .getContentResolver()
                    .call(android.net.Uri.parse("content://" + pkg + ".deployment"), "security", null, null);
            if (security == null
                    || !security.getBoolean("endpointDenied")
                    || !security.getBoolean("providerDenied")
                    || !security.getBoolean("sdkProviderDenied"))
                throw new AssertionError("Target UID crossed a controller authentication boundary: " + security);
            proof.put("targetUidDenied", true);
        }
        proof.put("samplesMs", elapsed);
        proof.put("diagnosticsBefore", new JSONArray(before));
        proof.put("diagnosticsAfter", new JSONArray(after));
        proof.put(
                "initialHistoryEntirelyEvicted",
                !before.isEmpty() && before.stream().noneMatch(after::contains));
        Bundle result = new Bundle();
        result.putString("stream", "CONNECTION_REVIEW PASS " + proof + "\n");
        return result;
    }

    private ConnectionReviewHarness() {}
}
