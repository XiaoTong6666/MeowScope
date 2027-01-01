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

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.*;

/** /proc identities are checked on both sides of the root transport, never inferred from a name. */
public final class KernelProcess {
    private static final Pattern UID = Pattern.compile("(?m)^Uid:\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s*$");
    private static final Pattern TGID = Pattern.compile("(?m)^Tgid:\\s+(\\d+)\\s*$");
    public final int pid, uid, tgid;
    public final long startTicks;
    public final String domain;

    private KernelProcess(int pid, int uid, int tgid, long ticks, String domain) {
        this.pid = pid;
        this.uid = uid;
        this.tgid = tgid;
        this.startTicks = ticks;
        this.domain = domain;
    }

    public static String read(File file, int limit) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] bytes = new byte[2048];
            int count;
            while ((count = input.read(bytes)) != -1) {
                if (output.size() + count > limit) throw new IOException("File exceeds bound: " + file);
                output.write(bytes, 0, count);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    public static long startTicks(int pid) throws IOException {
        String stat = read(new File("/proc/" + pid + "/stat"), 8192);
        int end = stat.lastIndexOf(')');
        if (end < 0) throw new IOException("Malformed proc stat");
        String[] fields = stat.substring(end + 2).trim().split(" +");
        if (fields.length < 20) throw new IOException("Truncated proc stat");
        try {
            return Long.parseLong(fields[19]);
        } catch (NumberFormatException error) {
            throw new IOException(error);
        }
    }

    public static KernelProcess read(int pid) throws IOException {
        if (pid <= 0) throw new IOException("Invalid PID");
        long before = startTicks(pid);
        String status = read(new File("/proc/" + pid + "/status"), 32768);
        Matcher u = UID.matcher(status);
        Matcher t = TGID.matcher(status);
        if (!u.find() || !t.find() || !u.group(1).equals(u.group(2))) throw new IOException("Unstable credentials");
        String domain = read(new File("/proc/" + pid + "/attr/current"), 512)
                .replace("\u0000", "")
                .trim();
        if (startTicks(pid) != before) throw new IOException("Process birth changed");
        return new KernelProcess(pid, Integer.parseInt(u.group(1)), Integer.parseInt(t.group(1)), before, domain);
    }

    public boolean matches(int expectedUid, long expectedTicks) {
        return uid == expectedUid && startTicks == expectedTicks;
    }
}
