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

package payload;

import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.io.*;
import java.lang.reflect.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Target-specific mapping stays here; the runtime knows no business classes, keys or PID heuristics. */
public final class MaiHokuProbe implements DynamicScript {
    private static final String APK = "7c26e536060315b785331f90a29a7fb65b9ef13c51847548c3002808a5fee12f";
    private static final String PREFIX = "com.chunqiu.zygisktrace.";
    private int next;

    @Override public void onStart(ScriptContext context) throws Exception {
        if (!context.target().packageName().equals("com.chunqiuzygiskdetector")) throw new IllegalArgumentException("Profile package mismatch");
        verifyApk(context);
        ObservationTrace trace = context.observations();
        trace.note("profile", null, "zygisk-detector-1.3.4-48 apk=" + APK);
        select(context, trace, "s", "h", "i");
        select(context, trace, "e", "j", "k", "collect", "l", "mark", "s");
        select(context, trace, "NativeCollector", "capture", "channels", "faultHistory", "mountSample", "mountSelectCpu", "sidScan");
        select(context, trace, "ActivityNative", "groupThreads", "initialize", "localFork", "magiskVersion", "parentPid", "snapshot");
        select(context, trace, "m", "response", "activity", "f", "g");
        select(context, trace, "MainActivity", "S0");
        for (String type : new String[] {"b", "b$a", "e$a"})
            select(context, trace, type, "onBind", "onUnbind", "onTransact", "onServiceConnected", "onServiceDisconnected", "onBindingDied", "onNullBinding");

        Class<?> dispatcher = context.findClass("com.csul.ja");
        trace.observeInWindow(dispatcher.getDeclaredMethod("qu", Object[].class, long.class, Class.class), "vm-dispatch");
        trace.observeInWindow(JSONArray.class.getConstructor(String.class), "json-array");
        trace.observeInWindow(JSONObject.class.getConstructor(String.class), "json-object");
        trace.observeInWindow(JSONObject.class.getMethod("put", String.class, Object.class), "json-put");
        trace.observeInWindow(JSONObject.class.getMethod("optJSONArray", String.class), "json-array-get");
        trace.observeInWindow(JSONObject.class.getMethod("optJSONObject", String.class), "json-object-get");
        trace.observeInWindow(android.widget.TextView.class.getMethod("setText", CharSequence.class), "ui-text");
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL("https://example.invalid/").openConnection();
        // Creates a connection object only. No connect(), stream or network request is performed.
        trace.observeInWindow(connection.getClass().getMethod("getRequestMethod"), "https-method");
        Class<?> process = android.os.Process.class;
        trace.observe(process.getDeclaredMethod("getPids", String.class, int[].class), "process-pids");
        trace.observe(process.getDeclaredMethod("getPidsForCommands", String[].class), "process-commands");
        trace.observe(process.getDeclaredMethod("readProcFile", String.class, int[].class, String[].class, long[].class, float[].class), "process-file");
        trace.observe(process.getDeclaredMethod("readProcLines", String.class, String[].class, long[].class), "process-lines");
    }

    private void select(ScriptContext context, ObservationTrace trace, String name, String... selected) throws Exception {
        Class<?> owner = context.findClass(PREFIX + name);
        Set<String> names = new HashSet<>(Arrays.asList(selected));
        int found = 0;
        for (Method method : owner.getDeclaredMethods()) {
            if (!names.contains(method.getName())) continue;
            if (++next > 45) throw new IllegalStateException("Profile method quota exceeded");
            String label = name.replace('$', '_') + "." + method.getName() + "." + next;
            trace.observe(method, label);
            context.hook(method, label + ".window", chain -> {
                ObservationWindow window;
                try { window = trace.window(label); }
                catch (RuntimeException unavailable) { return chain.proceed(); }
                try {
                    // No assumption that a JNI method has argument 0. Preserve the original invocation and exception.
                    Object result = chain.proceed();
                    try { if (result instanceof JSONObject) {
                        JSONObject json = (JSONObject) result;
                        List<String> keys = new ArrayList<>();
                        Iterator<String> iterator = json.keys();
                        while (iterator.hasNext() && keys.size() < 16) {
                            String key = iterator.next();
                            keys.add(key.matches("[a-zA-Z_]{1,40}") ? key : "<other>");
                        }
                        trace.note("report-shape", result, "keys=" + keys);
                    } } catch (Throwable metadataFailure) { /* Optional metadata must preserve the original result. */ }
                    return result;
                } finally { try { window.close(); } catch (RuntimeException closed) { /* Preserve original exception. */ } }
            });
            found++;
        }
        if (found == 0) throw new IllegalStateException("Unsupported mapping for " + name);
    }

    private static void verifyApk(ScriptContext context) throws Exception {
        if (context.target().apkPaths().size() != 1) throw new IllegalArgumentException("Profile requires the pinned monolithic APK");
        File apk = new File(context.target().apkPaths().get(0));
        if (apk.length() <= 0 || apk.length() > 256L * 1024 * 1024) throw new IllegalArgumentException("Profile APK size");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(apk)) {
            byte[] bytes = new byte[32768]; int count;
            while ((count = input.read(bytes)) != -1) digest.update(bytes, 0, count);
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        if (!APK.equals(hex.toString())) throw new IllegalArgumentException("Profile APK digest mismatch; select a matching version profile");
    }
}
