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

import android.content.Context;
import android.os.*;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.trace.KernelProcess;
import io.github.xiaotong6666.meowscope.trace.RootTraceMain;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Controller-owned root lease. The target process is never granted root. */
final class RootTraceSession {
    interface Targets {
        List<Bundle> read() throws Exception;
    }

    final String id = UUID.randomUUID().toString().replace("-", "");
    final String pkg;
    private final Context context;
    private final Object writerLock = new Object();
    private final java.lang.Process process;
    private final Writer input;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final CountDownLatch errorsDone = new CountDownLatch(1);

    private static final class Row {
        final long sequence;
        final String encoded;

        Row(long sequence, String encoded) {
            this.sequence = sequence;
            this.encoded = encoded;
        }
    }

    private final Row[] rows = new Row[16384];
    private int retained;
    private final Set<String> sent = new HashSet<>();
    private final Map<String, JSONObject> attached = new LinkedHashMap<>();
    private long sequence, dropped;
    private String state = "STARTING", message;
    private String failureState, failureMessage;
    private JSONObject ready, stopped, finalReport;
    private boolean stopping;
    private final long deadline;

    RootTraceSession(Context context, String pkg, String numbers, int seconds, Targets targets) throws Exception {
        this.pkg = pkg;
        this.context = context;
        message = context.getString(R.string.trace_waiting);
        if (seconds < 5 || seconds > 120 || !numbers.matches("[0-9]{1,4}(,[0-9]{1,4}){0,31}"))
            throw new IllegalArgumentException("Invalid syscall set or duration");
        for (String number : numbers.split(","))
            if (Integer.parseInt(number) > 1024) throw new IllegalArgumentException("Invalid syscall number");
        process = launch(context, id, seconds, numbers);
        input = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
        deadline = SystemClock.elapsedRealtime() + (seconds + 10) * 1000L;
        Thread output = new Thread(this::readOutput, "meowscope-root-trace-output");
        output.setDaemon(true);
        output.start();
        Thread errors = new Thread(this::readErrors, "meowscope-root-trace-errors");
        errors.setDaemon(true);
        errors.start();
        worker.scheduleWithFixedDelay(() -> tick(targets), 0, 250, TimeUnit.MILLISECONDS);
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    static java.lang.Process launch(Context context, String token, int seconds, String numbers) throws IOException {
        if (!token.matches("[a-f0-9]{32}")
                || !numbers.matches("[0-9]{1,4}(,[0-9]{1,4}){0,31}")
                || seconds < 5
                || seconds > 120) throw new IllegalArgumentException("Invalid root invocation");
        long ticks = KernelProcess.startTicks(android.os.Process.myPid());
        String command = "CLASSPATH=" + quote(context.getApplicationInfo().sourceDir)
                + " exec /system/bin/app_process64 /system/bin io.github.xiaotong6666.meowscope.trace.RootTraceMain "
                + token + " " + android.os.Process.myPid() + " " + ticks + " " + android.os.Process.myUid()
                + " " + seconds + " " + numbers;
        return new ProcessBuilder("su", "-c", command).start();
    }

    private void send(JSONObject request) throws Exception {
        request.put("collector", id);
        synchronized (writerLock) {
            input.write(request.toString());
            input.write('\n');
            input.flush();
        }
    }

    private void readErrors() {
        try (Reader stream = new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)) {
            StringBuilder line = new StringBuilder();
            boolean overflow = false;
            int c;
            while ((c = stream.read()) != -1) {
                if (c != '\n') {
                    if (line.length() < 16384) line.append((char) c);
                    else overflow = true;
                    continue;
                }
                String text = line.toString();
                if (!overflow && text.startsWith(RootTraceMain.STOP_REPORT_PREFIX)) {
                    JSONObject report = new JSONObject(text.substring(RootTraceMain.STOP_REPORT_PREFIX.length()));
                    if (!id.equals(report.getString("collector")) || !"STOPPED".equals(report.getString("type")))
                        throw new SecurityException("Invalid final collector receipt");
                    synchronized (this) {
                        finalReport = report;
                    }
                } else
                    synchronized (this) {
                        if ("STARTING".equals(state)) message = text.substring(0, Math.min(text.length(), 512));
                    }
                line.setLength(0);
                overflow = false;
            }
        } catch (Exception error) {
            synchronized (this) {
                if ("STARTING".equals(state)) message = error.toString();
            }
        } finally {
            errorsDone.countDown();
        }
    }

    private void recordStopped(JSONObject row) throws Exception {
        stopped = row;
        boolean removed =
                row.getBoolean("removed") && row.optString("cleanupError").isEmpty();
        boolean loss = row.optLong("outputUnsentBytes") > 0
                || row.optLong("outputDropped") > 0
                || row.optLong("kernelLost") > 0
                || row.optLong("lineLoss") > 0
                || row.optLong("malformed") > 0
                || row.optBoolean("drainIncomplete");
        state = !removed ? "CLEANUP_FAILED" : failureState != null ? failureState : loss ? "DATA_LOSS" : "STOPPED";
        message = failureMessage == null ? row.optString("reason") : failureMessage;
        if (removed) RootTraceLease.clear(context, id);
    }

    private synchronized void fail(String type, String detail) {
        if (failureState == null) {
            failureState = type;
            failureMessage = detail;
        }
        state = failureState;
        message = failureMessage;
    }

    private void tick(Targets targets) {
        try {
            boolean active;
            synchronized (this) {
                active = "READY".equals(state);
                if (stopping) return;
                if (SystemClock.elapsedRealtime() > deadline) {
                    fail("ERROR", context.getString(R.string.trace_expired));
                    stop();
                    return;
                }
            }
            List<Bundle> identities = targets.read();
            if (!active) return;
            Set<String> live = new HashSet<>();
            for (Bundle target : identities) {
                String instance = target.getString("instance");
                live.add(instance);
                if (sent.contains(instance)) continue;
                if (target.getLong("startTicks") <= 0) {
                    synchronized (this) {
                        message = context.getString(R.string.trace_start_missing);
                    }
                    continue;
                }
                JSONObject identity = new JSONObject();
                for (String key : List.of("instance", "package", "process", "role", "creation"))
                    if (target.getString(key) != null) identity.put(key, target.getString(key));
                identity.put("pid", target.getInt("pid"))
                        .put("uid", target.getInt("uid"))
                        .put("startTicks", target.getLong("startTicks"));
                send(new JSONObject().put("op", "attach").put("target", identity));
                sent.add(instance);
            }
            for (String previous : new ArrayList<>(sent))
                if (!live.contains(previous)) {
                    send(new JSONObject().put("op", "detach").put("instance", previous));
                    sent.remove(previous);
                }
        } catch (Exception error) {
            fail("ERROR", error.toString());
            stop();
        }
    }

    private void readOutput() {
        try (Reader stream = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            StringBuilder line = new StringBuilder();
            char[] block = new char[8192];
            int count;
            while ((count = stream.read(block)) != -1) {
                for (int index = 0; index < count; index++) {
                    int c = block[index];
                    if (c != '\n') {
                        if (line.length() == 16384) throw new IOException("Collector row exceeds bound");
                        line.append((char) c);
                        continue;
                    }
                    JSONObject row = new JSONObject(line.toString());
                    line.setLength(0);
                    if (!id.equals(row.getString("collector")))
                        throw new SecurityException("Collector identity mismatch");
                    synchronized (this) {
                        String type = row.getString("type");
                        if ("CREATED".equals(type)) {
                            RootTraceLease.record(context, id, row);
                            if (!stopping) send(new JSONObject().put("op", "ack-created"));
                        } else if ("READY".equals(type)) {
                            if (row.getInt("collectorUid") != 0
                                    || row.getLong("positiveExit") < row.getLong("positiveEnter")
                                    || row.getLong("positiveResult") != 0)
                                throw new SecurityException("Invalid positive control");
                            ready = row;
                            state = stopping ? "STOPPING" : "READY";
                            message = context.getString(R.string.trace_ready);
                        } else if ("ATTACHED".equals(type))
                            attached.put(row.getJSONObject("target").getString("instance"), row);
                        else if ("DETACHED".equals(type)) attached.remove(row.getString("instance"));
                        else if ("ERROR".equals(type) || "UNSUPPORTED".equals(type)) {
                            fail(type, row.optString("message"));
                        } else if ("STOPPED".equals(type)) {
                            recordStopped(row);
                        }
                        if (row.has("sequence")) row.put("sourceSequence", row.getLong("sequence"));
                        row.put("sequence", ++sequence);
                        if (retained == rows.length) dropped++;
                        else retained++;
                        rows[(int) (sequence % rows.length)] = new Row(sequence, row.toString());
                        notifyAll();
                    }
                }
            }
        } catch (Exception error) {
            fail("ERROR", error.toString());
        } finally {
            worker.shutdownNow();
            try {
                synchronized (writerLock) {
                    input.close();
                }
            } catch (IOException ignored) {
            }
            try {
                errorsDone.await(6, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            synchronized (this) {
                if (finalReport != null) {
                    try {
                        recordStopped(finalReport);
                    } catch (Exception error) {
                        state = "CLEANUP_FAILED";
                        message = error.toString();
                    }
                }
                if (stopped == null) {
                    state = "ERROR";
                    message = context.getString(R.string.trace_no_cleanup, message);
                }
                stopping = true;
            }
        }
    }

    synchronized Bundle snapshot(long cursor, int limit) throws Exception {
        if (cursor < 0 || limit < 1 || limit > 64) throw new IllegalArgumentException("Invalid trace cursor");
        Bundle result = io.github.xiaotong6666.meowscope.protocol.ControlProtocol.reply("OK", message);
        result.putString("collector", id);
        result.putString("state", state);
        result.putString("package", pkg);
        result.putLong("latest", sequence);
        result.putLong("dropped", dropped);
        result.putBoolean("gap", cursor < sequence - retained);
        ArrayList<String> page = new ArrayList<>();
        // Cursor lookup is O(page size), independent of the number of retained events. A reader
        // must not repeatedly scan the ring while holding the producer's monitor.
        long first = Math.max(cursor, sequence - retained) + 1;
        for (long at = first; at > 0 && at <= sequence && page.size() < limit; at++)
            page.add(rows[(int) (at % rows.length)].encoded);
        result.putStringArrayList("events", page);
        ArrayList<String> identities = new ArrayList<>();
        for (JSONObject row : attached.values()) identities.add(row.toString());
        result.putStringArrayList("targets", identities);
        if (ready != null) result.putString("ready", ready.toString());
        if (stopped != null) result.putString("stopped", stopped.toString());
        return result;
    }

    synchronized boolean finished() {
        return stopped != null || !process.isAlive();
    }

    synchronized void mark(String label) {
        if (label == null || label.length() > 128) throw new IllegalArgumentException("Invalid window label");
        if (stopping || !"READY".equals(state)) throw new IllegalStateException("Collector is not READY");
        worker.execute(() -> {
            try {
                send(new JSONObject().put("op", "mark").put("label", label));
            } catch (Exception error) {
                fail("ERROR", error.toString());
                stop();
            }
        });
    }

    synchronized void stop() {
        if (stopping || finished()) return;
        stopping = true;
        state = "STOPPING";
        try {
            worker.execute(() -> {
                try {
                    send(new JSONObject().put("op", "stop"));
                } catch (Exception ignored) {
                } finally {
                    try {
                        synchronized (writerLock) {
                            input.close();
                        }
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }
}
