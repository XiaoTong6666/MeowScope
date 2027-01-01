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
import java.util.Set;

/** Exercises registration diagnostics using a real managed script and independent target UID. */
final class RegistrationDiagnosticsDeviceHarness {
    private static final String PREFS = "registration-diagnostics-acceptance";
    private static final String SCRIPT = "registration-diagnostics-acceptance";
    private final Context context;
    private final ControlState control;
    private final ScriptLibrary library;

    private RegistrationDiagnosticsDeviceHarness(Instrumentation instrumentation) {
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
        library = ScriptLibrary.get(context);
    }

    private XposedService service() throws Exception {
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (XposedService) field.get(control);
    }

    private Bundle target(long timeout) throws Exception {
        long until = SystemClock.elapsedRealtime() + timeout;
        do {
            try {
                ArrayList<Bundle> list = control.inventory().getParcelableArrayList("targets");
                if (list != null)
                    for (Bundle target : list)
                        if ((MODULE + ".testtarget").equals(target.getString("package"))) return target;
            } catch (IllegalStateException waiting) {
                // Observe the genuine asynchronous framework binding.
            }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        return null;
    }

    private Bundle execute(Bundle command) throws Exception {
        Bundle result = control.route("submit", command);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (List.of("QUEUED", "RUNNING", "WAITING_FOR_TARGET").contains(result.getString("code"))
                && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(50);
            result = control.route("result", command);
        }
        return result;
    }

    private Bundle describe(Bundle target) throws Exception {
        long until = SystemClock.elapsedRealtime() + 5000;
        Bundle result;
        do {
            result = control.route("describe", target);
            if (!"WAITING_FOR_TARGET".equals(result.getString("code"))) return result;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        return result;
    }

    private Bundle prepare(long generation) throws Exception {
        Bundle target = target(20000);
        if (target == null) throw new AssertionError("Real target unavailable: " + control.info());
        String source = """
                package scripts;
                import io.github.xiaotong6666.meowscope.scriptapi.*;
                public class Main implements DynamicScript {
                    public void onStart(ScriptContext c) throws Exception {
                        var method = c.findClass("android.app.ContextImpl").getDeclaredMethod("getPackageName");
                        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
                        c.hook(method, "context-package", chain -> {
                            String thread = Thread.currentThread().getName();
                            if (first.getAndSet(false)) android.util.Log.i("meowscope-reg-probe", "HOOK_CONTROL generation=" + c.generation() + " thread=" + thread);
                            if (thread.equals("meowscope-registration")) {
                                android.util.Log.w("meowscope-reg-probe", "HOOK_REGISTRATION generation=" + c.generation(), new Throwable("diagnostic call stack"));
                                if (c.generation() == 2) throw new IllegalStateException("REGISTRATION_PROBE_CALLBACK_THROW");
                            }
                            return chain.proceed();
                        });
                        var thread = c.findClass("android.app.ActivityThread");
                        android.content.Context app = (android.content.Context) thread.getMethod("currentApplication").invoke(null);
                        var probe = c.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
                        c.hook(probe.getMethod("value", String.class), "positive-control", chain -> {
                            c.log("REGISTRATION_PROBE_CONTROL package=" + app.getPackageName());
                            return chain.proceed();
                        });
                        c.log("REGISTRATION_PROBE_READY generation=" + c.generation() + " package=" + app.getPackageName());
                    }
                }
                """;
        var prefs = context.getSharedPreferences(PREFS, 0);
        String document = prefs.getString("document", null);
        if (document == null) {
            document = library.create().id;
            prefs.edit().putString("document", document).commit();
        }
        var doc = library.save(document, "INTEGRATION registration diagnostics", "scripts.Main", source);
        var compiler = CompilationManager.get(context);
        compiler.compile(doc);
        long until = SystemClock.elapsedRealtime() + 70000;
        while (compiler.busy() && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
        if (!library.load(document).compiled()) throw new AssertionError("Compile: " + compiler.message(document));
        Set<String> previous = new HashSet<>(Arrays.asList(service().listRemoteFiles()));
        Bundle artifact;
        try (InputStream input = library.openCompiled(document)) {
            artifact = control.stage(input);
        }
        Set<String> uploads = new HashSet<>(prefs.getStringSet("uploads", Set.of()));
        String previousUpload = prefs.getString("upload", null);
        if (previousUpload != null) uploads.add(previousUpload);
        if (!previous.contains(artifact.getString("file"))) uploads.add(artifact.getString("file"));
        prefs.edit().putStringSet("uploads", uploads).remove("upload").commit();
        Bundle command = command("DEPLOY", target.getString("instance"), SCRIPT, generation);
        command.putAll(artifact);
        Bundle active = execute(command);
        if (!"ACTIVE".equals(active.getString("state"))) throw new AssertionError("Real script failed: " + active);
        prefs.edit()
                .putString("instance", target.getString("instance"))
                .putInt("pid", target.getInt("pid"))
                .putString("session", active.getString("sessionId"))
                .putLong("generation", generation)
                .commit();
        Bundle probe = context.getContentResolver()
                .call(android.net.Uri.parse("content://" + MODULE + ".testtarget.deployment"), "value", null, null);
        if (!"MEOWSCOPE_DEPLOYMENT_TARGETx".equals(probe.getString("value")))
            throw new AssertionError("Positive control changed fixture behavior: " + probe);
        Bundle description = describe(target);
        if (!"OK".equals(description.getString("code")))
            throw new AssertionError("Authenticated describe: " + description);
        Bundle result = new Bundle();
        result.putString(
                "stream",
                "REGISTRATION_DIAGNOSTICS PREPARED generation=" + generation + " target=" + target + " active=" + active
                        + " describe=" + description + "\n");
        return result;
    }

    private Bundle inspect() throws Exception {
        Bundle target = target(12000);
        var prefs = context.getSharedPreferences(PREFS, 0);
        String expected = prefs.getString("instance", null);
        Bundle result = new Bundle();
        String message = "REGISTRATION_DIAGNOSTICS INSPECT expectedInstance=" + expected + " target=" + target;
        if (target != null) {
            if (!target.getString("instance").equals(expected)) throw new AssertionError("Target instance changed");
            Bundle description = describe(target);
            if (!"OK".equals(description.getString("code")))
                throw new AssertionError("Authenticated describe: " + description);
            message += " describe=" + description;
        }
        result.putBoolean("registered", target != null);
        result.putString("stream", message + " diagnostics=" + control.connectionDiagnostics() + "\n");
        return result;
    }

    private Bundle cleanup() throws Exception {
        var prefs = context.getSharedPreferences(PREFS, 0);
        Bundle target = target(3000);
        if (target != null) {
            Bundle stop = command("STOP", target.getString("instance"), SCRIPT, prefs.getLong("generation", 1));
            stop.putString("sessionId", prefs.getString("session", null));
            execute(stop);
        }
        String document = prefs.getString("document", null), upload = prefs.getString("upload", null);
        if (document != null) library.delete(document);
        Set<String> uploads = new HashSet<>(prefs.getStringSet("uploads", Set.of()));
        if (upload != null) uploads.add(upload);
        XposedService sdk = service();
        if (sdk != null) for (String file : uploads) sdk.deleteRemoteFile(file);
        prefs.edit().clear().commit();
        Bundle result = new Bundle();
        result.putString("stream", "REGISTRATION_DIAGNOSTICS CLEANUP\n");
        return result;
    }

    static Bundle run(Instrumentation instrumentation, Bundle args) throws Exception {
        var test = new RegistrationDiagnosticsDeviceHarness(instrumentation);
        return switch (args.getString("action", "inspect")) {
            case "prepare" -> test.prepare(Long.parseLong(args.getString("generation", "1")));
            case "cleanup" -> test.cleanup();
            default -> {
                Bundle result = test.inspect();
                String expected = args.getString("expectedRegistered");
                if (expected != null && result.getBoolean("registered") != Boolean.parseBoolean(expected))
                    throw new AssertionError("Unexpected registration state: " + result.getString("stream"));
                yield result;
            }
        };
    }
}
