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

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import io.github.xiaotong6666.meowscope.trace.RootTraceMain;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/** Exercises the production root controller with direct syscalls in a separate, unprivileged fixture. */
final class SyscallTraceHarness {
    private static final String PKG = "io.github.xiaotong6666.meowscope.secondary";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private String collector;
    private long cursor;
    private int checks;
    private final List<JSONObject> events = new ArrayList<>();

    private SyscallTraceHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
    }

    private void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    @android.annotation.TargetApi(34)
    private String shell(String command) throws Exception {
        // executeShellCommand(String) tokenizes arguments; it does not parse shell quotes.
        // Pass the program as stdin to an actual shell and require its exact exit-status trailer.
        var fds = instrumentation.getUiAutomation().executeShellCommandRwe("sh");
        String marker = "__MEOWSCOPE_TRACE_" + UUID.randomUUID().toString().replace("-", "") + "__=";
        try (var output = new ParcelFileDescriptor.AutoCloseOutputStream(fds[1]);
                var input = new ParcelFileDescriptor.AutoCloseInputStream(fds[0]);
                var errors = new ParcelFileDescriptor.AutoCloseInputStream(fds[2])) {
            output.write(("exec 2>&1\n" + command + "\nfixture_status=$?\nprintf '\\n" + marker
                            + "%s\\n' \"$fixture_status\"\nexit\n")
                    .getBytes(StandardCharsets.UTF_8));
            output.close();
            String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            String suffix = "\n" + marker + "0\n";
            if (!text.endsWith(suffix)) throw new IOException("Shell command failed or omitted exit marker: " + text);
            return text.substring(0, text.length() - suffix.length());
        }
    }

    private void progress(String text) {
        Bundle out = new Bundle();
        out.putString("stream", "INTEGRATION SYSCALL " + text + "\n");
        instrumentation.sendStatus(0, out);
    }

    private Bundle read() throws Exception {
        Bundle query = new Bundle();
        query.putString("collector", collector);
        query.putLong("cursor", cursor);
        query.putInt("limit", 64);
        Bundle out = control.rootTrace("read", query);
        check("OK".equals(out.getString("code")), "Read failed: " + out);
        for (String line : out.getStringArrayList("events")) {
            JSONObject row = new JSONObject(line);
            check(
                    row.getLong("sequence") > cursor && collector.equals(row.getString("collector")),
                    "Event identity/cursor");
            cursor = row.getLong("sequence");
            events.add(row);
        }
        check(!out.getBoolean("gap"), "Controller buffer overflow");
        return out;
    }

    private Bundle waitState(String expected) throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        Bundle state;
        do {
            state = read();
            if (expected.equals(state.getString("state"))) return state;
            if (Set.of("ERROR", "CLEANUP_FAILED").contains(state.getString("state")))
                throw new AssertionError(state.toString());
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Timeout waiting for " + expected + ": " + state);
    }

    private Bundle target(int pid) throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            control.pulse();
            for (Bundle target : control.inventory().<Bundle>getParcelableArrayList("targets"))
                if (PKG.equals(target.getString("package")) && (pid == 0 || target.getInt("pid") == pid)) return target;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Target registration missing");
    }

    private JSONObject waitAttached(String instance) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            Bundle state = read();
            if (Set.of("ERROR", "STOPPED").contains(state.getString("state")))
                throw new AssertionError(state.toString());
            for (String encoded : state.getStringArrayList("targets")) {
                JSONObject row = new JSONObject(encoded);
                if (instance.equals(row.getJSONObject("target").getString("instance"))) return row;
            }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Trace target not attached");
    }

    private Bundle sample() {
        return context.getContentResolver().call(Uri.parse("content://" + PKG + ".observe"), "syscall", null, null);
    }

    private void verify(Bundle oracle, Bundle target, boolean early) throws Exception {
        long[] values = oracle.getLongArray("values");
        check(values != null && values.length == 7, "Missing syscall oracle");
        check(values[0] == oracle.getInt("pid") && values[1] == oracle.getInt("pid"), "Direct/wrapper result");
        check(values[2] == -22 && values[3] == 0 && values[4] == 91, "Raw result vs ambient errno");
        int pids = 0, invalid = 0, clocks = 0, scanned = 0;
        progress("oracle pid=" + oracle.getInt("pid") + " tid=" + oracle.getInt("tid") + " before="
                + oracle.getLong("before") + " after=" + oracle.getLong("after") + " values="
                + Arrays.toString(values));
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            Bundle state;
            do {
                state = read();
            } while (cursor < state.getLong("latest"));
            for (; scanned < events.size(); scanned++) {
                JSONObject event = events.get(scanned);
                if (!"EVENT".equals(event.getString("type"))
                        || !target.getString("instance").equals(event.getString("instance"))
                        || event.getInt("tid") != oracle.getInt("tid")) continue;
                long enter = event.getLong("enterNanos"), exit = event.getLong("exitNanos");
                if (enter < oracle.getLong("before") || exit > oracle.getLong("after")) continue;
                check("PAIRED".equals(event.getString("pairing")), "Unpaired fixture syscall");
                check(
                        event.getInt("uid") == oracle.getInt("uid") && event.getInt("uid") != 0,
                        "Root was attributed to app");
                check(event.getLong("startTicks") == target.getLong("startTicks"), "Wrong process birth");
                long result = event.getLong("rawResult");
                if (event.getInt("number") == values[5] && result == values[0]) pids++;
                if (event.getInt("number") == values[6] && result == -22) invalid++;
                if (event.getInt("number") == values[6] && result == 0) clocks++;
            }
            if (pids == 2 && invalid == 1 && clocks == 1) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        if (pids != 2 || invalid != 1 || clocks != 1) {
            int printed = 0;
            for (JSONObject event : events)
                if ("EVENT".equals(event.optString("type")) && printed++ < 10) progress("diagnostic " + event);
        }
        check(
                pids == 2 && invalid == 1 && clocks == 1,
                "Missing " + (early ? "constructor" : "live") + " syscalls: getpid=" + pids + " invalid=" + invalid
                        + " cpu=" + clocks);
    }

    private void run() throws Exception {
        String before = shell("su -c 'ls /sys/kernel/tracing/instances'").trim();
        Bundle initial = target(0);
        Bundle options = new Bundle();
        options.putString("package", PKG);
        options.putInt("seconds", 60);
        Bundle started = control.startRootTrace(options);
        collector = started.getString("collector");
        Throwable primary = null;
        try {
            Bundle ready = waitState("READY");
            JSONObject positive = new JSONObject(ready.getString("ready"));
            check(positive.getInt("collectorUid") == 0, "Collector must be root");
            check(positive.getLong("positiveExit") >= positive.getLong("positiveEnter"), "Positive control ordering");
            progress("READY " + positive);
            waitAttached(initial.getString("instance"));
            verify(sample(), initial, false);
            progress("live direct/wrapper syscalls verified");
            shell("am force-stop " + PKG);
            shell("am start -W -n " + PKG + "/" + PKG + ".SecondaryActivity");
            Bundle restarted = target(0);
            check(!initial.getString("instance").equals(restarted.getString("instance")), "Process was not recreated");
            JSONObject admission = waitAttached(restarted.getString("instance"));
            check(
                    "BIRTH_BUFFERED".equals(admission.getString("coverage")),
                    "Earliest coverage unavailable: " + admission);
            Bundle live = sample();
            check(live.getBundle("early") != null, "Missing early oracle");
            verify(live.getBundle("early"), restarted, true);
            verify(live, restarted, false);
            progress("constructor syscalls matched to new kernel birth");
        } catch (Exception | AssertionError error) {
            primary = error;
            throw error;
        } finally {
            try {
                Bundle query = new Bundle();
                query.putString("collector", collector);
                control.rootTrace("stop", query);
                Bundle stopped = waitState("STOPPED");
                JSONObject result = new JSONObject(stopped.getString("stopped"));
                check(
                        result.getBoolean("removed")
                                && result.getString("cleanupError").isEmpty(),
                        "Tracefs cleanup failed");
                check(
                        result.getLong("kernelLost") == 0
                                && result.getLong("lineLoss") == 0
                                && result.getLong("malformed") == 0
                                && result.getLong("outputDropped") == 0
                                && !result.getBoolean("drainIncomplete"),
                        "Incomplete trace: " + result);
                check(
                        before.equals(shell("su -c 'ls /sys/kernel/tracing/instances'")
                                .trim()),
                        "Other trace instances changed");
                progress("cleanup " + result);
            } catch (Exception | AssertionError cleanup) {
                if (primary != null) primary.addSuppressed(cleanup);
                else throw cleanup;
            }
        }
        faults();
    }

    private JSONObject next(BufferedReader reader, String type) throws Exception {
        String line;
        while ((line = reader.readLine()) != null) {
            JSONObject row = new JSONObject(line);
            if (type.equals(row.getString("type"))) return row;
            if ("ERROR".equals(row.getString("type"))) throw new AssertionError(row.toString());
        }
        throw new AssertionError("Root helper ended before " + type);
    }

    private void faults() throws Exception {
        String before = shell("su -c 'ls /sys/kernel/tracing/instances'").trim();
        Bundle current = target(0);
        String number = Long.toString(sample().getLongArray("values")[5]);
        for (String fault : new String[] {"unacknowledged", "eof", "paused", "terminated", "killed"}) {
            String token = UUID.randomUUID().toString().replace("-", "");
            java.lang.Process helper = RootTraceSession.launch(context, token, "paused".equals(fault) ? 6 : 30, number);
            try (BufferedReader output =
                            new BufferedReader(new InputStreamReader(helper.getInputStream(), StandardCharsets.UTF_8));
                    Writer input = new OutputStreamWriter(helper.getOutputStream(), StandardCharsets.UTF_8)) {
                String path = "/sys/kernel/tracing/instances/meowscope_" + android.os.Process.myUid() + "_" + token;
                JSONObject created = next(output, "CREATED");
                check(path.equals(created.getString("path")), "Creation receipt ownership");
                check("GONE".equals(instanceState(path)), "Collector allocated before durable receipt ACK");
                RootTraceLease.record(context, token, created);
                if ("unacknowledged".equals(fault)) {
                    input.close();
                    check(helper.waitFor(8, TimeUnit.SECONDS), "Unacknowledged helper ignored EOF");
                    check(next(output, "STOPPED").getBoolean("removed"), "Pre-allocation shutdown failed");
                    check("GONE".equals(instanceState(path)), "Unacknowledged helper allocated tracefs");
                    progress("creation handshake prevents unrecorded resources");
                    continue;
                }
                input.write(new JSONObject().put("collector", token).put("op", "ack-created") + "\n");
                input.flush();
                JSONObject ready = next(output, "READY");
                check(path.equals(ready.getString("path")), "Helper instance ownership");
                if ("paused".equals(fault)) {
                    JSONObject identity = new JSONObject()
                            .put("instance", current.getString("instance"))
                            .put("pid", current.getInt("pid"))
                            .put("uid", current.getInt("uid"))
                            .put("startTicks", current.getLong("startTicks"));
                    input.write(new JSONObject()
                                    .put("collector", token)
                                    .put("op", "attach")
                                    .put("target", identity) + "\n");
                    input.flush();
                    next(output, "ATTACHED");
                    Bundle burst = context.getContentResolver()
                            .call(Uri.parse("content://" + PKG + ".observe"), "syscall-burst", null, null);
                    check(burst.getLong("calls") == 5000, "Pressure fixture behavior changed");
                    // Deliberately stop reading the root process's stdout until its own lease expires.
                    check(helper.waitFor(14, TimeUnit.SECONDS), "Paused reader prevented collector lease expiry");
                    JSONObject report = finalReport(helper);
                    check(
                            report.getLong("outputBackpressure") > 0 && report.getLong("outputUnsentBytes") > 0,
                            "Fixture did not exercise output EAGAIN: " + report);
                    check(
                            report.getBoolean("removed") && "LEASE_EXPIRED".equals(report.getString("reason")),
                            "Paused output blocked lease cleanup: " + report);
                    progress("paused reader " + report);
                } else if ("killed".equals(fault) || "terminated".equals(fault)) {
                    boolean refused = false;
                    try {
                        RootTraceLease.recover(context);
                    } catch (IOException expected) {
                        refused = expected.getMessage().contains("still alive");
                    }
                    check(refused && "PRESENT".equals(instanceState(path)), "Recovery removed a live collector");
                    int pid = ready.getInt("collectorPid");
                    // Only the helper whose durably recorded birth was just refused by the reaper.
                    shell("su -c 'kill -" + ("killed".equals(fault) ? 9 : 15) + " " + pid + "'");
                    check(helper.waitFor(8, TimeUnit.SECONDS), "Killed helper did not exit");
                    if ("killed".equals(fault))
                        check("PRESENT".equals(instanceState(path)), "SIGKILL did not exercise orphan recovery");
                    else if ("GONE".equals(instanceState(path)))
                        check(next(output, "STOPPED").getBoolean("removed"), "Shutdown omitted cleanup receipt");
                    check(RootTraceLease.recover(context, token), "Durable collector receipt was lost");
                    check(!RootTraceLease.recover(context, token), "Successful recovery retained receipt");
                    progress("live collector protected; " + fault + " collector recovered by recorded birth");
                } else {
                    input.close();
                    check(helper.waitFor(8, TimeUnit.SECONDS), "Controller EOF did not terminate helper");
                    JSONObject stopped = next(output, "STOPPED");
                    check(
                            stopped.getBoolean("removed") && "CONTROLLER_EOF".equals(stopped.getString("reason")),
                            "EOF cleanup failed: " + stopped);
                    progress("controller EOF cleanup verified");
                }
                check("GONE".equals(instanceState(path)), "Helper left its tracefs instance");
            } finally {
                try {
                    helper.getOutputStream().close();
                } catch (IOException ignored) {
                }
                check(helper.waitFor(14, TimeUnit.SECONDS), "Helper remained alive after test cleanup");
                RootTraceLease.recover(context, token);
                helper.getErrorStream().close();
            }
        }
        controllerFailure(number);
        check(
                before.equals(shell("su -c 'ls /sys/kernel/tracing/instances'").trim()),
                "Fault tests changed other trace instances");
    }

    private void controllerFailure(String number) throws Exception {
        AtomicBoolean revoked = new AtomicBoolean();
        RootTraceSession session = new RootTraceSession(context, PKG, number, 20, () -> {
            if (revoked.get()) throw new SecurityException("fixture scope withdrawn");
            return List.of();
        });
        try {
            Bundle state;
            long until = SystemClock.elapsedRealtime() + 15000;
            do {
                state = session.snapshot(0, 16);
                if ("READY".equals(state.getString("state"))) break;
                Thread.sleep(50);
            } while (SystemClock.elapsedRealtime() < until);
            check("READY".equals(state.getString("state")), "Controller failure fixture was not READY");
            revoked.set(true);
            until = SystemClock.elapsedRealtime() + 10000;
            do {
                state = session.snapshot(0, 16);
                if (state.containsKey("stopped")) break;
                Thread.sleep(50);
            } while (SystemClock.elapsedRealtime() < until);
            check(
                    "ERROR".equals(state.getString("state"))
                            && state.getString("message").contains("fixture scope withdrawn"),
                    "Cleanup overwrote the controller error: " + state);
            check(new JSONObject(state.getString("stopped")).getBoolean("removed"), "Controller error leaked tracefs");
            progress("controller failure remains visible after successful cleanup");
        } finally {
            session.stop();
        }
    }

    private String instanceState(String path) throws Exception {
        return shell("su -c 'if [ -d " + path + " ]; then echo PRESENT; else echo GONE; fi'")
                .trim();
    }

    private JSONObject finalReport(java.lang.Process helper) throws Exception {
        try (BufferedReader errors =
                new BufferedReader(new InputStreamReader(helper.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = errors.readLine()) != null)
                if (line.startsWith(RootTraceMain.STOP_REPORT_PREFIX))
                    return new JSONObject(line.substring(RootTraceMain.STOP_REPORT_PREFIX.length()));
        }
        throw new AssertionError("Missing independent final collector receipt");
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        SyscallTraceHarness test = new SyscallTraceHarness(instrumentation);
        test.run();
        Bundle result = new Bundle();
        result.putString("stream", "INTEGRATION SYSCALL PASS checks=" + test.checks + "\n");
        return result;
    }

    static Bundle unsupported(Instrumentation instrumentation) throws Exception {
        SyscallTraceHarness test = new SyscallTraceHarness(instrumentation);
        Bundle options = new Bundle();
        options.putString("package", PKG);
        options.putInt("seconds", 5);
        test.collector = test.control.startRootTrace(options).getString("collector");
        long until = SystemClock.elapsedRealtime() + 15000;
        Bundle state;
        do {
            state = test.read();
            if (state.containsKey("stopped")) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        test.check("UNSUPPORTED".equals(state.getString("state")), "Expected kernel capability refusal: " + state);
        test.check(!state.containsKey("ready"), "Unsupported kernel was reported READY");
        JSONObject stopped = new JSONObject(state.getString("stopped"));
        test.check(
                stopped.getBoolean("removed")
                        && stopped.getString("cleanupError").isEmpty(),
                "Capability refusal cleanup");
        test.check(!RootTraceLease.recover(test.context, test.collector), "Refusal allocated a durable lease");
        test.progress("kernel capability refusal: " + state.getString("message"));
        Bundle result = new Bundle();
        result.putString("stream", "INTEGRATION SYSCALL REJECTION PASS checks=" + test.checks + "\n");
        return result;
    }
}
