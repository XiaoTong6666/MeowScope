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
import android.os.*;
import io.github.libxposed.service.XposedService;
import io.github.xiaotong6666.meowscope.editor.*;
import java.io.*;
import java.util.*;

/** Real optional lifecycle callbacks and framework generation replacement in our own secondary fixture. */
final class ModuleLifecycleHarness {
    private static final String PKG = MODULE + ".secondary";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private final ScriptLibrary library;
    private final String id = "module-lifecycle-" + UUID.randomUUID();
    private Bundle target, artifact, active;
    private String document;
    private boolean armed, ownedUpload;
    private int checks;

    private ModuleLifecycleHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
        library = ScriptLibrary.get(context);
    }

    private void check(boolean result, String reason) {
        if (!result) throw new AssertionError(reason);
        checks++;
    }

    private XposedService service() throws Exception {
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (XposedService) field.get(control);
    }

    private Bundle awaitTarget(String old) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 20000;
        do {
            if (service() != null) {
                control.pulse();
                for (Bundle candidate : control.inventory().<Bundle>getParcelableArrayList("targets"))
                    if (PKG.equals(candidate.getString("package"))
                            && PKG.equals(candidate.getString("process"))
                            && !Objects.equals(old, candidate.getString("instance"))) return candidate;
            }
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Fresh fixture endpoint missing");
    }

    private Bundle execute(Bundle command) throws Exception {
        Bundle result = control.route("submit", command);
        long deadline = SystemClock.elapsedRealtime() + 15000;
        while (List.of("WAITING_FOR_TARGET", "QUEUED", "RUNNING").contains(result.getString("code"))
                && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(50);
            result = control.route("result", command);
        }
        return result;
    }

    private Bundle phases() {
        return context.getContentResolver().call(Uri.parse("content://" + PKG + ".observe"), "phases", null, null);
    }

    private void compile() throws Exception {
        String source = """
                package scripts;
                import io.github.xiaotong6666.meowscope.scriptapi.*;
                import io.github.libxposed.api.XposedModuleInterface;
                public class Main implements DynamicScript, XposedModuleInterface {
                    private ScriptContext c;
                    private Class<?> probe;
                    private void mark(String value) {
                        try { probe.getMethod("ready", String.class).invoke(null, value); }
                        catch (Exception e) { throw new IllegalStateException(e); }
                    }
                    private void install() {
                        try {
                            var hook = c.lsp().hook(probe.getMethod("phase", String.class))
                                    .setId(c.scriptId()).intercept(chain -> chain.proceed() + ":life");
                            c.onClose(hook::unhook);
                        } catch (Exception e) { throw new IllegalStateException(e); }
                    }
                    public void onStart(ScriptContext context) throws Exception {
                        c = context;
                        probe = c.findClass("io.github.xiaotong6666.meowscope.secondary.PhaseProbe");
                        probe.getMethod("started", long.class).invoke(null, c.generation());
                        if (c.generation() == 3) {
                            c.whenReady(ResourceRequest.library("libmeowscope_startup_fixture.so"), value -> mark("native-ready"));
                        }
                    }
                    public void onModuleLoaded(ModuleLoadedParam p) {
                        if (!p.getProcessName().equals(c.target().processName()) || p.isSystemServer()) throw new AssertionError();
                        mark("module:" + c.lspLifecycleReplay());
                    }
                    public void onPackageLoaded(PackageLoadedParam p) {
                        if (!p.getPackageName().equals(c.target().packageName()) || p.getDefaultClassLoader() != c.target().classLoader()) throw new AssertionError();
                        mark("loaded:" + c.lspLifecycleReplay());
                    }
                    public void onPackageReady(PackageReadyParam p) {
                        if (p.getClassLoader() != c.target().classLoader() || !p.isFirstPackage() || p.getAppComponentFactory() == null) throw new AssertionError();
                        mark("ready:" + c.lspLifecycleReplay());
                        install();
                    }
                    public boolean onHotReloading(HotReloadingParam p) {
                        if (p.getExtras().getBoolean("reject")) return false;
                        if (p.getExtras().getBoolean("badState")) p.setSavedInstanceState(this);
                        p.setSavedInstanceState(c.scriptId() + ":saved");
                        mark("reloading");
                        if (p.getExtras().getBoolean("waitForStop")) {
                            try { probe.getMethod("awaitReloadRelease").invoke(null); }
                            catch (Exception e) { throw new IllegalStateException(e); }
                        }
                        return true;
                    }
                    public void onHotReloaded(HotReloadedParam p) {
                        if (!(c.scriptId() + ":saved").equals(p.getSavedInstanceState()) || p.isSystemServer()
                                || !p.getProcessName().equals(c.target().processName()) || p.getOldHookHandles() == null
                                || !"fixture".equals(p.getExtras().getString("proof")) || c.lspLifecycleReplay()) throw new AssertionError();
                        mark("reloaded");
                        install();
                    }
                    public void onStop(ScriptContext c) throws Exception {
                        probe.getMethod("stopped", long.class).invoke(null, c.generation());
                    }
                }
                """;
        document = library.create().id;
        var doc = library.save(document, "INTEGRATION lifecycle", "scripts.Main", source);
        CompilationManager compiler = CompilationManager.get(context);
        compiler.compile(doc);
        long deadline = SystemClock.elapsedRealtime() + 70000;
        while (compiler.busy() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50);
        check(
                !compiler.busy() && library.load(document).compiled(),
                "Lifecycle compilation: " + compiler.message(document));
        Set<String> existing = new HashSet<>(Arrays.asList(service().listRemoteFiles()));
        try (InputStream input = library.openCompiled(document)) {
            artifact = control.stage(input);
        }
        ownedUpload = !existing.contains(artifact.getString("file"));
    }

    private void callbacks(boolean early) {
        List<String> events = phases().getStringArrayList("events");
        for (String callback : List.of("module:true", "loaded:" + !early, "ready:" + !early))
            check(Collections.frequency(events, "ready=" + callback) == 1, "Lifecycle callback: " + events);
        check("original:life".equals(phases().getString("value")), "Raw LSP lifecycle hook not active");
    }

    @android.annotation.TargetApi(31)
    private void restart() throws Exception {
        String marker =
                "__INTEGRATION_LIFECYCLE_" + UUID.randomUUID().toString().replace("-", "");
        ParcelFileDescriptor[] pipes = instrumentation.getUiAutomation().executeShellCommandRw("sh");
        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]);
                InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
            out.write(("am force-stop " + PKG + " && am start -W -n " + PKG + "/" + PKG + ".SecondaryActivity && echo "
                            + marker + "\nexit\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.close();
            check(
                    new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains(marker),
                    "Restart failed");
        }
        target = awaitTarget(target.getString("instance"));
    }

    private Bundle current() throws Exception {
        Bundle query = new Bundle(target);
        query.putString("scriptId", id);
        long deadline = SystemClock.elapsedRealtime() + 15000;
        Bundle result;
        do {
            result = control.route("current", query);
            if ("ACTIVE".equals(result.getString("state"))) return result;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Restored session missing: " + result);
    }

    private Bundle reload(boolean reject, boolean badState) throws Exception {
        Bundle extras = new Bundle();
        extras.putBoolean("reject", reject);
        extras.putBoolean("badState", badState);
        extras.putString("proof", "fixture");
        return awaitReload(control.reloadFramework(target.getString("instance"), extras));
    }

    private Bundle awaitReload(Bundle result) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 30000;
        while ("PENDING".equals(result.getString("code")) && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(50);
            result = control.reloadFrameworkResult(result.getString("request"));
        }
        return result;
    }

    private void stopDuringReload() throws Exception {
        Bundle old = target;
        Bundle extras = new Bundle();
        extras.putString("proof", "fixture");
        extras.putBoolean("waitForStop", true);
        Bundle reload = control.reloadFramework(old.getString("instance"), extras);
        try {
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while (!phases().getBoolean("reloadWaiting") && SystemClock.elapsedRealtime() < deadline) Thread.sleep(25);
            check(phases().getBoolean("reloadWaiting"), "Reload callback did not enter barrier");
            Bundle stop = command("STOP", old.getString("instance"), id, active.getLong("generation"));
            stop.putString("sessionId", active.getString("sessionId"));
            check("OK".equals(execute(stop).getString("code")), "STOP during reload not acknowledged");
            Bundle state = control.route("status", active);
            check(
                    "STOPPING".equals(state.getString("state")) && !state.getBoolean("complete"),
                    "STOP failed to retain the entered lifecycle lease: " + state);
        } finally {
            context.getContentResolver().call(Uri.parse("content://" + PKG + ".observe"), "release-reload", null, null);
        }
        Bundle result = awaitReload(reload);
        check("SUCCEEDED".equals(result.getString("code")), "STOP race reload failed: " + result);
        target = awaitTarget(old.getString("instance"));
        check(target.getInt("pid") == old.getInt("pid"), "STOP race restarted process");
        Bundle query = new Bundle(target);
        query.putString("scriptId", id);
        check(
                "UNKNOWN_SESSION".equals(control.route("current", query).getString("code")),
                "Acknowledged STOP was resurrected by reload");
        check(
                phases().getInt("starts") == 1
                        && phases().getInt("stops") == 1
                        && "original".equals(phases().getString("value")),
                "Stopped session or raw hook survived handoff");
        active = null;
    }

    private void awaitStopped() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        Bundle state;
        do {
            state = control.route("status", active);
            if (state.getBoolean("complete")) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        check(
                state.getBoolean("complete") && "STOPPED".equals(state.getString("state")),
                "Session did not stop: " + state);
        active = null;
    }

    private void run() throws Exception {
        target = awaitTarget(null);
        compile();
        Bundle deploy = command("DEPLOY", target.getString("instance"), id, 1);
        deploy.putAll(artifact);
        active = execute(deploy);
        check("ACTIVE".equals(active.getString("state")), "Live lifecycle deployment failed: " + active);
        callbacks(false);
        stopDuringReload();
        Bundle profile = new Bundle(artifact);
        profile.putInt("startupSdk", 1);
        profile.putString("package", PKG);
        profile.putString("process", PKG);
        profile.putString("scriptId", id);
        profile.putLong("generation", 2);
        profile.putString("stage", "PACKAGE_LOADED");
        check("ARMED".equals(control.armStartup(profile).getString("code")), "Lifecycle startup not armed");
        armed = true;
        restart();
        active = current();
        callbacks(true);
        check(
                phases().getStringArrayList("events").contains("application-constructor=original:life"),
                "Lifecycle hook missed Application");
        check(control.route("describe", target).getInt("lspNativeApi") == 0, "Java-only test initialized native host");
        Bundle identity = new Bundle();
        identity.putString("instance", target.getString("instance"));
        identity.putBinder("endpoint", new Binder());
        try {
            control.unregister(identity, android.os.Process.myUid(), target.getInt("pid"));
            throw new AssertionError("Foreign endpoint release accepted");
        } catch (SecurityException expected) {
            checks++;
        }
        check(reload(true, false).getBoolean("refused"), "Script reload veto ignored");
        check(
                phases().getInt("stops") == 0 && "original:life".equals(phases().getString("value")),
                "Veto changed live session");
        check("FAILED".equals(reload(false, true).getString("code")), "Old script object accepted in saved state");
        check(phases().getInt("stops") == 0, "Invalid state tore down old session");
        for (int round = 1; round <= 2; round++) {
            Bundle old = target, oldSession = active;
            var oldEndpoint = LspApiHarness.endpoint(control, old);
            Bundle result = reload(false, false);
            check("SUCCEEDED".equals(result.getString("code")), "Framework hot reload failed: " + result);
            target = awaitTarget(old.getString("instance"));
            check(target.getInt("pid") == old.getInt("pid"), "Hot reload restarted the fixture process");
            check(
                    "REVOKED"
                            .equals(LspApiHarness.exitCall(
                                            oldEndpoint,
                                            LspApiHarness.exitArguments(
                                                    old.getString("instance"), SystemClock.elapsedRealtime() + 3000))
                                    .getString("code")),
                    "Retired endpoint accepted process exit");
            check(oldEndpoint.asBinder().isBinderAlive(), "Endpoint unregister was confused with process death");
            active = current();
            check(
                    !active.getString("sessionId").equals(oldSession.getString("sessionId")),
                    "Old script session reused");
            check(active.getLong("generation") == 2, "Artifact generation changed during reload");
            check(
                    phases().getInt("starts") == round + 1 && phases().getInt("stops") == round,
                    "Reload start/stop ordering");
            List<String> events = phases().getStringArrayList("events");
            check(
                    Collections.frequency(events, "ready=module:true") == 1
                            && Collections.frequency(events, "ready=loaded:false") == 1
                            && Collections.frequency(events, "ready=ready:false") == 1,
                    "Framework reload replayed package startup");
            check(Collections.frequency(events, "ready=reloaded") == round, "onHotReloaded/state handoff missing");
            check("original:life".equals(phases().getString("value")), "Reload duplicated or lost hooks");
            check(
                    control.inventory().<Bundle>getParcelableArrayList("targets").stream()
                            .noneMatch(item -> old.getString("instance").equals(item.getString("instance"))),
                    "Retired endpoint retained");
        }
        control.disableStartup(PKG, PKG, id);
        armed = false;
        awaitStopped();
        // A session may finish before the durable online-disable request has acquired its generation fence.
        long disableDeadline = SystemClock.elapsedRealtime() + 15000;
        while (control.startupProfiles().getInt("pendingStops") != 0 && SystemClock.elapsedRealtime() < disableDeadline)
            Thread.sleep(50);
        check(control.startupProfiles().getInt("pendingStops") == 0, "Online disable acknowledgement missing");
        check("original".equals(phases().getString("value")), "Reloaded hook retained after stop");
        deploy = command("DEPLOY", target.getString("instance"), id, 3);
        deploy.putAll(artifact);
        active = execute(deploy);
        check("ACTIVE".equals(active.getString("state")), "Native-use refusal fixture failed to start");
        List<String> lateEvents = phases().getStringArrayList("events");
        check(
                Collections.frequency(lateEvents, "ready=module:true") == 2
                        && Collections.frequency(lateEvents, "ready=loaded:true") == 1
                        && Collections.frequency(lateEvents, "ready=ready:true") == 1,
                "New deployment after reload lost startup snapshots: " + lateEvents);
        check(
                control.route("describe", target).getInt("lspNativeApi") == 2,
                "Native host did not initialize on demand");
        check(reload(false, false).getBoolean("refused"), "Resident native callback incorrectly allowed retirement");
        check(
                current().getString("sessionId").equals(active.getString("sessionId"))
                        && "original:life".equals(phases().getString("value")),
                "Native refusal changed generation or hooks");
        Bundle stop = command("STOP", target.getString("instance"), id, 3);
        stop.putString("sessionId", active.getString("sessionId"));
        check("OK".equals(execute(stop).getString("code")), "Native-use fixture stop rejected");
        awaitStopped();
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        var test = new ModuleLifecycleHarness(instrumentation);
        try {
            test.run();
        } finally {
            if (test.armed) test.control.disableStartup(PKG, PKG, test.id);
            else if (test.active != null && "ACTIVE".equals(test.active.getString("state"))) {
                Bundle stop =
                        command("STOP", test.target.getString("instance"), test.id, test.active.getLong("generation"));
                stop.putString("sessionId", test.active.getString("sessionId"));
                test.execute(stop);
            }
            if (test.document != null) test.library.delete(test.document);
            if (test.ownedUpload) test.service().deleteRemoteFile(test.artifact.getString("file"));
        }
        Bundle result = new Bundle();
        result.putString(
                "stream",
                "INTEGRATION LIFECYCLE PASS checks=" + test.checks
                        + " reloads=3 stopRace=PASS processRestarted=false\n");
        return result;
    }
}
