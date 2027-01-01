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
import io.github.xiaotong6666.meowscope.protocol.IControlReply;
import io.github.xiaotong6666.meowscope.protocol.IScriptEndpoint;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Imports a real DEX + .so bundle through the same controller and LSP remote-file path as users. */
final class LspApiHarness {
    private static final String PKG = MODULE + ".testtarget";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private int checks;
    private String invoker = "UNTESTED";
    private String nativeUnhook = "UNTESTED";
    private int javaApiChecks;
    private boolean javaApiEarly;
    private boolean injectedExit;
    private String frozenExit = "SKIPPED_API_BELOW_36";

    private LspApiHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
    }

    private void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    private Bundle target(String previous) throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            try {
                control.pulse();
                for (Bundle target : control.inventory().<Bundle>getParcelableArrayList("targets"))
                    if (PKG.equals(target.getString("package"))
                            && !target.getString("instance").equals(previous)) return target;
            } catch (IllegalStateException unavailable) {
                if (!"LSP service API 102 unavailable".equals(unavailable.getMessage())) throw unavailable;
            }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Authenticated target missing");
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

    private Bundle probe(String method) {
        return context.getContentResolver().call(Uri.parse("content://" + PKG + ".deployment"), method, null, null);
    }

    private Bundle read(String operation, Bundle query) throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        Bundle result;
        do {
            result = control.route(operation, query);
            if (!"WAITING_FOR_TARGET".equals(result.getString("code"))) return result;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError(operation + " timed out: " + result);
    }

    private void cachePublication() throws Exception {
        io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile library;
        try (InputStream input = context.getAssets().open("lsp-native.dexs")) {
            library = new io.github.xiaotong6666.meowscope.bundle.DexsBundleReader()
                    .read(input, io.github.xiaotong6666.meowscope.bundle.DexsBundleReader.LOCAL_FIXTURE)
                    .nativeLibraries()
                    .get(0);
        }
        File cache = new File(context.getCacheDir(), "cache-" + UUID.randomUUID());
        check(cache.mkdir(), "Create cache test directory");
        File file = new File(cache, library.name);
        var materialize = Class.forName("io.github.xiaotong6666.meowscope.module.LspPayloadLoader")
                .getDeclaredMethod("materialize", File.class, library.getClass());
        materialize.setAccessible(true);
        // A partially written old cache entry must be repaired by the next atomic publication.
        java.nio.file.Files.write(file.toPath(), new byte[] {1, 2, 3});
        var start = new java.util.concurrent.CountDownLatch(1);
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Runnable writer = () -> {
            try {
                start.await();
                for (int i = 0; i < 8; i++) materialize.invoke(null, file, library);
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        };
        Thread one = new Thread(writer), two = new Thread(writer);
        one.start();
        two.start();
        start.countDown();
        one.join(10000);
        two.join(10000);
        check(
                !one.isAlive() && !two.isAlive() && failure.get() == null,
                "Concurrent cache publication: " + failure.get());
        check(
                java.util.Arrays.equals(java.nio.file.Files.readAllBytes(file.toPath()), library.bytes()),
                "Published cache contains incomplete bytes");
        int descriptors = 0;
        for (String fd : Objects.requireNonNull(new File("/proc/self/fd").list())) {
            try {
                if (android.system.Os.readlink("/proc/self/fd/" + fd).contains(cache.getName())) descriptors++;
            } catch (android.system.ErrnoException closed) {
                /* Another controller worker closed its FD. */
            }
        }
        check(descriptors == 0, "Native cache writer leaked FDs: " + descriptors);
        check(Objects.requireNonNull(cache.list()).length == 1, "Temporary cache files leaked");
        java.nio.file.Files.delete(file.toPath());
        java.nio.file.Files.delete(cache.toPath());
    }

    private void values(boolean hooked) {
        check(probe("native-add").getInt("value") == (hooked ? 103 : 3), "Native original/hook/unhook result");
        check(
                ("MEOWSCOPE_DEPLOYMENT_TARGETx" + (hooked ? ":lsp" : ""))
                        .equals(probe("value").getString("value")),
                "Original LSP Java hook result");
    }

    private void invokerResult(Bundle target) throws Exception {
        Bundle query = new Bundle();
        query.putString("instance", target.getString("instance"));
        query.putInt("limit", 32);
        Bundle logs = read("logs", query);
        for (Bundle line : logs.<Bundle>getParcelableArrayList("lines")) {
            String text = line.getString("text", "");
            if (text.contains("LSP_INVOKER_PASS")) invoker = "PASS";
            if (text.contains("LSP_INVOKER_BLOCKED_FRAMEWORK_RECORD_TAG")) invoker = "BLOCKED_FRAMEWORK_RECORD_TAG";
            int at = text.indexOf("LSP_NATIVE_UNHOOK_RETURN=");
            if (at >= 0)
                nativeUnhook = text.substring(at + "LSP_NATIVE_UNHOOK_RETURN=".length())
                        .trim();
        }
        check(!"UNTESTED".equals(invoker), "Missing invoker compatibility result");
    }

    private void javaApiResult(Bundle target, boolean expectedEarly) throws Exception {
        Bundle query = new Bundle();
        query.putString("instance", target.getString("instance"));
        query.putInt("limit", 32);
        javaApiChecks = 0;
        for (Bundle line : read("logs", query).<Bundle>getParcelableArrayList("lines")) {
            var match = java.util.regex.Pattern.compile("LSP_JAVA_API_PASS checks=(\\d+) early=(true|false)")
                    .matcher(line.getString("text", ""));
            if (match.find()) {
                javaApiChecks = Integer.parseInt(match.group(1));
                javaApiEarly = Boolean.parseBoolean(match.group(2));
            }
        }
        check(javaApiChecks > 0, "Missing official example API assertions");
        check(javaApiEarly == expectedEarly, "Native/script admission versus Application construction");
    }

    private io.github.libxposed.service.XposedService service() throws Exception {
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (io.github.libxposed.service.XposedService) field.get(control);
    }

    private void stopped(Bundle target, Bundle session) throws Exception {
        Bundle stop = command(
                "STOP", target.getString("instance"), session.getString("scriptId"), session.getLong("generation"));
        stop.putString("sessionId", session.getString("sessionId"));
        Bundle result = execute(stop);
        check("OK".equals(result.getString("code")), "Stop rejected: " + result);
        awaitStopped(session);
    }

    private void awaitStopped(Bundle session) throws Exception {
        Bundle query = new Bundle();
        for (String key : List.of("instance", "scriptId", "sessionId")) query.putString(key, session.getString(key));
        query.putLong("generation", session.getLong("generation"));
        long until = SystemClock.elapsedRealtime() + 10000;
        Bundle state;
        do {
            state = control.route("status", query);
            if (state.getBoolean("complete")) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        check(
                state.getBoolean("complete") && "STOPPED".equals(state.getString("state")),
                "Explicit module cleanup failed: " + state);
    }

    @android.annotation.TargetApi(31)
    private void openTarget() throws Exception {
        ParcelFileDescriptor[] pipes = instrumentation.getUiAutomation().executeShellCommandRw("sh");
        String marker = "__INTEGRATION_RESTART_" + UUID.randomUUID().toString().replace("-", "");
        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]);
                InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
            out.write(("am start -W -n " + PKG + "/" + PKG + ".MainActivity && echo " + marker + "\nexit\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.close();
            check(
                    new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains(marker),
                    "Fixture launch failed");
        }
    }

    static IScriptEndpoint endpoint(ControlState control, Bundle target) throws Exception {
        var registry = ControlState.class.getDeclaredField("targets");
        registry.setAccessible(true);
        Map<?, ?> targets = (Map<?, ?>) registry.get(control);
        synchronized (targets) {
            Object selected = targets.get(target.getString("instance"));
            var endpoint = selected.getClass().getDeclaredField("endpoint");
            endpoint.setAccessible(true);
            return (IScriptEndpoint) endpoint.get(selected);
        }
    }

    static Bundle exitArguments(String instance, long deadline) {
        Bundle input = new Bundle();
        input.putString("instance", instance);
        input.putLong("deadline", deadline);
        return input;
    }

    static Bundle exitCall(IScriptEndpoint endpoint, Bundle arguments) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        var received = new java.util.concurrent.atomic.AtomicReference<Bundle>();
        String nonce = UUID.randomUUID().toString();
        endpoint.call(nonce, "terminate", arguments, new IControlReply.Stub() {
            @Override
            public void onReply(String callId, Bundle reply) {
                if (nonce.equals(callId)) {
                    received.set(new Bundle(reply));
                    latch.countDown();
                }
            }
        });
        if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Process exit reply timed out");
        return received.get();
    }

    private void exitRejections(Bundle target) throws Exception {
        IScriptEndpoint endpoint = endpoint(control, target);
        String instance = target.getString("instance");
        check(
                "BAD_REQUEST"
                        .equals(exitCall(
                                        endpoint,
                                        exitArguments(
                                                UUID.randomUUID().toString(), SystemClock.elapsedRealtime() + 3000))
                                .getString("code")),
                "Stale instance was accepted");
        check(
                "EXPIRED"
                        .equals(exitCall(endpoint, exitArguments(instance, SystemClock.elapsedRealtime() - 1))
                                .getString("code")),
                "Expired exit was accepted");
        check(
                "BAD_REQUEST"
                        .equals(exitCall(endpoint, exitArguments(instance, SystemClock.elapsedRealtime() + 50000))
                                .getString("code")),
                "Unbounded exit deadline was accepted");
        Bundle malformed = exitArguments(instance, SystemClock.elapsedRealtime() + 3000);
        malformed.putInt("pid", target.getInt("pid"));
        check(
                "BAD_REQUEST".equals(exitCall(endpoint, malformed).getString("code")),
                "Arbitrary PID field was accepted");
        malformed.remove("pid");
        malformed.remove("deadline");
        check(
                "BAD_REQUEST".equals(exitCall(endpoint, malformed).getString("code")),
                "Exit without deadline was accepted");
        check(endpoint.asBinder().isBinderAlive(), "Rejected exit killed fixture");
    }

    private String shell(String command) throws Exception {
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.getUiAutomation().executeShellCommand(command))) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        }
    }

    private void frozenExit(Bundle target) throws Exception {
        if (Build.VERSION.SDK_INT < 36) return;
        int pid = target.getInt("pid");
        String instance = target.getString("instance");
        IBinder binder = endpoint(control, target).asBinder();
        try {
            shell("am freeze --sticky " + pid);
            long until = SystemClock.elapsedRealtime() + 3000;
            while (!"true".equals(shell("am isfrozen " + pid)) && SystemClock.elapsedRealtime() < until)
                Thread.sleep(50);
            check("true".equals(shell("am isfrozen " + pid)), "Fixture did not freeze");
            check(
                    "EXIT_PENDING".equals(control.terminateTarget(instance).getString("code")),
                    "Frozen target falsely reported exited");
            Thread.sleep(PROCESS_EXIT_TIMEOUT_MS + 100);
            check(
                    "EXIT_UNCONFIRMED"
                            .equals(control.processExitResult(instance).getString("code")),
                    "Expired receipt falsely reported completion");
        } finally {
            shell("am unfreeze --sticky " + pid);
        }
        long until = SystemClock.elapsedRealtime() + 5000;
        Bundle result;
        do {
            result = control.processExitResult(instance);
            if ("EXPIRED".equals(result.getString("code"))) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        check("EXPIRED".equals(result.getString("code")), "Queued stale exit ran after thaw: " + result);
        check(binder.isBinderAlive(), "Thaw killed original fixture after request expiry");
        frozenExit = "PASS";
    }

    private Bundle awaitExit(String instance, Bundle result) throws Exception {
        long until = SystemClock.elapsedRealtime() + PROCESS_EXIT_TIMEOUT_MS;
        while ("EXIT_PENDING".equals(result.getString("code")) && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(50);
            result = control.processExitResult(instance);
        }
        return result;
    }

    private void run() throws Exception {
        cachePublication();
        Bundle target = target("");
        Bundle query = new Bundle();
        query.putString("instance", target.getString("instance"));
        Bundle description = read("describe", query);
        check("OK".equals(description.getString("code")), "Target description unavailable: " + description);
        check(description.getInt("processExitSdk") == 1, "Injected process exit is unavailable");
        exitRejections(target);
        frozenExit(target);
        Bundle artifact;
        try (InputStream input = context.getAssets().open("lsp-native.dexs")) {
            artifact = control.stage(input);
        }
        String id = "lsp-" + UUID.randomUUID();
        Bundle active = null;
        boolean profile = false;
        Throwable primary = null;
        try {
            try (OutputStream output =
                    new ParcelFileDescriptor.AutoCloseOutputStream(service().openRemoteFile(id + ".txt"))) {
                output.write("MEOWSCOPE_LSP_API_PROOF\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            Bundle deploy = command("DEPLOY", target.getString("instance"), id, 1);
            deploy.putAll(artifact);
            active = execute(deploy);
            check(
                    "OK".equals(active.getString("code"))
                            && "ACTIVE".equals(active.getString("state"))
                            && read("describe", query).getInt("lspNativeApi") == 2,
                    "Native payload deployment failed: " + active);
            values(true);
            invokerResult(target);
            javaApiResult(target, false);
            stopped(target, active);
            active = null;
            values(false);
            invokerResult(target);
            check(!"UNTESTED".equals(nativeUnhook), "Missing raw native unhook result");
            // Loading again after stop must not re-arm the native module's callback.
            values(false);
            deploy = command("DEPLOY", target.getString("instance"), id, 2);
            deploy.putAll(artifact);
            Bundle refused = execute(deploy);
            check(
                    "DEPLOY_FAILED".equals(refused.getString("code")),
                    "Native library hot replacement was falsely accepted: " + refused);
            values(false);
            Bundle startup = new Bundle(artifact);
            startup.putInt("startupSdk", 1);
            startup.putString("package", PKG);
            startup.putString("process", PKG);
            startup.putString("scriptId", id);
            startup.putLong("generation", 3);
            startup.putString("stage", "PACKAGE_READY");
            String old = target.getString("instance");
            IBinder originalBinder = endpoint(control, target).asBinder();
            Bundle invalid = new Bundle(startup);
            invalid.putString("process", PKG + ":other");
            try {
                control.armStartupAndTerminate(old, invalid);
                throw new AssertionError("Mismatching startup selector accepted");
            } catch (IllegalArgumentException expected) {
                check(originalBinder.isBinderAlive(), "Mismatching configuration ended target");
            }
            invalid = new Bundle(startup);
            invalid.putInt("size", artifact.getInt("size") + 1);
            try {
                control.armStartupAndTerminate(old, invalid);
                throw new AssertionError("Invalid startup artifact accepted");
            } catch (IOException expected) {
                check(originalBinder.isBinderAlive(), "Failed publication ended target");
            }
            check(
                    !control.startupProfiles().getString("profiles", "").contains(id),
                    "Failed publication left a startup profile");
            Bundle exit = control.armStartupAndTerminate(old, startup);
            profile = exit.getBoolean("startupArmed");
            check(profile && exit.getLong("generation") == 3, "Native startup profile not confirmed: " + exit);
            exit = awaitExit(old, exit);
            check("PROCESS_EXITED".equals(exit.getString("code")), "Injected exit not confirmed: " + exit);
            check(!originalBinder.isBinderAlive(), "Exit reported before original Binder death");
            injectedExit = true;
            openTarget();
            target = target(old);
            check(
                    "TARGET_UNAVAILABLE".equals(control.terminateTarget(old).getString("code")),
                    "Old identity redirected exit to replacement process");
            check(
                    "PROCESS_EXITED".equals(control.processExitResult(old).getString("code")),
                    "Original exit result was replaced by new process");
            check(
                    "BAD_REQUEST"
                            .equals(exitCall(
                                            endpoint(control, target),
                                            exitArguments(old, SystemClock.elapsedRealtime() + 3000))
                                    .getString("code")),
                    "Replacement endpoint accepted old instance");
            Bundle current = new Bundle();
            current.putString("instance", target.getString("instance"));
            current.putString("scriptId", id);
            long until = SystemClock.elapsedRealtime() + 10000;
            do {
                active = control.route("current", current);
                if ("ACTIVE".equals(active.getString("state"))) break;
                Thread.sleep(50);
            } while (SystemClock.elapsedRealtime() < until);
            check(
                    "ACTIVE".equals(active.getString("state")) && active.getLong("generation") == 3,
                    "Native startup admission failed: " + active);
            values(true);
            javaApiResult(target, true);
            control.disableStartup(PKG, PKG, id);
            profile = false;
            awaitStopped(active);
            active = null;
            values(false);
            Bundle finalExit =
                    awaitExit(target.getString("instance"), control.terminateTarget(target.getString("instance")));
            check(
                    "PROCESS_EXITED".equals(finalExit.getString("code")),
                    "Standalone injected exit not confirmed: " + finalExit);
        } catch (Exception | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            try {
                if (profile) {
                    control.disableStartup(PKG, PKG, id);
                    if (active != null && "ACTIVE".equals(active.getString("state"))) awaitStopped(active);
                } else if (active != null && "ACTIVE".equals(active.getString("state"))) stopped(target, active);
                check(service().deleteRemoteFile(id + ".txt"), "Remove owned API proof file");
            } catch (Exception | Error cleanup) {
                if (primary != null) primary.addSuppressed(cleanup);
                else throw cleanup;
            }
        }
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        var test = new LspApiHarness(instrumentation);
        test.run();
        Bundle out = new Bundle();
        out.putString(
                "stream",
                "INTEGRATION LSP API PASS checks=" + test.checks + " invoker=" + test.invoker + " nativeUnhook="
                        + test.nativeUnhook + " javaApiChecks=" + test.javaApiChecks + " startupBeforeApplication="
                        + test.javaApiEarly + " injectedExit=" + test.injectedExit + " frozenExit=" + test.frozenExit
                        + "\n");
        return out;
    }

    static Bundle dartPlant(Instrumentation instrumentation) throws Exception {
        var test = new LspApiHarness(instrumentation);
        Bundle target = test.target("");
        Bundle artifact;
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(instrumentation
                .getUiAutomation()
                .executeShellCommand("cat /data/local/tmp/meowscope-dartplant.dexs"))) {
            artifact = test.control.stage(input);
        }
        String id = "dartplant-" + UUID.randomUUID();
        Bundle deploy = command("DEPLOY", target.getString("instance"), id, 1);
        deploy.putAll(artifact);
        Bundle active = test.execute(deploy);
        test.check(
                "OK".equals(active.getString("code")) && "ACTIVE".equals(active.getString("state")),
                "DartPlant standard native entry failed: " + active);
        try {
            Bundle query = new Bundle();
            query.putString("instance", target.getString("instance"));
            query.putInt("limit", 32);
            boolean ready = false;
            for (Bundle line : test.read("logs", query).<Bundle>getParcelableArrayList("lines"))
                if (line.getString("text", "").contains("DARTPLANT_NATIVE_API_READY")) ready = true;
            test.check(ready, "DartPlant JNI host readiness was not reported");
        } finally {
            test.stopped(target, active);
        }
        Bundle out = new Bundle();
        out.putString(
                "stream",
                "INTEGRATION DARTPLANT PASS checks=" + test.checks + " pid=" + target.getInt("pid")
                        + " scope=native_init/JNI_only\n");
        return out;
    }
}
