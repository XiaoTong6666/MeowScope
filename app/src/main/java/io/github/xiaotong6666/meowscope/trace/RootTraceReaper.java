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

import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Recovery for one durably recorded instance. Never kills a process or enumerates/deletes other sessions. */
public final class RootTraceReaper {
    public static File instance(int uid, String token) {
        if (uid < 10000 || token == null || !token.matches("[a-f0-9]{32}"))
            throw new IllegalArgumentException("Invalid lease identity");
        File root = new File("/sys/kernel/tracing");
        if (!new File(root, "instances").isDirectory()) root = new File("/sys/kernel/debug/tracing");
        return new File(root, "instances/meowscope_" + uid + "_" + token);
    }

    public static void main(String[] args) {
        JSONObject result = new JSONObject();
        try {
            if (Os.getuid() != 0 || args.length != 4) throw new SecurityException("Root recovery requires a lease");
            String token = args[0];
            int uid = Integer.parseInt(args[1]), pid = Integer.parseInt(args[2]);
            long ticks = Long.parseLong(args[3]);
            if (pid <= 0 || ticks <= 0) throw new IllegalArgumentException("Invalid collector birth");
            File instance = instance(uid, token);
            result.put("collector", token);
            if (instance.exists()) {
                boolean alive = false;
                try {
                    alive = KernelProcess.read(pid).matches(0, ticks);
                } catch (FileNotFoundException gone) {
                }
                if (alive) throw new IllegalStateException("Recorded collector is still alive; recovery refused");
                for (String path : new String[] {"tracing_on", "events/enable"}) {
                    try (FileOutputStream file = new FileOutputStream(new File(instance, path))) {
                        file.write("0\n".getBytes(StandardCharsets.US_ASCII));
                    }
                }
                if (!instance.delete()) throw new IOException("Cannot remove owned trace instance");
            }
            result.put("removed", true);
        } catch (Exception failure) {
            try {
                result.put("removed", false).put("message", failure.toString());
            } catch (Exception ignored) {
            }
        }
        System.out.println(result);
    }
}
