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
import android.content.SharedPreferences;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** One durable collector birth. The helper cannot allocate tracefs until this receipt is committed. */
final class RootTraceLease {
    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("root-trace-lease", 0);
    }

    static synchronized void record(Context context, String token, JSONObject row) throws Exception {
        if (!token.equals(row.getString("collector"))
                || row.getInt("collectorUid") != 0
                || row.getInt("collectorPid") <= 0
                || row.getLong("collectorStartTicks") <= 0)
            throw new SecurityException("Invalid collector creation receipt");
        String previous = store(context).getString("lease", null);
        if (previous != null && !token.equals(new JSONObject(previous).getString("collector")))
            throw new IllegalStateException("Previous root collector still needs recovery");
        JSONObject lease = new JSONObject()
                .put("collector", token)
                .put("uid", android.os.Process.myUid())
                .put("pid", row.getInt("collectorPid"))
                .put("ticks", row.getLong("collectorStartTicks"));
        if (!store(context).edit().putString("lease", lease.toString()).commit())
            throw new IOException("Cannot persist root collector lease");
    }

    static synchronized void clear(Context context, String token) throws Exception {
        String previous = store(context).getString("lease", null);
        if (previous != null && token.equals(new JSONObject(previous).getString("collector"))) {
            if (!store(context).edit().remove("lease").commit())
                throw new IOException("Cannot clear collector receipt");
        }
    }

    static synchronized void recover(Context context) throws Exception {
        recover(context, null);
    }

    static synchronized boolean recover(Context context, String expected) throws Exception {
        String previous = store(context).getString("lease", null);
        if (previous == null) return false;
        JSONObject lease = new JSONObject(previous);
        String token = lease.getString("collector");
        if (expected != null && !expected.equals(token)) throw new SecurityException("Collector lease changed");
        int uid = lease.getInt("uid"), pid = lease.getInt("pid");
        long ticks = lease.getLong("ticks");
        if (!token.matches("[a-f0-9]{32}") || uid != android.os.Process.myUid() || pid <= 0 || ticks <= 0)
            throw new SecurityException("Invalid stored collector identity");
        String apk = "'" + context.getApplicationInfo().sourceDir.replace("'", "'\\''") + "'";
        String command = "CLASSPATH=" + apk + " exec /system/bin/app_process64 /system/bin "
                + "io.github.xiaotong6666.meowscope.trace.RootTraceReaper " + token + " " + uid + " " + pid + " "
                + ticks;
        java.lang.Process helper = new ProcessBuilder("su", "-c", command).start();
        try (InputStream input = helper.getInputStream();
                InputStream errors = helper.getErrorStream();
                OutputStream commands = helper.getOutputStream()) {
            commands.close();
            if (!helper.waitFor(15, TimeUnit.SECONDS))
                throw new IOException("Root recovery did not finish; lease retained");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] block = new byte[1024];
            int count;
            while ((count = input.read(block)) != -1) {
                if (bytes.size() + count > 8192) throw new IOException("Invalid recovery response");
                bytes.write(block, 0, count);
            }
            JSONObject result = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
            if (helper.exitValue() != 0
                    || !token.equals(result.optString("collector"))
                    || !result.optBoolean("removed"))
                throw new IOException("Root recovery refused: " + result.optString("message"));
        } finally {
            // This is only our su client. Do not signal a PID from the durable target receipt.
            // Closing all three pipes also covers an authorization prompt or interrupted wait.
            if (helper.isAlive()) {
                helper.destroy();
                try {
                    if (!helper.waitFor(1, TimeUnit.SECONDS)) helper.destroyForcibly();
                } catch (InterruptedException interrupted) {
                    helper.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
        }
        clear(context, token);
        return true;
    }
}
