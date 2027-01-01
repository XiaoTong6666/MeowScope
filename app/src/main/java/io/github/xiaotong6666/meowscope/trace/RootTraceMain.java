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

package io.github.xiaotong6666.meowscope.trace;

import android.os.SystemClock;
import android.system.*;
import io.github.xiaotong6666.meowscope.protocol.SyscallTrace;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** Separate root app_process. Only its private tracefs instance is ever written. Bounded lease + stdin EOF. */
@android.annotation.TargetApi(30)
public final class RootTraceMain {
    public static final String STOP_REPORT_PREFIX = "MEOWSCOPE_TRACE_STOP ";
    private final String token;
    private final int controllerPid, controllerUid, seconds, positiveNumber;
    private final long controllerTicks;
    private final Set<Integer> numbers = new LinkedHashSet<>();
    private final ArrayBlockingQueue<String> commands = new ArrayBlockingQueue<>(32);
    private final ArrayDeque<Raw> history = new ArrayDeque<>();
    private final Map<Integer, Birth> births = new HashMap<>();
    private final Map<String, Subject> subjects = new LinkedHashMap<>();
    private final Map<Integer, Task> tasks = new HashMap<>();
    private final SyscallTrace.Pairs pairs = new SyscallTrace.Pairs();
    private final SyscallTrace.Pairs positive = new SyscallTrace.Pairs();
    private final ArrayDeque<byte[]> outgoing = new ArrayDeque<>();
    private final StringBuilder partial = new StringBuilder();
    private final List<Delivery> batch = new ArrayList<>();
    private int outputOffset, queuedBytes;
    private long outputDrops, outputBackpressure;
    private volatile boolean eof;
    private volatile boolean closed;
    private volatile boolean shutdownRequested;
    private final CountDownLatch cleanupDone = new CountDownLatch(1);
    private File instance;
    private FileDescriptor pipe;
    private long ordinal, historyDrops, malformed, lineLoss, kernelLoss, outputSequence;
    private long readyNanos, deadline, started, clockOffset, tickNanos;
    private boolean ready;
    private String reason = "STOPPED";
    private boolean drainIncomplete;

    private static final class LeaseEnded extends IOException {
        LeaseEnded(String reason) {
            super(reason);
        }
    }

    private static final class Raw {
        final long ordinal;
        final SyscallTrace.Event event;

        Raw(long ordinal, SyscallTrace.Event event) {
            this.ordinal = ordinal;
            this.event = event;
        }
    }

    private static final class Birth {
        final long ordinal, nanos;

        Birth(long ordinal, long nanos) {
            this.ordinal = ordinal;
            this.nanos = nanos;
        }
    }

    private static final class Subject {
        final JSONObject identity;
        final KernelProcess process;
        final Set<Integer> tids = new HashSet<>();

        Subject(JSONObject identity, KernelProcess process) {
            this.identity = identity;
            this.process = process;
        }
    }

    private static final class Task {
        final Subject subject;
        final KernelProcess process;
        final String key;
        long seen;

        Task(Subject subject, KernelProcess process) {
            this.subject = subject;
            this.process = process;
            key = process.pid + ":" + process.startTicks;
        }
    }

    private static final class Delivery {
        final Task task;
        final SyscallTrace.Pair pair;
        final SyscallTrace.Event event;

        Delivery(Task task, SyscallTrace.Pair pair, SyscallTrace.Event event) {
            this.task = task;
            this.pair = pair;
            this.event = event;
        }
    }

    private RootTraceMain(String[] args) {
        if (args.length != 6 || !args[0].matches("[a-f0-9]{32}"))
            throw new IllegalArgumentException("Invalid collector arguments");
        token = args[0];
        controllerPid = Integer.parseInt(args[1]);
        controllerTicks = Long.parseLong(args[2]);
        controllerUid = Integer.parseInt(args[3]);
        seconds = Integer.parseInt(args[4]);
        if (controllerPid <= 0 || controllerTicks <= 0 || controllerUid < 10000 || seconds < 5 || seconds > 120)
            throw new IllegalArgumentException("Invalid collector lease");
        String arch = System.getProperty("os.arch", "");
        if (arch.equals("aarch64")) positiveNumber = 129;
        else if (arch.equals("x86_64") || arch.equals("amd64")) positiveNumber = 62;
        else throw new IllegalArgumentException("Unsupported syscall ABI: " + arch);
        for (String number : args[5].split(",", -1)) {
            int nr = Integer.parseInt(number);
            if (nr < 0 || nr > 1024 || numbers.size() == 32) throw new IllegalArgumentException("Invalid syscall set");
            numbers.add(nr);
        }
    }

    public static void main(String[] args) {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            System.err.println("Root syscall collector requires Android 11 or newer");
            return;
        }
        RootTraceMain collector = null;
        try {
            Os.fcntlInt(
                    FileDescriptor.out,
                    OsConstants.F_SETFL,
                    Os.fcntlInt(FileDescriptor.out, OsConstants.F_GETFL, 0) | OsConstants.O_NONBLOCK);
            Os.fcntlInt(
                    FileDescriptor.err,
                    OsConstants.F_SETFL,
                    Os.fcntlInt(FileDescriptor.err, OsConstants.F_GETFL, 0) | OsConstants.O_NONBLOCK);
            collector = new RootTraceMain(args);
            RootTraceMain owned = collector;
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(
                            () -> {
                                // The main thread exclusively owns the trace pipe, queues and instance. A VM
                                // shutdown hook requests termination; it never races a second drain/cleanup.
                                owned.shutdownRequested = true;
                                try {
                                    owned.cleanupDone.await(6, TimeUnit.SECONDS);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                }
                            },
                            "meowscope-trace-cleanup"));
            collector.run();
        } catch (Throwable failure) {
            if (collector != null) {
                collector.reason = failure instanceof LeaseEnded
                        ? failure.getMessage()
                        : failure.getClass().getSimpleName() + ": " + failure.getMessage();
                if (!(failure instanceof LeaseEnded)) {
                    try {
                        collector.emit(new JSONObject()
                                .put("type", failure instanceof UnsupportedOperationException ? "UNSUPPORTED" : "ERROR")
                                .put("message", collector.reason));
                    } catch (Exception ignored) {
                    }
                }
            }
        } finally {
            if (collector != null) {
                try {
                    collector.cleanup();
                } finally {
                    collector.cleanupDone.countDown();
                }
            }
        }
    }

    private void emit(JSONObject row) throws JSONException, IOException {
        row.put("collector", token);
        byte[] encoded = (row + "\n").getBytes(StandardCharsets.UTF_8);
        // Never wait for a stalled controller. Control messages have a separate reserved budget.
        if (queuedBytes + encoded.length > 4 * 1024 * 1024 && "EVENT".equals(row.optString("type"))) {
            outputDrops++;
            return;
        }
        if (queuedBytes + encoded.length > 4 * 1024 * 1024 + 262144)
            throw new IOException("Controller output backlog full");
        outgoing.addLast(encoded);
        queuedBytes += encoded.length;
        flushOutput();
    }

    private void flushOutput() throws IOException {
        for (int attempt = 0; attempt < 32 && !outgoing.isEmpty(); attempt++) {
            byte[] first = outgoing.peekFirst();
            try {
                int written = Os.write(FileDescriptor.out, first, outputOffset, first.length - outputOffset);
                if (written <= 0) return;
                outputOffset += written;
                queuedBytes -= written;
                if (outputOffset == first.length) {
                    outgoing.removeFirst();
                    outputOffset = 0;
                }
            } catch (ErrnoException error) {
                if (error.errno == OsConstants.EAGAIN) {
                    outputBackpressure++;
                    return;
                }
                if (error.errno == OsConstants.EINTR) return;
                throw new IOException("Controller output disconnected", error);
            }
        }
    }

    private synchronized void setup() throws Exception {
        if (shutdownRequested) throw new LeaseEnded("PROCESS_SHUTDOWN");
        if (closed || Os.getuid() != 0) throw new SecurityException("Root collector requires UID 0");
        if (!KernelProcess.read(controllerPid).matches(controllerUid, controllerTicks))
            throw new SecurityException("Controller birth mismatch");
        File owned = RootTraceReaper.instance(controllerUid, token);
        if (!owned.mkdir()) throw new IOException("Cannot create exclusive tracefs instance");
        instance = owned;
        write("tracing_on", "0");
        write("current_tracer", "nop");
        File[] cpus = new File(instance, "per_cpu").listFiles();
        if (cpus == null || cpus.length > 32) throw new IOException("Unsupported trace CPU/buffer budget");
        write("buffer_size_kb", "2048");
        write("trace_clock", "mono");
        write("options/context-info", "1");
        if (new File(instance, "options/nsec").isFile()) write("options/nsec", "1");
        write("options/event-fork", "1");
        StringBuilder seeds = new StringBuilder(Integer.toString(Os.getpid()));
        int zygotes = 0;
        File[] processes = new File("/proc").listFiles();
        if (processes == null) throw new IOException("Cannot enumerate creation sources");
        for (File file : processes) {
            if (!file.getName().matches("[0-9]+")) continue;
            try {
                KernelProcess process = KernelProcess.read(Integer.parseInt(file.getName()));
                if (process.tgid == process.pid
                        && (process.uid == 0 && process.domain.equals("u:r:zygote:s0")
                                || process.domain.startsWith("u:r:app_zygote:"))) {
                    seeds.append(' ').append(process.pid);
                    zygotes++;
                }
            } catch (IOException gone) {
            }
        }
        if (zygotes == 0) throw new IOException("No verified zygote creation source");
        write("set_event_pid", seeds.toString());
        Set<Integer> selected = new LinkedHashSet<>(numbers);
        selected.add(positiveNumber);
        StringJoiner filter = new StringJoiner(" || ");
        for (int number : selected) filter.add("id == " + number);
        for (String kind : List.of("sys_enter", "sys_exit")) {
            write("events/raw_syscalls/" + kind + "/filter", filter.toString());
            write("events/raw_syscalls/" + kind + "/enable", "1");
        }
        for (String kind : List.of("sched_process_fork", "sched_process_exit", "sched_process_exec"))
            write("events/sched/" + kind + "/enable", "1");
        tickNanos = 1_000_000_000L / Os.sysconf(OsConstants._SC_CLK_TCK);
        clockOffset = SystemClock.elapsedRealtimeNanos() - System.nanoTime();
        pipe = Os.open(
                new File(instance, "trace_pipe").getPath(),
                OsConstants.O_RDONLY | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC,
                0);
        started = System.nanoTime();
        deadline = SystemClock.elapsedRealtime() + seconds * 1000L;
        write("tracing_on", "1");
    }

    private void write(String path, String value) throws IOException {
        try (FileOutputStream file = new FileOutputStream(new File(instance, path))) {
            file.write((value + "\n").getBytes(StandardCharsets.US_ASCII));
        }
    }

    private void run() throws Exception {
        if (Os.getuid() != 0 || !KernelProcess.read(controllerPid).matches(controllerUid, controllerTicks))
            throw new SecurityException("Root collector/controller identity mismatch");
        File traceRoot =
                RootTraceReaper.instance(controllerUid, token).getParentFile().getParentFile();
        if (!new File(traceRoot, "instances").isDirectory())
            throw new UnsupportedOperationException("Tracefs instances are unavailable on this kernel");
        for (String event : List.of("sys_enter", "sys_exit"))
            if (!new File(traceRoot, "events/raw_syscalls/" + event + "/format").isFile())
                throw new UnsupportedOperationException("Kernel raw_syscalls/" + event + " is unavailable");
        Thread input = new Thread(
                () -> {
                    try {
                        Reader reader = new InputStreamReader(System.in, StandardCharsets.UTF_8);
                        StringBuilder line = new StringBuilder();
                        int c;
                        while ((c = reader.read()) != -1 && !closed) {
                            if (c == '\n') {
                                if (!commands.offer(line.toString())) throw new IOException("Command queue full");
                                line.setLength(0);
                            } else {
                                if (line.length() == 8192) throw new IOException("Command too long");
                                line.append((char) c);
                            }
                        }
                    } catch (IOException ignored) {
                    } finally {
                        eof = true;
                    }
                },
                "meowscope-trace-input");
        input.setDaemon(true);
        input.start();
        deadline = SystemClock.elapsedRealtime() + 10000;
        KernelProcess self = KernelProcess.read(Os.getpid());
        emit(new JSONObject()
                .put("type", "CREATED")
                .put("collectorPid", self.pid)
                .put("collectorUid", self.uid)
                .put("collectorStartTicks", self.startTicks)
                .put("path", RootTraceReaper.instance(controllerUid, token).getPath()));
        // No tracefs resource exists until the controller has durably recorded this process birth.
        // A killed helper can then be reaped after restart without deleting any live/foreign session.
        while (true) {
            ensureLease();
            String command = commands.poll();
            if (command == null) {
                flushOutput();
                SystemClock.sleep(5);
                continue;
            }
            JSONObject ack = new JSONObject(command);
            if (!token.equals(ack.getString("collector"))) throw new SecurityException("Collector receipt mismatch");
            if ("stop".equals(ack.getString("op"))) throw new LeaseEnded("STOPPED");
            if (!"ack-created".equals(ack.getString("op")))
                throw new IllegalArgumentException("Creation receipt is required");
            break;
        }
        setup();
        Os.kill(Os.getpid(), 0); // Positive enter+exit must be observed, not inferred from setup success.
        byte[] bytes = new byte[8192];
        long checked = 0;
        while (!closed) {
            if (shutdownRequested) {
                reason = "PROCESS_SHUTDOWN";
                break;
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                reason = "LEASE_EXPIRED";
                break;
            }
            if (!ready && System.nanoTime() - started > 5_000_000_000L)
                throw new IOException("Positive syscall enter/exit not observed");
            drain(bytes, partial);
            String command;
            while ((command = commands.poll()) != null) {
                JSONObject request = new JSONObject(command);
                if (!token.equals(request.getString("collector")))
                    throw new SecurityException("Collector token mismatch");
                if ("stop".equals(request.getString("op"))) {
                    reason = "STOPPED";
                    return;
                }
                if (!ready) throw new IllegalStateException("Collector is not READY");
                if ("attach".equals(request.getString("op"))) attach(request.getJSONObject("target"));
                else if ("detach".equals(request.getString("op"))) detach(request.getString("instance"), "DETACHED");
                else if ("mark".equals(request.getString("op")))
                    emit(new JSONObject()
                            .put("type", "MARK")
                            .put("label", request.getString("label"))
                            .put("monotonicNanos", System.nanoTime())
                            .put("boottimeNanos", SystemClock.elapsedRealtimeNanos()));
                else throw new IllegalArgumentException("Unknown collector command");
            }
            if (eof) {
                reason = "CONTROLLER_EOF";
                break;
            }
            flushOutput();
            long now = SystemClock.elapsedRealtime();
            if (now - checked >= 200) {
                checked = now;
                if (!KernelProcess.read(controllerPid).matches(controllerUid, controllerTicks)) {
                    reason = "CONTROLLER_GONE";
                    break;
                }
                sampleLoss();
                refreshTasks();
            }
            // Yield only when the trace was drained; a backlog already has work to do.
            if (lastDrainEmpty) SystemClock.sleep(5);
        }
    }

    private boolean lastDrainEmpty;

    private boolean drain(byte[] bytes, StringBuilder partial) throws Exception {
        lastDrainEmpty = false;
        for (int round = 0; round < 2; round++) {
            int count;
            try {
                count = Os.read(pipe, bytes, 0, bytes.length);
            } catch (ErrnoException empty) {
                if (empty.errno == OsConstants.EAGAIN) {
                    lastDrainEmpty = true;
                    return true;
                }
                if (empty.errno == OsConstants.EINTR) continue;
                throw empty;
            }
            if (count <= 0) {
                lastDrainEmpty = true;
                return true;
            }
            for (int i = 0; i < count; i++) {
                int c = bytes[i] & 255;
                if (c == '\n') {
                    accept(partial.toString());
                    partial.setLength(0);
                } else {
                    if (partial.length() >= 16384) throw new IOException("Trace record exceeds bound");
                    partial.append((char) c);
                }
            }
            flushBatch();
        }
        return false;
    }

    private void ensureLease() throws LeaseEnded {
        if (closed) return;
        if (shutdownRequested) throw new LeaseEnded("PROCESS_SHUTDOWN");
        if (SystemClock.elapsedRealtime() >= deadline) throw new LeaseEnded("LEASE_EXPIRED");
        if (eof) throw new LeaseEnded("CONTROLLER_EOF");
    }

    private void accept(String line) throws Exception {
        // Finish bytes already read before handling EOF/lease expiry. Unwinding midway through
        // this block would silently discard its suffix and leave a corrupt partial line.
        if (line.contains("LOST") && line.contains("EVENT")) {
            lineLoss++;
            invalidateTasks();
            return;
        }
        SyscallTrace.Event event = SyscallTrace.parse(line);
        if (event == null) {
            if (!line.startsWith("#") && !line.trim().isEmpty()) malformed++;
            return;
        }
        Raw raw = new Raw(++ordinal, event);
        if (history.size() == 32768) {
            history.removeFirst();
            historyDrops++;
        }
        history.addLast(raw);
        if ("sched_process_fork".equals(event.kind)) {
            retireTask(event.child);
            if (births.size() >= 8192) births.clear();
            births.put(event.child, new Birth(ordinal, event.nanos));
        } else if ("sched_process_exit".equals(event.kind) || "sched_process_exec".equals(event.kind)) {
            retireTask(event.tid);
            births.remove(event.tid);
            return;
        }
        if (!closed && !ready && event.tid == Os.getpid() && event.number == positiveNumber) {
            var pair = positive.accept("positive", event);
            if (pair != null
                    && "PAIRED".equals(pair.status)
                    && pair.enter.arguments[0] == Os.getpid()
                    && pair.enter.arguments[1] == 0
                    && pair.exit.result == 0) {
                ready = true;
                readyNanos = System.nanoTime();
                KernelProcess self = KernelProcess.read(Os.getpid());
                int pipeCapacity;
                try {
                    pipeCapacity = Os.fcntlInt(FileDescriptor.out, 1032 /* Linux F_GETPIPE_SZ */, 0);
                } catch (ErrnoException notPipe) {
                    pipeCapacity = -1;
                }
                emit(new JSONObject()
                        .put("type", "READY")
                        .put("path", instance.getPath())
                        .put("collectorPid", self.pid)
                        .put("collectorUid", self.uid)
                        .put("collectorDomain", self.domain)
                        .put("collectorStartTicks", self.startTicks)
                        .put("clock", "MONOTONIC")
                        .put("monotonicNanos", readyNanos)
                        .put("boottimeNanos", SystemClock.elapsedRealtimeNanos())
                        .put("positiveEnter", pair.enter.nanos)
                        .put("positiveExit", pair.exit.nanos)
                        .put("positiveNumber", positiveNumber)
                        .put("positiveResult", pair.exit.result)
                        .put("outputPipeCapacity", pipeCapacity)
                        .put("abi", System.getProperty("os.arch")));
            }
        }
        Task task = tasks.get(event.tid);
        if (task != null) deliver(task, raw, false);
    }

    private void attach(JSONObject identity) throws Exception {
        sampleLoss();
        String id = identity.getString("instance");
        if (!id.matches("[A-Za-z0-9_.:-]{1,128}") || subjects.size() >= 16 && !subjects.containsKey(id))
            throw new IllegalArgumentException("Invalid target or target quota");
        int pid = identity.getInt("pid"), uid = identity.getInt("uid");
        long ticks = identity.getLong("startTicks");
        KernelProcess process = KernelProcess.read(pid);
        if (!process.matches(uid, ticks) || process.tgid != pid || uid < 10000)
            throw new SecurityException("Target UID/PID/birth mismatch");
        if (subjects.containsKey(id)) return;
        for (Subject previous : subjects.values())
            if (previous.process.pid == pid) throw new SecurityException("PID already has an admitted instance");
        Subject subject = new Subject(identity, process);
        subjects.put(id, subject);
        Birth birth = births.get(pid);
        long offsetNow = SystemClock.elapsedRealtimeNanos() - System.nanoTime();
        boolean fromBirth = birth != null
                && !history.isEmpty()
                && history.peekFirst().ordinal <= birth.ordinal
                && birth.nanos >= readyNanos
                && kernelLoss == 0
                && lineLoss == 0
                && malformed == 0
                && Math.abs(offsetNow - clockOffset) < tickNanos
                && matchesBirth(process, birth);
        addTask(subject, process);
        refreshTasks();
        // The acknowledgement is the live-filter barrier. Publishing it before adding existing
        // Binder TIDs allowed the controller to trigger work that had not yet entered the filter.
        emit(new JSONObject()
                .put("type", "ATTACHED")
                .put("target", identity)
                .put("domain", process.domain)
                .put("startTicks", ticks)
                .put("coverage", fromBirth ? "BIRTH_BUFFERED" : "PARTIAL_PRE_ATTACH")
                .put("birthMonotonicNanos", birth == null ? 0 : birth.nanos)
                .put("historyDrops", historyDrops)
                .put("kernelLost", kernelLoss)
                .put("lineLoss", lineLoss)
                .put("shortLivedThreads", "Unverified exited tasks are not attributed"));
    }

    private boolean matchesBirth(KernelProcess process, Birth birth) {
        long bootNanos = birth.nanos + clockOffset;
        return bootNanos >= process.startTicks * tickNanos - tickNanos
                && bootNanos < (process.startTicks + 2) * tickNanos;
    }

    private void addTask(Subject subject, KernelProcess process) throws Exception {
        // Append only after the caller has verified UID/TGID/birth. The kernel adds future children
        // under event-fork, so no userspace PID polling is used as an earliest-coverage barrier.
        try (FileOutputStream filter = new FileOutputStream(new File(instance, "set_event_pid"), true)) {
            filter.write((process.pid + "\n").getBytes(StandardCharsets.US_ASCII));
        }
        Task task = new Task(subject, process);
        tasks.put(process.pid, task);
        subject.tids.add(process.pid);
        Birth birth = births.get(process.pid);
        // Historical records require the actual fork event and the matching kernel birth time.
        // With no birth evidence, begin only after admission; a reused TID cannot inherit old rows.
        if (birth == null || !matchesBirth(process, birth)) {
            task.seen = ordinal;
            return;
        }
        int checked = 0;
        for (Raw raw : history) {
            if ((++checked & 127) == 0) ensureLease();
            if (raw.ordinal >= birth.ordinal && raw.event.tid == process.pid) deliver(task, raw, true);
        }
    }

    private void refreshTasks() throws Exception {
        for (Subject subject : new ArrayList<>(subjects.values())) {
            int pid = subject.process.pid;
            KernelProcess leader;
            try {
                leader = KernelProcess.read(pid);
            } catch (IOException gone) {
                detach(subject.identity.getString("instance"), "PROCESS_GONE");
                continue;
            }
            if (!leader.matches(subject.process.uid, subject.process.startTicks)) {
                detach(subject.identity.getString("instance"), "BIRTH_CHANGED");
                continue;
            }
            File[] files = new File("/proc/" + pid + "/task").listFiles();
            if (files == null) continue;
            Set<Integer> current = new HashSet<>();
            for (File file : files) {
                int tid;
                try {
                    tid = Integer.parseInt(file.getName());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                KernelProcess process;
                try {
                    process = KernelProcess.read(tid);
                } catch (IOException gone) {
                    continue;
                }
                if (process.tgid != pid || process.uid != leader.uid) continue;
                current.add(tid);
                Task previous = tasks.get(tid);
                if (previous != null && previous.process.startTicks != process.startTicks) retireTask(tid);
                if (!tasks.containsKey(tid) && tasks.size() < 4096) addTask(subject, process);
            }
            for (int tid : new ArrayList<>(subject.tids)) if (!current.contains(tid)) retireTask(tid);
        }
    }

    private void deliver(Task task, Raw raw, boolean historical) throws Exception {
        if (raw.ordinal <= task.seen) return;
        task.seen = raw.ordinal;
        SyscallTrace.Event e = raw.event;
        if (!numbers.contains(e.number)) return;
        SyscallTrace.Pair pair = pairs.accept(task.key, e);
        if (pair == null) return;
        if (!historical) batch.add(new Delivery(task, pair, e));
        else emitPair(task, pair, e);
    }

    private void flushBatch() throws Exception {
        if (batch.isEmpty()) return;
        // Validate AFTER reading this batch, once per task birth. Every queued event predates
        // the snapshot; a fork/exit, lost record, or changed birth revokes the cached Task object.
        // This preserves identity checks without four procfs reads for every syscall pair.
        sampleLoss();
        Map<Task, Boolean> verified = new IdentityHashMap<>();
        try {
            for (Delivery delivery : batch) {
                Task task = delivery.task;
                if (tasks.get(delivery.event.tid) != task) continue;
                if (!verified.containsKey(task)) {
                    boolean valid = false;
                    try {
                        KernelProcess current = KernelProcess.read(delivery.event.tid);
                        valid = current.matches(task.process.uid, task.process.startTicks)
                                && current.tgid == task.subject.process.pid;
                    } catch (IOException gone) {
                    }
                    verified.put(task, valid);
                    if (!valid) retireTask(delivery.event.tid);
                }
                if (verified.get(task)) emitPair(task, delivery.pair, delivery.event);
            }
        } finally {
            batch.clear();
        }
    }

    private void emitPair(Task task, SyscallTrace.Pair pair, SyscallTrace.Event e) throws Exception {
        JSONObject identity = task.subject.identity;
        JSONArray args = new JSONArray();
        if (pair.enter != null) for (long arg : pair.enter.arguments) args.put("0x" + Long.toUnsignedString(arg, 16));
        emit(new JSONObject()
                .put("type", "EVENT")
                .put("sequence", ++outputSequence)
                .put("source", "root-syscall")
                .put("instance", identity.getString("instance"))
                .put("pid", task.subject.process.pid)
                .put("tid", e.tid)
                .put("uid", task.process.uid)
                .put("domain", task.process.domain)
                .put("role", identity.optString("role", "app"))
                .put("startTicks", task.subject.process.startTicks)
                .put("taskStartTicks", task.process.startTicks)
                .put("clock", "MONOTONIC")
                .put("number", e.number)
                .put("arguments", args)
                .put("enterNanos", pair.enter == null ? 0 : pair.enter.nanos)
                .put("exitNanos", pair.exit == null ? 0 : pair.exit.nanos)
                .put("rawResult", pair.exit == null ? JSONObject.NULL : pair.exit.result)
                .put("pairing", pair.status)
                .put("cpu", e.cpu)
                .put("identityAt", "admission")
                .put("eventCredentialsVerified", false));
    }

    private void retireTask(int tid) {
        Task task = tasks.remove(tid);
        if (task != null) {
            task.subject.tids.remove(tid);
            pairs.retire(task.key);
        }
    }

    private void detach(String id, String why) throws Exception {
        Subject subject = subjects.remove(id);
        if (subject == null) return;
        for (int tid : new ArrayList<>(subject.tids)) retireTask(tid);
        emit(new JSONObject().put("type", "DETACHED").put("instance", id).put("reason", why));
    }

    private void sampleLoss() throws IOException {
        long total = 0;
        File[] cpus = new File(instance, "per_cpu").listFiles();
        if (cpus == null) throw new IOException("Cannot read trace loss counters");
        for (File cpu : cpus) {
            String stats = KernelProcess.read(new File(cpu, "stats"), 8192);
            for (String line : stats.split("\n")) {
                String[] field = line.split(":", 2);
                if (field.length == 2
                        && Set.of("overrun", "commit overrun", "dropped events").contains(field[0].trim()))
                    total += Long.parseLong(field[1].trim());
            }
        }
        if (total > kernelLoss) invalidateTasks();
        kernelLoss = Math.max(kernelLoss, total);
    }

    private void invalidateTasks() {
        pairs.lost();
        history.clear();
        births.clear();
        tasks.clear();
        for (Subject subject : subjects.values()) subject.tids.clear();
    }

    private synchronized void cleanup() {
        if (closed) return;
        closed = true;
        boolean removed = instance == null;
        String failure = "";
        if (instance != null) {
            try {
                write("tracing_on", "0");
                if (pipe != null) {
                    byte[] bytes = new byte[8192];
                    long until = SystemClock.elapsedRealtime() + 2000;
                    drainIncomplete = true;
                    while (SystemClock.elapsedRealtime() < until) {
                        if (drain(bytes, partial)) {
                            drainIncomplete = partial.length() != 0;
                            break;
                        }
                    }
                    Os.close(pipe);
                    pipe = null;
                }
                sampleLoss();
                write("events/enable", "0");
            } catch (Exception error) {
                failure = error.toString();
            }
            if (pipe != null) {
                try {
                    Os.close(pipe);
                } catch (Exception ignored) {
                }
                pipe = null;
            }
            removed = instance.delete();
        }
        JSONObject report = new JSONObject();
        try {
            report.put("type", "STOPPED")
                    .put("collector", token)
                    .put("reason", reason)
                    .put("removed", removed)
                    .put("cleanupError", failure)
                    .put("kernelLost", kernelLoss)
                    .put("lineLoss", lineLoss)
                    .put("historyDrops", historyDrops)
                    .put("malformed", malformed)
                    .put("outputDropped", outputDrops)
                    .put("drainIncomplete", drainIncomplete)
                    .put("unmatched", pairs.unmatched)
                    .put("pending", pairs.pending())
                    .put("replaced", pairs.replaced)
                    .put("capacityDrops", pairs.capacityDrops)
                    .put("clockErrors", pairs.clockErrors)
                    .put("latest", outputSequence);
            emit(report);
        } catch (Exception ignored) {
        }
        // Resource release is already complete. A healthy reader gets a bounded opportunity to
        // receive the final acknowledgement; a paused reader cannot extend this beyond 2 seconds.
        long until = SystemClock.elapsedRealtime() + 2000;
        while (!outgoing.isEmpty() && SystemClock.elapsedRealtime() < until) {
            try {
                flushOutput();
            } catch (IOException disconnected) {
                break;
            }
            if (!outgoing.isEmpty()) SystemClock.sleep(5);
        }
        // Independent, nonblocking final receipt: stdout may contain queued events which the
        // controller stopped reading. Report actual EAGAIN and unsent bytes after the flush bound.
        try {
            report.put("outputBackpressure", outputBackpressure).put("outputUnsentBytes", queuedBytes);
            byte[] bytes = (STOP_REPORT_PREFIX + report + "\n").getBytes(StandardCharsets.UTF_8);
            // Below PIPE_BUF: one atomic write, or fail without delaying resource release.
            if (bytes.length <= 4096) Os.write(FileDescriptor.err, bytes, 0, bytes.length);
        } catch (Exception ignored) {
        }
    }
}
