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
import io.github.xiaotong6666.meowscope.editor.*;
import io.github.xiaotong6666.meowscope.protocol.StartupProfile;
import java.io.*;
import java.util.*;
import org.json.*;

/** Same real ECJ/D8 output, live and both framework startup stages, without a target SDK bridge. */
final class StartupDeploymentHarness {
    private static final String PKG = MODULE + ".secondary";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private final ScriptLibrary library;
    private Bundle target, artifact, active;
    private String document, id;
    private final Set<String> uploads = new HashSet<>();
    private Set<String> existingUploads = Collections.emptySet();
    private int checks;

    private StartupDeploymentHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
        library = ScriptLibrary.get(context);
    }

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private void progress(String text) {
        Bundle status = new Bundle();
        status.putString("stream", "INTEGRATION STARTUP " + text + "\n");
        instrumentation.sendStatus(0, status);
    }

    private io.github.libxposed.service.XposedService serviceForCleanup() throws Exception {
        // Test-only ownership cleanup via the same standard SDK; never edit framework storage directly.
        java.lang.reflect.Field field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (io.github.libxposed.service.XposedService) field.get(control);
    }

    private void deleteOwnedUploads(Collection<String> files) throws Exception {
        var sdk = serviceForCleanup();
        List<StartupProfile> profiles =
                StartupProfile.decode(control.startupProfiles().getString("profiles"));
        for (String file : files) {
            if (!io.github.xiaotong6666.meowscope.protocol.ArtifactFile.isUpload(file))
                throw new IllegalArgumentException("Invalid fixture artifact");
            if (profiles.stream().anyMatch(p -> p.file.equals(file)))
                throw new IllegalStateException("Artifact still referenced by startup profile");
            if (Arrays.asList(sdk.listRemoteFiles()).contains(file)) sdk.deleteRemoteFile(file);
            check(!Arrays.asList(sdk.listRemoteFiles()).contains(file), "Fixture upload cleanup was not acknowledged");
        }
    }

    static Bundle cleanup(Instrumentation instrumentation, String digests) throws Exception {
        var test = new StartupDeploymentHarness(instrumentation);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (test.serviceForCleanup() == null && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
        List<String> files = new ArrayList<>();
        boolean pruneUnused = "unused".equals(digests);
        if (pruneUnused) {
            var sdk = test.serviceForCleanup();
            for (String file : sdk.listRemoteFiles())
                if (io.github.xiaotong6666.meowscope.protocol.ArtifactFile.isUpload(file)) files.add(file);
        } else
            for (String digest : digests.split(",")) {
                if (!digest.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid fixture digest");
                files.add(io.github.xiaotong6666.meowscope.protocol.ArtifactFile.name(digest));
            }
        Set<String> referenced = new HashSet<>();
        for (StartupProfile profile :
                StartupProfile.decode(test.control.startupProfiles().getString("profiles")))
            referenced.add(profile.file);
        int skipped = (int) files.stream().filter(referenced::contains).count();
        files.removeIf(referenced::contains);
        test.deleteOwnedUploads(files);
        Bundle result = new Bundle();
        result.putString(
                "stream",
                "INTEGRATION STARTUP UPLOAD CLEANUP PASS removed=" + files.size() + " referenced=" + skipped + " mode="
                        + (pruneUnused ? "unused" : "listed") + "\n");
        return result;
    }

    @android.annotation.TargetApi(31)
    private String shell(String fixedCommand) throws Exception {
        String trailer = "__MEOWSCOPE_STARTUP_" + UUID.randomUUID().toString().replace("-", "") + "__=";
        ParcelFileDescriptor[] pipes = instrumentation.getUiAutomation().executeShellCommandRw("sh");
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
            try (OutputStream input = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])) {
                input.write((fixedCommand + "; meowscope_code=$?; echo " + trailer + "$meowscope_code\nexit\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            String output = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
            check(output.endsWith(trailer + "0"), "Shell failed: " + fixedCommand + ": " + output);
            return output.substring(0, output.length() - trailer.length() - 1).trim();
        }
    }

    private void frozenDisable() throws Exception {
        int pid = target.getInt("pid");
        try {
            shell("am freeze --sticky " + pid);
            long until = SystemClock.elapsedRealtime() + 3000;
            while (!"true".equals(shell("am isfrozen " + pid)) && SystemClock.elapsedRealtime() < until)
                Thread.sleep(50);
            check("true".equals(shell("am isfrozen " + pid)), "Fixture did not freeze");
            control.disableStartup(PKG, PKG, id);
            Thread.sleep(600);
            check(control.startupProfiles().getInt("pendingStops") > 0, "Frozen stop intent was discarded");
        } finally {
            shell("am unfreeze --sticky " + pid);
        }
        drain(active);
        long until = SystemClock.elapsedRealtime() + 10000;
        while (control.startupProfiles().getInt("pendingStops") > 0 && SystemClock.elapsedRealtime() < until)
            Thread.sleep(50);
        check(
                control.startupProfiles().getInt("pendingStops") == 0,
                "Stop continuation did not receive acknowledgement");
        check("original".equals(phases().getString("value")), "Updated generation survived thaw/disable");
        progress("frozen g1 -> live g2 -> disable -> thaw drained");
    }

    private Bundle phases() {
        return context.getContentResolver().call(Uri.parse("content://" + PKG + ".observe"), "phases", null, null);
    }

    private Bundle read(String operation, Bundle identity) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        Bundle response;
        do {
            response = control.route(operation, identity);
            if (!"WAITING_FOR_TARGET".equals(response.getString("code"))) return response;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Read timed out: " + operation + " " + response);
    }

    private Bundle current() throws Exception {
        Bundle query = new Bundle(target);
        query.putString("scriptId", id);
        return read("current", query);
    }

    private Bundle execute(Bundle command) throws Exception {
        Bundle response = control.route("submit", command);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (Arrays.asList("WAITING_FOR_TARGET", "QUEUED", "RUNNING").contains(response.getString("code"))
                && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(50);
            response = read("result", command);
        }
        return response;
    }

    private Bundle deploy(long generation) throws Exception {
        Bundle command = command("DEPLOY", target.getString("instance"), id, generation);
        command.putAll(artifact);
        return execute(command);
    }

    private Bundle config(long generation, StartupProfile.Stage stage) {
        Bundle config = new Bundle(artifact);
        config.putInt("startupSdk", 1);
        config.putString("package", PKG);
        config.putString("process", PKG);
        config.putString("scriptId", id);
        config.putLong("generation", generation);
        config.putString("stage", stage.name());
        return config;
    }

    private Bundle arm(long generation, StartupProfile.Stage stage) throws Exception {
        Bundle result = control.armStartup(config(generation, stage));
        check("ARMED".equals(result.getString("code")), "Startup publish: " + result);
        check(artifact.getString("sha256").equals(result.getString("sha256")), "Startup changed artifact");
        return result;
    }

    private void restart() throws Exception {
        String old = target == null ? null : target.getString("instance");
        shell("am force-stop " + PKG);
        shell("am start -W -n " + PKG + "/" + PKG + ".SecondaryActivity");
        target = null;
        long until = SystemClock.elapsedRealtime() + 20000;
        do {
            control.pulse();
            for (Bundle item : control.inventory().<Bundle>getParcelableArrayList("targets"))
                if (PKG.equals(item.getString("package"))
                        && PKG.equals(item.getString("process"))
                        && !Objects.equals(old, item.getString("instance"))) target = item;
            if (target == null) Thread.sleep(100);
        } while (target == null && SystemClock.elapsedRealtime() < until);
        check(target != null, "Fresh process did not register");
        if (Build.VERSION.SDK_INT >= 36) shell("am unfreeze --sticky " + target.getInt("pid"));
        check(read("describe", target).getInt("startupSdk") == 1, "Target startup capability missing");
    }

    private void ready(int expected) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        while (phases().getInt("ready") < expected && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        check(phases().getInt("ready") == expected, "Readiness count: " + phases());
    }

    private void drain(Bundle session) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        Bundle state;
        do {
            state = read("status", session);
            if (state.getBoolean("complete")) return;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Session not drained: " + state);
    }

    private void stopCurrent() throws Exception {
        Bundle stop = command("STOP", target.getString("instance"), id, active.getLong("generation"));
        stop.putString("sessionId", active.getString("sessionId"));
        check("OK".equals(execute(stop).getString("code")), "STOP acknowledgement");
        drain(active);
    }

    private Bundle compile(boolean failure) throws Exception {
        if (document == null) {
            var doc = library.create();
            document = doc.id;
            id = doc.scriptId();
        }
        String source = "package scripts; import io.github.xiaotong6666.meowscope.scriptapi.*; "
                + "public class Main implements DynamicScript { private Class<?> probe; "
                + "private void ready(String name) { try { probe.getMethod(\"ready\",String.class).invoke(null,name); } "
                + "catch(Exception e) { throw new RuntimeException(e); }} "
                + "public void onStart(ScriptContext c) throws Exception { "
                + "probe=c.findClass(\"" + PKG
                + ".PhaseProbe\"); probe.getMethod(\"started\",long.class).invoke(null,c.generation()); "
                + (failure
                        ? "throw new IllegalStateException(\"startup failure fixture\");"
                        : "c.hook(probe.getDeclaredMethod(\"phase\",String.class),\"phase\",chain -> \"h\"+c.generation()+\":\"+chain.proceed()); "
                                + "c.hook(probe.getDeclaredMethod(\"firstJni\"),\"jni\",chain -> ((Integer)chain.proceed())+(int)(100*c.generation())); "
                                + "c.whenReady(ResourceRequest.application(),value -> { if(!(value instanceof android.app.Application)) throw new AssertionError(); ready(\"application\"); }); "
                                + "c.whenReady(ResourceRequest.classNamed(\"" + PKG
                                + ".PhaseProbe\"),value -> { if(value!=probe) throw new AssertionError(); ready(\"class\"); }); "
                                + "c.whenReady(ResourceRequest.library(\"libmeowscope_startup_fixture.so\"),value -> ready(\"library\")); ")
                + "} public void onStop(ScriptContext c) throws Exception { probe.getMethod(\"stopped\",long.class).invoke(null,c.generation()); }}";
        var doc = library.save(document, "INTEGRATION startup acceptance", "scripts.Main", source);
        CompilationManager compiler = CompilationManager.get(context);
        compiler.compile(doc);
        long until = SystemClock.elapsedRealtime() + 70000;
        while (compiler.busy() && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        check(!compiler.busy() && library.load(document).compiled(), "Compilation: " + compiler.message(document));
        try (InputStream in = library.openCompiled(document)) {
            Bundle staged = control.stage(in);
            if (!existingUploads.contains(staged.getString("file"))) uploads.add(staged.getString("file"));
            return staged;
        }
    }

    private void coverage(long generation, boolean factory) {
        List<String> events = phases().getStringArrayList("events");
        for (String name : List.of("application-constructor", "attach", "provider-create", "application-create"))
            check(
                    events.contains(name + "=h" + generation + ":original"),
                    "Missing early coverage " + name + ": " + events);
        for (String name : List.of("factory-constructor", "factory-loader"))
            check(
                    events.contains(name + "=" + (factory ? "h" + generation + ":" : "") + "original"),
                    "Factory stage: " + events);
        check(events.contains("jni=" + (7 + 100 * generation)), "First JNI not intercepted: " + events);
        check(
                events.indexOf("start=" + generation)
                        < events.indexOf("application-constructor=h" + generation + ":original"),
                "Entry after Application");
        check(phases().getInt("starts") == 1, "Startup entry repeated");
        progress("coverage generation=" + generation + " " + events);
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        return new StartupDeploymentHarness(instrumentation).run();
    }

    private Bundle processFacts(String role) throws Exception {
        return processFacts(processEndpoint(role));
    }

    private IBinder processEndpoint(String role) {
        Bundle connection =
                context.getContentResolver().call(Uri.parse("content://" + PKG + ".observe"), "process", role, null);
        return connection.getBinder("endpoint");
    }

    private Bundle processFacts(IBinder endpoint) throws Exception {
        Parcel request = Parcel.obtain(), response = Parcel.obtain();
        try {
            request.writeInterfaceToken("meowscope.process.fixture.v1");
            check(
                    endpoint.transact(IBinder.FIRST_CALL_TRANSACTION, request, response, 0),
                    "Fixture transaction refused");
            response.readException();
            return response.readBundle(getClass().getClassLoader());
        } finally {
            request.recycle();
            response.recycle();
        }
    }

    private Bundle processTarget(String name, int pid) throws Exception {
        long until = SystemClock.elapsedRealtime() + 20000;
        do {
            control.pulse();
            for (Bundle item : control.inventory().<Bundle>getParcelableArrayList("targets"))
                if (PKG.equals(item.getString("package"))
                        && name.equals(item.getString("process"))
                        && pid == item.getInt("pid")) {
                    if (Build.VERSION.SDK_INT >= 36) shell("am unfreeze --sticky " + pid);
                    return item;
                }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Process did not register: " + name + " pid=" + pid);
    }

    static Bundle multiprocess(Instrumentation instrumentation) throws Exception {
        return new StartupDeploymentHarness(instrumentation).runMultiprocess("ordinary", false);
    }

    static Bundle processExtensionUnsupported(Instrumentation instrumentation) throws Exception {
        StartupDeploymentHarness test = new StartupDeploymentHarness(instrumentation);
        test.awaitService();
        String profiles = test.control.startupProfiles().getString("profiles");
        Set<String> scope = new HashSet<>(test.serviceForCleanup().getScope());
        test.check(
                "UNSUPPORTED".equals(test.control.debugProcessCapabilities().getString("code")),
                "Old framework claimed process extension support");
        test.check(
                "UNSUPPORTED"
                        .equals(test.control.enableDebugProcesses(PKG, true).getString("code")),
                "Old framework accepted isolated injection");
        test.check(
                "UNSUPPORTED"
                        .equals(test.control.enableDebugProcesses(PKG, false).getString("code")),
                "Old framework accepted isolated role configuration");
        test.check(
                scope.equals(new HashSet<>(test.serviceForCleanup().getScope())),
                "Unsupported operation changed scope");
        test.check(
                profiles.equals(test.control.startupProfiles().getString("profiles")),
                "Unsupported operation changed startup profiles");
        Bundle result = new Bundle();
        result.putString("stream", "INTEGRATION PROCESS REJECTION PASS checks=" + test.checks + "\n");
        return result;
    }

    static Bundle isolated(Instrumentation instrumentation, boolean appZygote, boolean verifyScopeRemoval)
            throws Exception {
        return new StartupDeploymentHarness(instrumentation)
                .runMultiprocess(appZygote ? "app-zygote" : "isolated", verifyScopeRemoval);
    }

    private Bundle runMultiprocess(String role, boolean verifyScopeRemoval) throws Exception {
        String original = null;
        boolean isolated = !role.equals("ordinary"), previousDebug = false, debugChanged = false;
        String suffix = isolated ? (role.equals("app-zygote") ? ":zygote_child" : ":isolated") : ":worker";
        try {
            awaitService();
            if (isolated) {
                Bundle permission = control.enableDebugProcesses(PKG, true);
                check("OK".equals(permission.getString("code")), "Debug role unavailable: " + permission);
                previousDebug = permission.getBoolean("previous");
                debugChanged = true;
            }
            original = control.startupProfiles().getString("profiles");
            existingUploads = new HashSet<>(Arrays.asList(serviceForCleanup().listRemoteFiles()));
            artifact = compile(false);
            progress("multiprocess same artifact " + artifact.getString("sha256"));
            Bundle profile = config(1, StartupProfile.Stage.PACKAGE_READY);
            profile.putString("process", "*");
            check("ARMED".equals(control.armStartup(profile).getString("code")), "Wildcard profile not armed");
            restart();
            Bundle mainTarget = target, mainSession = current();
            check("ACTIVE".equals(mainSession.getString("state")), "Main startup inactive: " + mainSession);
            coverage(1, false);
            Bundle worker = processFacts(role);
            check(worker.getInt("pid") != mainTarget.getInt("pid"), "Worker reused main PID");
            check((worker.getInt("uid") == mainTarget.getInt("uid")) != isolated, "Worker UID/role mismatch");
            if (role.equals("app-zygote")) {
                check(
                        worker.getInt("preloadPid") > 0 && worker.getInt("preloadPid") != worker.getInt("pid"),
                        "Missing actual App Zygote parent identity");
                check(
                        worker.getInt("preloadPid") == worker.getInt("ppid")
                                && worker.getInt("preloadUid") == mainTarget.getInt("uid")
                                && worker.getLong("preloadStartTicks") > 0,
                        "Preload snapshot differs from actual parent");
            } else check(worker.getInt("preloadPid") == 0, "Worker claimed App Zygote preload");
            String workerName = worker.getString("process");
            check(
                    workerName != null
                            && (workerName.equals(PKG + suffix) || workerName.startsWith(PKG + suffix + ":")),
                    "Unexpected fixture process name: " + workerName);
            target = processTarget(workerName, worker.getInt("pid"));
            if (isolated) {
                check(target.getInt("ownerUid") == mainTarget.getInt("uid"), "Trusted owner UID mismatch");
                check(
                        target.getInt("uid") == worker.getInt("uid") && target.getLong("startTicks") > 0,
                        "Missing kernel process identity");
                check(target.getString("domain").startsWith("u:r:isolated_app:"), "Wrong isolated domain");
                check(
                        target.getString("role")
                                .equals(role.equals("app-zygote") ? "APP_ZYGOTE_CHILD" : "ISOLATED_CHILD"),
                        "Wrong trusted role");
                Bundle forged = new Bundle(target);
                for (String key : List.of("role", "domain", "creation", "ownerUid", "startTicks")) forged.remove(key);
                forged.putBinder("endpoint", new Binder());
                boolean denied = false;
                try {
                    control.register(forged, worker.getInt("uid"), worker.getInt("pid"));
                } catch (SecurityException expected) {
                    denied = true;
                }
                check(denied, "Ordinary registration trusted an isolated owner assertion");
            }
            Bundle workerTarget = target, workerSession = current();
            check(!target.getString("instance").equals(mainTarget.getString("instance")), "Shared process instance");
            check("ACTIVE".equals(workerSession.getString("state")), "Worker startup inactive: " + workerSession);
            check(workerSession.getLong("generation") == 1, "Wrong worker generation");
            check(
                    !workerSession.getString("sessionId").equals(mainSession.getString("sessionId")),
                    "Shared session ID");
            check(
                    "h1:original".equals(worker.getString("value")) && worker.getInt("starts") == 1,
                    "Worker startup not exactly once");
            check(
                    worker.getStringArrayList("events").contains("application-constructor=h1:original"),
                    "Worker missed Application constructor");
            check(worker.getStringArrayList("events").contains("jni=107"), "Worker missed first JNI");
            Bundle wrongProcess = new Bundle(workerSession);
            wrongProcess.putString("instance", mainTarget.getString("instance"));
            check(
                    "UNKNOWN_SESSION".equals(read("status", wrongProcess).getString("code")),
                    "Worker session accepted by main");
            for (int i = 0; i < 3; i++) {
                control.pulse();
                check(
                        workerSession.getString("sessionId").equals(current().getString("sessionId")),
                        "Reconnect recreated worker session");
            }
            active = deploy(2);
            check(
                    "ACTIVE".equals(active.getString("state")) && active.getLong("generation") == 2,
                    "Worker update failed: " + active);
            drain(workerSession);
            worker = processFacts(role);
            check("h2:original".equals(worker.getString("value")), "Worker update missing");
            check(worker.getInt("starts") == 2 && worker.getInt("stops") == 1, "Worker update lifecycle");
            target = mainTarget;
            check(
                    mainSession.getString("sessionId").equals(current().getString("sessionId")),
                    "Worker update replaced main session");
            check(
                    "h1:original".equals(phases().getString("value")) && phases().getInt("starts") == 1,
                    "Worker update reached main");
            Bundle peerSession = null;
            if (role.equals("app-zygote")) {
                Bundle peer = processFacts("app-zygote-peer");
                check(
                        peer.getInt("preloadPid") == worker.getInt("preloadPid")
                                && peer.getInt("ppid") == worker.getInt("preloadPid")
                                && peer.getLong("preloadStartTicks") == worker.getLong("preloadStartTicks"),
                        "Concurrent children did not reuse the same parent birth");
                check(
                        peer.getInt("pid") != worker.getInt("pid") && peer.getInt("uid") != worker.getInt("uid"),
                        "Peer reused child UID/PID");
                target = processTarget(peer.getString("process"), peer.getInt("pid"));
                peerSession = current();
                check(
                        "APP_ZYGOTE_CHILD".equals(target.getString("role"))
                                && !target.getString("instance").equals(workerTarget.getString("instance"))
                                && !target.getString("creation").equals(workerTarget.getString("creation")),
                        "Peer inherited runtime/birth identity");
                check(
                        "ACTIVE".equals(peerSession.getString("state"))
                                && peerSession.getLong("generation") == 1
                                && !peerSession.getString("sessionId").equals(active.getString("sessionId")),
                        "Peer inherited first child's session/update");
                check(
                        "h1:original".equals(peer.getString("value"))
                                && peer.getInt("starts") == 1
                                && peer.getInt("stops") == 0,
                        "Peer inherited first child's script state");
                progress("zygote parent reused pid=" + peer.getInt("preloadPid") + " startTicks="
                        + peer.getLong("preloadStartTicks") + " with independent child runtimes");
                target = mainTarget;
            }
            control.disableStartup(PKG, "*", id);
            drain(mainSession);
            drain(active);
            check("original".equals(phases().getString("value")), "Wildcard disable left main hook");
            check("original".equals(processFacts(role).getString("value")), "Wildcard disable left worker hook");
            if (peerSession != null) {
                drain(peerSession);
                check(
                        "original".equals(processFacts("app-zygote-peer").getString("value")),
                        "Wildcard disable left peer hook");
            }
            restart();
            check(
                    !mainTarget.getString("instance").equals(target.getString("instance")),
                    "Restart retained main identity");
            check(phases().getInt("starts") == 0, "Disabled profile restarted main");
            worker = processFacts(role);
            Bundle nextWorker = processTarget(worker.getString("process"), worker.getInt("pid"));
            check(
                    !workerTarget.getString("instance").equals(nextWorker.getString("instance")),
                    "Restart retained worker identity");
            check(worker.getInt("starts") == 0, "Disabled profile restarted worker");
            workerTarget.putString("scriptId", id);
            check(
                    "TARGET_UNAVAILABLE"
                            .equals(control.route("current", workerTarget).getString("code")),
                    "Dead worker remains routable");
            if (role.equals("app-zygote")) {
                int oldParent = worker.getInt("preloadPid");
                long oldBirth = worker.getLong("preloadStartTicks");
                shell("am force-stop " + PKG);
                long until = SystemClock.elapsedRealtime() + 15000;
                String present;
                do {
                    present = shell("sh -c 'if test -d /proc/" + oldParent + "; then echo LIVE; else echo GONE; fi'");
                    if ("GONE".equals(present)) break;
                    Thread.sleep(100);
                } while (SystemClock.elapsedRealtime() < until);
                check("GONE".equals(present), "Old App Zygote parent did not exit");
                restart();
                worker = processFacts(role);
                check(
                        worker.getInt("ppid") == worker.getInt("preloadPid")
                                && (worker.getInt("preloadPid") != oldParent
                                        || worker.getLong("preloadStartTicks") != oldBirth),
                        "App Zygote parent birth was reused after exit");
                nextWorker = processTarget(worker.getString("process"), worker.getInt("pid"));
                check(
                        worker.getInt("starts") == 0
                                && !nextWorker.getString("instance").equals(workerTarget.getString("instance")),
                        "Recreated parent revived a disabled script or child runtime");
                progress("zygote parent recreated pid=" + worker.getInt("preloadPid") + " startTicks="
                        + worker.getLong("preloadStartTicks"));
            }
            // Only revoke a scope introduced by this runner, and never remove pre-existing profiles.
            if (isolated
                    && verifyScopeRemoval
                    && StartupProfile.decode(original).stream().noneMatch(p -> p.packageName.equals(PKG))) {
                target = nextWorker;
                active = deploy(1);
                check("ACTIVE".equals(active.getString("state")), "Revocation fixture not active");
                IBinder proof = processEndpoint(role);
                check("h1:original".equals(processFacts(proof).getString("value")), "No hook before scope removal");
                control.enableDebugProcesses(PKG, previousDebug);
                debugChanged = false;
                Bundle removed = control.removeScope(PKG);
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while ("REVOKE_PENDING".equals(removed.getString("code")) && SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(100);
                    removed = control.removeScope(PKG);
                }
                check("OK".equals(removed.getString("code")), "Isolated revoke not acknowledged: " + removed);
                Bundle stopped;
                do {
                    stopped = processFacts(proof);
                    if ("original".equals(stopped.getString("value")) && stopped.getInt("stops") == 1) break;
                    Thread.sleep(50);
                } while (SystemClock.elapsedRealtime() < deadline);
                check(
                        "original".equals(stopped.getString("value")) && stopped.getInt("stops") == 1,
                        "Scope withdrawal did not stop isolated script");
                progress("isolated scope withdrawal revoked and drained live script");
            }
            Bundle output = new Bundle();
            output.putString(
                    "stream",
                    "INTEGRATION "
                            + (isolated ? (role.equals("app-zygote") ? "ZYGOTE CHILD" : "ISOLATED") : "MULTIPROCESS")
                            + " PASS checks=" + checks + "\n");
            return output;
        } finally {
            if (id != null) control.disableStartup(PKG, "*", id);
            shell("am force-stop " + PKG);
            if (debugChanged) control.enableDebugProcesses(PKG, previousDebug);
            deleteOwnedUploads(uploads);
            if (document != null) library.delete(document);
            if (original != null)
                check(
                        original.equals(control.startupProfiles().getString("profiles"))
                                || StartupProfile.decode(original).isEmpty()
                                        && StartupProfile.decode(control.startupProfiles()
                                                        .getString("profiles"))
                                                .isEmpty(),
                        "Unrelated profiles changed");
        }
    }

    private void awaitService() throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        while (serviceForCleanup() == null && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
        check(serviceForCleanup() != null, "Framework service not ready");
    }

    private File recoveryFile() {
        return new File(context.getFilesDir(), "stop-recovery-fixture.json");
    }

    private void saveRecovery(String original) throws Exception {
        JSONObject data = new JSONObject()
                .put("document", document)
                .put("script", id)
                .put("instance", target.getString("instance"))
                .put("pid", target.getInt("pid"))
                .put("uid", target.getInt("uid"))
                .put("session", active.getString("sessionId"))
                .put("generation", active.getLong("generation"))
                .put("uploads", new JSONArray(uploads))
                .put("original", original);
        try (FileOutputStream output = new FileOutputStream(recoveryFile())) {
            output.write(data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.getFD().sync();
        }
    }

    private JSONObject restoreRecovery() throws Exception {
        JSONObject data;
        try (InputStream input = new FileInputStream(recoveryFile())) {
            data = new JSONObject(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        document = data.getString("document");
        id = data.getString("script");
        for (int i = 0; i < data.getJSONArray("uploads").length(); i++)
            uploads.add(data.getJSONArray("uploads").getString(i));
        target = new Bundle();
        target.putString("instance", data.getString("instance"));
        target.putString("package", PKG);
        target.putString("process", PKG);
        target.putInt("pid", data.getInt("pid"));
        target.putInt("uid", data.getInt("uid"));
        active = new Bundle();
        active.putString("instance", data.getString("instance"));
        active.putString("scriptId", id);
        active.putString("sessionId", data.getString("session"));
        active.putLong("generation", data.getLong("generation"));
        return data;
    }

    /** Three host-orchestrated invocations: freeze+disable, real controller process death, thaw+verify. */
    static Bundle recovery(Instrumentation instrumentation, String phase) throws Exception {
        StartupDeploymentHarness test = new StartupDeploymentHarness(instrumentation);
        test.awaitService();
        test.check(Build.VERSION.SDK_INT >= 36, "Recovery freezer fixture requires API 36+");
        Bundle output = new Bundle();
        if (phase.equals("prepare")) {
            test.checks += StartupStopStoreHarness.run(test.context);
            test.check(!test.recoveryFile().exists(), "A previous recovery fixture needs cleanup");
            String original = test.control.startupProfiles().getString("profiles");
            test.existingUploads =
                    new HashSet<>(Arrays.asList(test.serviceForCleanup().listRemoteFiles()));
            test.artifact = test.compile(false);
            test.restart();
            test.active = test.deploy(1);
            test.check("ACTIVE".equals(test.active.getString("state")), "Recovery live deploy failed");
            test.ready(3);
            test.arm(1, StartupProfile.Stage.PACKAGE_READY);
            test.saveRecovery(original);
            int pid = test.target.getInt("pid");
            test.shell("am freeze --sticky " + pid);
            test.check("true".equals(test.shell("am isfrozen " + pid)), "Target was not frozen");
            test.control.disableStartup(PKG, PKG, test.id);
            test.check(test.control.startupProfiles().getInt("pendingStops") > 0, "No durable stop intent");
            output.putString("stream", "INTEGRATION RECOVERY PREPARED pid=" + pid + " checks=" + test.checks + "\n");
            return output;
        }
        JSONObject saved = test.restoreRecovery();
        if (phase.equals("dead")) {
            long until = SystemClock.elapsedRealtime() + 15000;
            while (test.control.startupProfiles().getInt("pendingStops") != 0 && SystemClock.elapsedRealtime() < until)
                Thread.sleep(100);
            test.check(
                    test.control.startupProfiles().getInt("pendingStops") == 0,
                    "Offline target death left an orphan stop intent");
            test.restart();
            test.check(test.phases().getInt("starts") == 0, "Dead target's disabled profile revived");
            output.putString("stream", "INTEGRATION RECOVERY DEATH PASS checks=" + test.checks + "\n");
            return output;
        }
        if (phase.equals("verify")) {
            test.check(
                    test.control.startupProfiles().getInt("pendingStops") > 0, "Controller restart lost pending stop");
            test.shell("am unfreeze --sticky " + test.target.getInt("pid"));
            String expected = saved.getString("instance");
            long until = SystemClock.elapsedRealtime() + 20000;
            boolean registered = false;
            do {
                test.control.pulse();
                for (Bundle item : test.control.inventory().<Bundle>getParcelableArrayList("targets")) {
                    if (expected.equals(item.getString("instance"))) {
                        test.target = item;
                        registered = true;
                    }
                }
                if (!registered) Thread.sleep(100);
            } while (!registered && SystemClock.elapsedRealtime() < until);
            test.check(registered, "Exact target instance did not reconnect");
            test.drain(test.active);
            until = SystemClock.elapsedRealtime() + 10000;
            while (test.control.startupProfiles().getInt("pendingStops") != 0 && SystemClock.elapsedRealtime() < until)
                Thread.sleep(50);
            test.check(
                    test.control.startupProfiles().getInt("pendingStops") == 0, "Recovered stop was not acknowledged");
            test.check("original".equals(test.phases().getString("value")), "Recovered stop left hooks active");
            test.check(
                    test.phases().getInt("starts") == 1 && test.phases().getInt("stops") == 1,
                    "Recovery reran script lifecycle");
            test.restart();
            test.check(test.phases().getInt("starts") == 0, "Disabled profile revived after recovery");
            output.putString("stream", "INTEGRATION RECOVERY PASS checks=" + test.checks + "\n");
            return output;
        }
        if (!phase.equals("cleanup")) throw new IllegalArgumentException("Unknown recovery phase");
        try {
            test.shell("am unfreeze --sticky " + saved.getInt("pid"));
        } catch (Throwable ignored) {
        }
        test.control.disableStartup(PKG, PKG, test.id);
        test.shell("am force-stop " + PKG);
        test.deleteOwnedUploads(test.uploads);
        test.library.delete(test.document);
        test.check(
                saved.getString("original")
                                .equals(test.control.startupProfiles().getString("profiles"))
                        || StartupProfile.decode(saved.getString("original")).isEmpty()
                                && StartupProfile.decode(
                                                test.control.startupProfiles().getString("profiles"))
                                        .isEmpty(),
                "Unrelated profiles changed");
        test.check(test.recoveryFile().delete(), "Recovery fixture state cleanup failed");
        output.putString("stream", "INTEGRATION RECOVERY CLEANUP PASS\n");
        return output;
    }

    private Bundle run() throws Exception {
        String original = null;
        try {
            long until = SystemClock.elapsedRealtime() + 15000;
            while (true)
                try {
                    original = control.startupProfiles().getString("profiles");
                    break;
                } catch (IllegalStateException offline) {
                    if (SystemClock.elapsedRealtime() >= until) throw offline;
                    Thread.sleep(100);
                }
            existingUploads = new HashSet<>(Arrays.asList(serviceForCleanup().listRemoteFiles()));
            artifact = compile(false);
            progress("compiled digest=" + artifact.getString("sha256"));
            restart();
            check(phases().getStringArrayList("events").contains("jni=7"), "Baseline JNI changed");
            active = deploy(1);
            check("ACTIVE".equals(active.getString("state")), "Live deploy: " + active);
            ready(3);
            check(phases().getInt("starts") == 1, "Live start count");
            check(
                    phases().getStringArrayList("events").contains("application-create=original"),
                    "Live mode pretended to observe earlier startup");
            Bundle replay = deploy(1);
            check(
                    active.getString("sessionId").equals(replay.getString("sessionId"))
                            && phases().getInt("starts") == 1,
                    "Same generation replayed");
            Bundle published = arm(1, StartupProfile.Stage.PACKAGE_READY);
            check(
                    published.getLong("revision")
                            == arm(1, StartupProfile.Stage.PACKAGE_READY).getLong("revision"),
                    "Idempotent arm changed revision");
            check(phases().getInt("starts") == 1, "ARMED ran another entry in live process");
            Bundle corrupt = config(2, StartupProfile.Stage.PACKAGE_READY);
            corrupt.putInt("size", artifact.getInt("size") + 1);
            try {
                control.armStartup(corrupt);
                throw new AssertionError("Corrupt startup artifact accepted");
            } catch (IOException expected) {
                checks++;
            }
            Bundle overlap = config(2, StartupProfile.Stage.PACKAGE_READY);
            overlap.putString("process", "*");
            try {
                control.armStartup(overlap);
                throw new AssertionError("Overlapping startup selectors accepted");
            } catch (IllegalArgumentException expected) {
                checks++;
            }
            restart();
            active = current();
            check(
                    "ACTIVE".equals(active.getString("state")) && active.getLong("generation") == 1,
                    "Startup not active: " + active);
            ready(3);
            coverage(1, false);
            control.pulse();
            for (int i = 0; i < 3; i++)
                check(
                        active.getString("sessionId").equals(current().getString("sessionId")),
                        "Reconnection created new session");
            check(phases().getInt("starts") == 1, "Reconnect re-executed entry");
            arm(2, StartupProfile.Stage.PACKAGE_READY);
            Bundle old = active;
            active = deploy(2);
            drain(old);
            ready(6);
            check(phases().getInt("starts") == 2 && phases().getInt("stops") == 1, "Live update lifecycle count");
            check("STALE_SESSION".equals(deploy(1).getString("code")), "Old startup generation revived");
            if (Build.VERSION.SDK_INT >= 36) {
                frozenDisable();
                arm(2, StartupProfile.Stage.PACKAGE_READY);
            } else stopCurrent();
            check("original".equals(phases().getString("value")), "STOP did not restore original");
            check(
                    StartupProfile.decode(control.startupProfiles().getString("profiles")).stream()
                            .anyMatch(p -> p.scriptId.equals(id) && p.generation == 2),
                    "Stop-current removed future configuration");
            restart();
            active = current();
            ready(3);
            coverage(2, false);
            control.disableStartup(PKG, PKG, id);
            drain(active);
            check("original".equals(phases().getString("value")), "Disable left current hooks active");
            restart();
            check(phases().getInt("starts") == 0, "Disabled profile ran at next startup");
            arm(3, StartupProfile.Stage.PACKAGE_LOADED);
            restart();
            active = current();
            ready(3);
            coverage(3, true);
            control.disableStartup(PKG, PKG, id);
            drain(active);
            artifact = compile(true);
            progress("failure fixture digest=" + artifact.getString("sha256"));
            arm(4, StartupProfile.Stage.PACKAGE_READY);
            restart();
            active = current();
            drain(active);
            check("FAILED".equals(current().getString("state")), "Failed startup not visible");
            check(phases().getInt("starts") == 1, "Failed startup entry count");
            check(
                    !"ACTIVE".equals(deploy(4).getString("state")) && phases().getInt("starts") == 1,
                    "Failed generation reran");
            Bundle output = new Bundle();
            output.putString("stream", "INTEGRATION STARTUP PASS checks=" + checks + "\n");
            return output;
        } finally {
            if (id != null) control.disableStartup(PKG, PKG, id);
            shell("am force-stop " + PKG);
            deleteOwnedUploads(uploads);
            if (document != null) library.delete(document);
            if (original != null)
                check(
                        original.equals(control.startupProfiles().getString("profiles"))
                                || StartupProfile.decode(original).isEmpty()
                                        && StartupProfile.decode(control.startupProfiles()
                                                        .getString("profiles"))
                                                .isEmpty(),
                        "Unrelated startup profiles changed");
        }
    }
}
