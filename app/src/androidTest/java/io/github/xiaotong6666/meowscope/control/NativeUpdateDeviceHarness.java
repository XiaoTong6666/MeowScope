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
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.libxposed.service.XposedService;
import io.github.xiaotong6666.meowscope.editor.CompilationManager;
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** Proves the native update check starts in an authenticated process with no initialized native host. */
final class NativeUpdateDeviceHarness {
    static Bundle run(Instrumentation instrumentation) throws Exception {
        ControlState control = ControlState.get(instrumentation.getTargetContext());
        long until = SystemClock.elapsedRealtime() + 20000;
        Bundle target = null;
        do {
            try {
                ArrayList<Bundle> list = control.inventory().getParcelableArrayList("targets");
                if (list != null)
                    for (Bundle candidate : list)
                        if ((MODULE + ".testtarget").equals(candidate.getString("package"))) target = candidate;
            } catch (IllegalStateException waiting) {
                // The real framework service binds asynchronously.
            }
            if (target == null) Thread.sleep(100);
        } while (target == null && SystemClock.elapsedRealtime() < until);
        if (target == null) throw new AssertionError("No authenticated fixture target: " + control.inventory());
        Bundle before;
        do {
            before = control.route("describe", target);
            if (!"WAITING_FOR_TARGET".equals(before.getString("code"))) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        if (!"OK".equals(before.getString("code")) || before.getInt("lspNativeApi", -1) != 0)
            throw new AssertionError("Native host was initialized before first-use test: " + before);
        Bundle receipt = new Bundle();
        receipt.putString("stream", "NATIVE_UPDATE FIRST_USE target=" + target + " description=" + before + "\n");
        instrumentation.sendStatus(0, receipt);
        return LspApiHarness.run(instrumentation);
    }

    private static XposedService service(ControlState state) throws Exception {
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (XposedService) field.get(state);
    }

    private static Bundle execute(ControlState state, Bundle command) throws Exception {
        Bundle result = state.route("submit", command);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (List.of("QUEUED", "RUNNING", "WAITING_FOR_TARGET").contains(result.getString("code"))
                && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(50);
            result = state.route("result", command);
        }
        return result;
    }

    private static Bundle probe(Context context, String method) {
        return context.getContentResolver()
                .call(Uri.parse("content://" + MODULE + ".testtarget.deployment"), method, null, null);
    }

    static Bundle delayed(Instrumentation instrumentation, Bundle arguments) throws Exception {
        Context context = instrumentation.getTargetContext();
        ControlState control = ControlState.get(context);
        ScriptLibrary library = ScriptLibrary.get(context);
        var proof = context.getSharedPreferences("native-update-delayed-acceptance", 0);
        String action = arguments.getString("action", "trigger");
        String script = "native-update-delayed-acceptance";
        Bundle output = new Bundle();
        if (action.equals("prepare")) {
            Bundle target = null;
            long until = SystemClock.elapsedRealtime() + 20000;
            do {
                try {
                    ArrayList<Bundle> list = control.inventory().getParcelableArrayList("targets");
                    if (list != null)
                        for (Bundle candidate : list)
                            if ((MODULE + ".testtarget").equals(candidate.getString("package"))) target = candidate;
                } catch (IllegalStateException waiting) {
                    // Wait for the actual SDK connection.
                }
                if (target == null) Thread.sleep(100);
            } while (target == null && SystemClock.elapsedRealtime() < until);
            if (target == null) throw new AssertionError("Delayed fixture unavailable: " + control.inventory());
            Bundle initial = control.route("describe", target);
            while ("WAITING_FOR_TARGET".equals(initial.getString("code")) && SystemClock.elapsedRealtime() < until) {
                Thread.sleep(50);
                initial = control.route("describe", target);
            }
            if (!"OK".equals(initial.getString("code")) || initial.getInt("lspNativeApi", -1) != 0)
                throw new AssertionError("Delayed test needs a Java-only process: " + initial);
            probe(context, "reset");
            String source = """
                    package scripts;
                    import io.github.xiaotong6666.meowscope.scriptapi.*;
                    public class Main implements DynamicScript {
                        public void onStart(ScriptContext c) throws Exception {
                            var p = c.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
                            c.hook(p.getMethod("value", String.class), "late-native", chain -> {
                                if (!p.getField("delayFailure").getBoolean(null)) return chain.proceed() + ":late-java";
                                String prefix = "NATIVE_LATE pid=" + android.os.Process.myPid() + " session=" + c.sessionId();
                                try {
                                    c.whenReady(ResourceRequest.library("libmeowscope_native_fixture.so"), value -> c.log("NATIVE_LATE_LIBRARY_READY"));
                                    c.log(prefix + " loaded");
                                    return prefix + " loaded";
                                } catch (Throwable error) {
                                    android.util.Log.e("meowscope-native-probe", prefix + " failed", error);
                                    c.log(prefix + " failed " + error);
                                    return prefix + " failed " + error;
                                }
                            });
                            c.log("NATIVE_LATE_JAVA_READY");
                        }
                    }
                    """;
            String document = library.create().id;
            proof.edit().putString("document", document).commit();
            var doc = library.save(document, "INTEGRATION native update delayed", "scripts.Main", source);
            CompilationManager compiler = CompilationManager.get(context);
            compiler.compile(doc);
            until = SystemClock.elapsedRealtime() + 70000;
            while (compiler.busy() && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
            if (!library.load(document).compiled())
                throw new AssertionError("Delayed compile: " + compiler.message(document));
            var existing = new HashSet<>(Arrays.asList(service(control).listRemoteFiles()));
            Bundle artifact;
            try (InputStream input = library.openCompiled(document)) {
                artifact = control.stage(input);
            }
            if (!existing.contains(artifact.getString("file")))
                proof.edit().putString("upload", artifact.getString("file")).commit();
            Bundle deploy = command("DEPLOY", target.getString("instance"), script, 1);
            deploy.putAll(artifact);
            Bundle active = execute(control, deploy);
            if (!"ACTIVE".equals(active.getString("state"))) throw new AssertionError("Delayed deploy: " + active);
            String value = probe(context, "value").getString("value");
            if (!"MEOWSCOPE_DEPLOYMENT_TARGETx:late-java".equals(value))
                throw new AssertionError("Java hook did not execute: " + value);
            Bundle after = control.route("describe", target);
            if (!"OK".equals(after.getString("code")) || after.getInt("lspNativeApi", -1) != 0)
                throw new AssertionError("Preparing delayed native initialized native host: " + after);
            proof.edit()
                    .putString("instance", target.getString("instance"))
                    .putInt("pid", target.getInt("pid"))
                    .putString("session", active.getString("sessionId"))
                    .commit();
            output.putString(
                    "stream",
                    "NATIVE_DELAYED PREPARED target=" + target + " active=" + active + " description=" + after
                            + " value=" + value + "\n");
        } else if (action.equals("trigger")) {
            probe(context, "delayFailure");
            String value = probe(context, "value").getString("value");
            String prefix = "NATIVE_LATE pid=" + proof.getInt("pid", -1) + " session=" + proof.getString("session", "");
            if (value == null || !value.startsWith(prefix))
                throw new AssertionError("Original script/target missing: " + value);
            output.putString(
                    "stream",
                    "NATIVE_DELAYED TRIGGER controllerUid=" + android.os.Process.myUid() + " expectedInstance="
                            + proof.getString("instance", null) + " value=" + value + "\n");
        } else if (action.equals("cleanup")) {
            long until = SystemClock.elapsedRealtime() + 10000;
            while (service(control) == null && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
            if (service(control) == null)
                throw new AssertionError("Framework unavailable during native fixture cleanup");
            String instance = proof.getString("instance", null);
            if (instance != null) {
                Bundle stop = command("STOP", instance, script, 1);
                stop.putString("sessionId", proof.getString("session", null));
                execute(control, stop);
            }
            String document = proof.getString("document", null), upload = proof.getString("upload", null);
            if (document != null) library.delete(document);
            for (int i = 0; i < 100; i++) {
                XposedService sdk = service(control);
                if (sdk != null) {
                    if (upload != null) sdk.deleteRemoteFile(upload);
                    break;
                }
                Thread.sleep(50);
            }
            proof.edit().clear().commit();
            output.putString("stream", "NATIVE_DELAYED CLEANUP\n");
        } else throw new IllegalArgumentException("Unknown delayed native action");
        return output;
    }
}
