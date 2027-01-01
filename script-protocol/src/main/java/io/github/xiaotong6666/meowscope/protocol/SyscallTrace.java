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

package io.github.xiaotong6666.meowscope.protocol;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict decoder for the kernel's raw_syscalls text format. No syscall or pointer is executed. */
public final class SyscallTrace {
    private SyscallTrace() {}

    private static final Pattern HEADER = Pattern.compile(
            "^.*-(\\d+)\\s+(?:\\([^)]*\\)\\s+)?\\[(\\d+)]\\s+\\S+\\s+(\\d+)\\.(\\d{1,9}):\\s+(?:raw_syscalls:|sched:)?(sys_enter|sys_exit|sched_process_fork|sched_process_exit|sched_process_exec):\\s+(.*)$");
    private static final Pattern ENTER = Pattern.compile("NR (\\d+) \\(([^)]*)\\)");
    private static final Pattern EXIT = Pattern.compile("NR (\\d+) = (-?\\d+)");
    private static final Pattern FORK = Pattern.compile(".*\\bpid=(\\d+) child_comm=.* child_pid=(\\d+)");
    private static final Pattern PID = Pattern.compile(".*\\bpid=(\\d+)(?: .*|$)");

    public static final class Event {
        public final String kind;
        public final int tid, cpu, number, child;
        public final long nanos, result;
        public final long[] arguments;

        private Event(String kind, int tid, int cpu, long nanos, int number, int child, long result, long[] arguments) {
            this.kind = kind;
            this.tid = tid;
            this.cpu = cpu;
            this.nanos = nanos;
            this.number = number;
            this.child = child;
            this.result = result;
            this.arguments = arguments;
        }
    }

    /** Unrecognized and malformed lines are rejected, never represented as zero-valued events. */
    public static Event parse(String line) {
        if (line.length() > 4096) return null;
        Matcher h = HEADER.matcher(line);
        if (!h.matches()) return null;
        try {
            int tid = Integer.parseInt(h.group(1)), cpu = Integer.parseInt(h.group(2));
            long nanos = Math.addExact(
                    Math.multiplyExact(Long.parseLong(h.group(3)), 1_000_000_000L),
                    Long.parseLong((h.group(4) + "000000000").substring(0, 9)));
            String kind = h.group(5), body = h.group(6);
            int number = -1, child = 0;
            long result = 0;
            long[] args = new long[0];
            if ("sys_enter".equals(kind)) {
                Matcher m = ENTER.matcher(body);
                if (!m.matches()) return null;
                number = Integer.parseInt(m.group(1));
                String[] fields = m.group(2).split(", ", -1);
                if (fields.length != 6) return null;
                args = new long[6];
                for (int i = 0; i < 6; i++) args[i] = Long.parseUnsignedLong(fields[i], 16);
            } else if ("sys_exit".equals(kind)) {
                Matcher m = EXIT.matcher(body);
                if (!m.matches()) return null;
                number = Integer.parseInt(m.group(1));
                result = Long.parseLong(m.group(2));
            } else if ("sched_process_fork".equals(kind)) {
                Matcher m = FORK.matcher(body);
                if (!m.matches() || Integer.parseInt(m.group(1)) != tid) return null;
                child = Integer.parseInt(m.group(2));
            } else if ("sched_process_exit".equals(kind)) {
                Matcher m = PID.matcher(body);
                if (!m.matches() || Integer.parseInt(m.group(1)) != tid) return null;
            }
            if (tid <= 0 || nanos < 0) return null;
            return new Event(kind, tid, cpu, nanos, number, child, result, args);
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            return null;
        }
    }

    public static final class Pair {
        public final Event enter, exit;
        public final String status;

        Pair(Event enter, Event exit, String status) {
            this.enter = enter;
            this.exit = exit;
            this.status = status;
        }
    }

    /** One kernel syscall in flight per task birth; caller supplies a verified, non-reusable task key. */
    public static final class Pairs {
        private final Map<String, Event> pending = new HashMap<>();
        public long unmatched, replaced, clockErrors, capacityDrops;

        public Pair accept(String task, Event event) {
            if ("sys_enter".equals(event.kind)) {
                if (!pending.containsKey(task) && pending.size() == 4096) {
                    capacityDrops++;
                    return new Pair(event, null, "CAPACITY");
                }
                if (pending.put(task, event) != null) replaced++;
                return null;
            }
            if (!"sys_exit".equals(event.kind)) return null;
            Event enter = pending.remove(task);
            if (enter == null || enter.number != event.number) {
                unmatched++;
                return new Pair(null, event, "UNMATCHED_EXIT");
            }
            if (event.nanos < enter.nanos) {
                clockErrors++;
                return new Pair(enter, event, "CLOCK_ORDER");
            }
            return new Pair(enter, event, "PAIRED");
        }

        public void retire(String task) {
            if (pending.remove(task) != null) unmatched++;
        }

        public void lost() {
            unmatched += pending.size();
            pending.clear();
        }

        public int pending() {
            return pending.size();
        }
    }
}
