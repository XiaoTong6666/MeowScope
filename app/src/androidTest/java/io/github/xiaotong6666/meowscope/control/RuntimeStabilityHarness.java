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
import android.content.*;
import android.net.Uri;
import android.os.*;
import io.github.xiaotong6666.meowscope.editor.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

/** Actual ART compiler, service SDK, oneway transport, LSP and an independent target APK. */
final class RuntimeStabilityHarness {
    private static final String TARGET = MODULE + ".secondary";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private final ScriptLibrary library;
    private final CompilationManager compiler;
    private final SharedPreferences proof;
    private Bundle target, artifact;
    private String document, scriptId;
    private int checks;

    private RuntimeStabilityHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
        library = ScriptLibrary.get(context);
        compiler = CompilationManager.get(context);
        proof = context.getSharedPreferences("stability-acceptance", 0);
    }

    static Bundle run(Instrumentation instrumentation, String phase) throws Exception {
        return new RuntimeStabilityHarness(instrumentation).run(phase);
    }

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private void code(Bundle result, String expected) {
        check(expected.equals(result.getString("code")), "Expected " + expected + ": " + result);
    }

    private Bundle probe(String operation) {
        return context.getContentResolver().call(Uri.parse("content://" + TARGET + ".observe"), operation, null, null);
    }

    private String value() {
        return probe("value").getString("value");
    }

    private String shell(String command) throws Exception {
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.getUiAutomation().executeShellCommand(command))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void target() throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            try {
                ArrayList<Bundle> targets = control.inventory().getParcelableArrayList("targets");
                if (targets != null)
                    for (Bundle item : targets)
                        if (TARGET.equals(item.getString("package"))) {
                            target = item;
                            if (Build.VERSION.SDK_INT >= 36) shell("am unfreeze --sticky " + target.getInt("pid"));
                            return;
                        }
            } catch (IllegalStateException notReady) {
                /* Normal SDK connection. */
            }
            Thread.sleep(80);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Target did not register");
    }

    private Bundle read(String operation, Bundle arguments) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        Bundle result;
        do {
            result = control.route(operation, arguments);
            if (!"WAITING_FOR_TARGET".equals(result.getString("code"))) return result;
            Thread.sleep(40);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Read timed out: " + result);
    }

    private Bundle execute(Bundle command) throws Exception {
        Bundle result = control.route("submit", command);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (Arrays.asList("WAITING_FOR_TARGET", "QUEUED", "RUNNING").contains(result.getString("code"))
                && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(40);
            result = control.route("result", command);
        }
        return result;
    }

    private Bundle deployCommand(long generation) {
        Bundle command = command("DEPLOY", target.getString("instance"), scriptId, generation);
        command.putAll(artifact);
        return command;
    }

    private Bundle deploy(long generation) throws Exception {
        Bundle session = execute(deployCommand(generation));
        code(session, "OK");
        check("ACTIVE".equals(session.getString("state")), "Not active: " + session);
        return session;
    }

    private Bundle status(Bundle session) throws Exception {
        Bundle result = read("status", session);
        code(result, "OK");
        return result;
    }

    private Bundle drained(Bundle session) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        Bundle result;
        do {
            result = status(session);
            if (result.getBoolean("complete")) return result;
            Thread.sleep(40);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Cleanup did not drain: " + result);
    }

    private void stop(Bundle session) throws Exception {
        Bundle command = command("STOP", target.getString("instance"), scriptId, session.getLong("generation"));
        command.putString("sessionId", session.getString("sessionId"));
        code(execute(command), "OK");
        check("STOPPED".equals(drained(session).getString("state")), "Unexpected terminal failure");
    }

    private Bundle observe(String key) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            Bundle result = probe("stability-state");
            if (result.getBoolean(key)) {
                check(true, key);
                return result;
            }
            Thread.sleep(40);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Fixture barrier timed out: " + key);
    }

    private void compile(String source, boolean success) throws Exception {
        var doc = library.save(document, "STABILITY acceptance", "scripts.Main", source);
        compiler.compile(doc);
        long until = SystemClock.elapsedRealtime() + 70000;
        while (compiler.busy() && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        check(!compiler.busy(), "Compiler did not drain");
        var result = library.load(document);
        check(
                result.compiled() == success,
                "Unexpected compilation result: " + result.diagnostics + " " + compiler.message(document));
        if (success)
            try (InputStream input = library.openCompiled(document)) {
                artifact = control.stage(input);
            }
        else check(result.diagnostics.contains("ERROR"), "Compile error was not diagnosable");
    }

    private String source() throws Exception {
        try (InputStream input = instrumentation.getContext().getAssets().open("stability/Main.java")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void save(Bundle session) {
        check(
                proof.edit()
                        .putString("document", document)
                        .putString("scriptId", scriptId)
                        .putString("instance", target.getString("instance"))
                        .putInt("pid", target.getInt("pid"))
                        .putString("sessionId", session.getString("sessionId"))
                        .putLong("generation", session.getLong("generation"))
                        .commit(),
                "Proof persistence");
    }

    private Bundle previous() {
        document = proof.getString("document", "");
        scriptId = proof.getString("scriptId", "");
        Bundle result = new Bundle();
        for (String key : new String[] {"instance", "scriptId", "sessionId"})
            result.putString(key, proof.getString(key, ""));
        result.putLong("generation", proof.getLong("generation", 0));
        return result;
    }

    private void seed() throws Exception {
        probe("stability-arm");
        var doc = library.create();
        document = doc.id;
        scriptId = doc.scriptId();
        compile(source(), true);
        Bundle first = deploy(1);
        observe("taskEntered");
        probe("stability-hold");
        observe("callbackEntered");
        Bundle second = deploy(2);
        Bundle pending = status(first);
        check(
                "STOPPING".equals(pending.getString("state")) && !pending.getBoolean("complete"),
                "Old work falsely declared complete");
        check(status(second).getInt("retiring") == 1, "New generation hid pending old cleanup");
        check(value().equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "New generation stacked or blocked");
        check(probe("stability-state").getInt("closed") == 0, "Resource closed under old callback/task");
        probe("stability-release-callback");
        check(
                observe("callbackDone").getString("heldResult").equals("g1[MEOWSCOPE_DEPLOYMENT_TARGEThold]"),
                "Entered callback lost its snapshot");
        check(!status(first).getBoolean("complete"), "Interrupt confused with task completion");
        probe("stability-release-task");
        drained(first);
        Bundle observed = probe("stability-state");
        check(observed.getInt("closed") == 1 && observed.getInt("stopped") == 1, "Old cleanup not exactly once");
        check(
                observed.getInt("queued") == 0 && observed.getInt("interrupted") > 0,
                "Queued task ran / interrupt not requested");
        check(status(second).getInt("retiring") == 0, "Old cleanup still reported after drain");
        compile("package scripts; public class Main { void broken() { int value = ; } }", false);
        check(value().equals("g2[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Compile failure damaged healthy target");
        compile(source(), true);
        List<Bundle> commands = new ArrayList<>();
        for (int generation : new int[] {6, 3, 8, 5, 4, 7}) commands.add(deployCommand(generation));
        ExecutorService senders = Executors.newFixedThreadPool(6);
        List<Future<Bundle>> futures = new ArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        Bundle latest = null;
        try {
            for (Bundle command : commands)
                futures.add(senders.submit(() -> {
                    start.await();
                    return execute(command);
                }));
            start.countDown();
            for (int i = 0; i < futures.size(); i++) {
                Bundle result = futures.get(i).get(20, TimeUnit.SECONDS);
                check(
                        Arrays.asList("OK", "STALE_SESSION").contains(result.getString("code")),
                        "Concurrent command failed: " + result);
                if (commands.get(i).getLong("generation") == 8) {
                    code(result, "OK");
                    latest = result;
                }
            }
        } finally {
            senders.shutdownNow();
        }
        check(
                latest != null && value().equals("g8[MEOWSCOPE_DEPLOYMENT_TARGETx]"),
                "Highest generation did not win / hooks stacked");
        for (Bundle command : commands)
            if (command.getLong("generation") == 8)
                check(
                        execute(command).getString("sessionId").equals(latest.getString("sessionId")),
                        "Retry created new session");
        Bundle failed = execute(deployCommand(9));
        code(failed, "DEPLOY_FAILED");
        check("FAILED".equals(drained(failed).getString("state")), "Failed start not drained");
        check(failed.getString("message").endsWith("ScriptFailure"), "Start error unsafe or missing");
        check(value().equals("g8[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Failed start displaced healthy generation");
        check(
                probe("stability-throw").getString("exception", "").endsWith("ScriptFailure"),
                "Callback exception swallowed");
        Bundle error = status(latest);
        check(
                error.getLong("failureCount") == 1
                        && "callback".equals(error.getString("failurePhase"))
                        && error.getString("message").endsWith("ScriptFailure"),
                "Missing safe callback diagnosis: " + error);
        check("ACTIVE".equals(error.getString("state")), "Callback changed active-state contract");
        Bundle query = new Bundle(target);
        query.putInt("limit", 32);
        ArrayList<Bundle> logs = read("logs", query).getParcelableArrayList("lines");
        check(
                logs.stream().anyMatch(row -> row.getString("text").contains("ERROR phase=callback")),
                "Callback diagnostic log missing");
        save(latest);
        File scratch = new File(context.getCacheDir(), "compiler-jobs/stability-crash-residue/marker");
        scratch.getParentFile().mkdirs();
        Files.write(scratch.toPath(), new byte[] {1});
    }

    private void reconnect() throws Exception {
        Bundle old = previous();
        check(
                old.getString("instance").equals(target.getString("instance"))
                        && target.getInt("pid") == proof.getInt("pid", 0),
                "Controller death killed/restarted target");
        check(value().equals("g8[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "Reconnect lost active hook");
        Bundle current = status(old);
        check(
                "ACTIVE".equals(current.getString("state")) && current.getLong("failureCount") == 1,
                "Reconnect lost target status/diagnosis");
        check(library.load(document).compiled(), "Reconnect lost compiled document");
        File residue = new File(context.getCacheDir(), "compiler-jobs/stability-crash-residue/marker");
        long until = SystemClock.elapsedRealtime() + 5000;
        while (residue.exists() && SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        check(!residue.exists(), "Abandoned compiler scratch not recovered");
        Bundle observed = null;
        for (int i = 0; i < 3; i++) {
            observed = probe("stability-gc");
            Thread.sleep(100);
        }
        proof.edit()
                .putInt("hotLoaders", observed.getInt("loaders"))
                .putInt("hotLiveLoaders", observed.getInt("liveLoaders"))
                .commit();
        // Leave this exact active session for the target-death phase.
    }

    private void restart() throws Exception {
        Bundle old = previous();
        check(!old.getString("instance").equals(target.getString("instance")), "Target startup UUID reused");
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Dead target's hooks survived restart");
        code(read("status", old), "TARGET_UNAVAILABLE");
        Bundle wrong = new Bundle(old);
        wrong.putString("instance", target.getString("instance"));
        code(read("status", wrong), "UNKNOWN_SESSION");
        try (InputStream input = library.openCompiled(document)) {
            artifact = control.stage(input);
        }
        Bundle stale = deployCommand(10);
        stale.putString("instance", old.getString("instance"));
        code(execute(stale), "TARGET_UNAVAILABLE");
        Bundle fresh = deploy(1);
        check(value().equals("g1[MEOWSCOPE_DEPLOYMENT_TARGETx]"), "New startup failed to accept fresh generation");
        stop(fresh);
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Stop failed after target restart");
        Bundle observed = probe("stability-state");
        check(observed.getInt("closed") == 1 && observed.getInt("stopped") == 1, "Restart cleanup not exactly once");
        for (int i = 0; i < 3; i++) {
            observed = probe("stability-gc");
            Thread.sleep(100);
        }
        android.util.Log.i("meowscope-STABILITY", "STABILITY_LOADER_OBSERVATION " + observed);
        // Collection timing is not an acceptance condition; host ownership tests check deterministic release.
        proof.edit()
                .putInt("observedLoaders", observed.getInt("loaders"))
                .putInt("observedLiveLoaders", observed.getInt("liveLoaders"))
                .commit();
        library.delete(document);
    }

    private Bundle run(String phase) throws Exception {
        target();
        switch (phase) {
            case "stability-seed":
                seed();
                break;
            case "stability-reconnect":
                reconnect();
                break;
            case "stability-restart":
                restart();
                break;
            default:
                throw new IllegalArgumentException(phase);
        }
        Bundle result = new Bundle();
        result.putString(
                "stream",
                "STABILITY PASS phase=" + phase + " checks=" + checks + " target=" + target.getString("instance")
                        + (phase.equals("stability-reconnect")
                                ? " hotLoaders=" + proof.getInt("hotLoaders", -1) + " hotLiveLoaders="
                                        + proof.getInt("hotLiveLoaders", -1)
                                : "")
                        + (phase.equals("stability-restart")
                                ? " observedLoaders=" + proof.getInt("observedLoaders", -1) + " observedLiveLoaders="
                                        + proof.getInt("observedLiveLoaders", -1)
                                : "")
                        + "\n");
        return result;
    }
}
