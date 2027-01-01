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

import android.content.Context;
import android.os.Bundle;
import android.provider.Settings;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Durable stop intents, bound to a boot and an authenticated process instance, never just a PID. */
final class StartupStopStore {
    static final class Entry {
        final String instance, pkg, process, script, request;
        final int pid, uid;
        final long through;

        Entry(Bundle target, String script, long through) {
            this(
                    target.getString("instance"),
                    target.getString("package"),
                    target.getString("process"),
                    target.getInt("pid"),
                    target.getInt("uid"),
                    script,
                    through,
                    UUID.randomUUID().toString());
        }

        private Entry(
                String instance,
                String pkg,
                String process,
                int pid,
                int uid,
                String script,
                long through,
                String request) {
            token(instance);
            token(request);
            scriptId(script);
            if (pkg == null
                    || !pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
                    || pkg.length() > 255
                    || process == null
                    || process.isEmpty()
                    || process.length() > 255
                    || pid <= 0
                    || uid < 0
                    || through < -1) throw new IllegalArgumentException("Invalid durable stop identity");
            this.instance = instance;
            this.pkg = pkg;
            this.process = process;
            this.pid = pid;
            this.uid = uid;
            this.script = script;
            this.through = through;
            this.request = request;
        }

        String key() {
            return instance + "/" + script;
        }

        boolean matches(Bundle target) {
            return instance.equals(target.getString("instance"))
                    && pkg.equals(target.getString("package"))
                    && process.equals(target.getString("process"))
                    && pid == target.getInt("pid")
                    && uid == target.getInt("uid");
        }

        Entry through(long generation) {
            return new Entry(instance, pkg, process, pid, uid, script, generation, request);
        }

        JSONObject json() throws JSONException {
            return new JSONObject()
                    .put("instance", instance)
                    .put("package", pkg)
                    .put("process", process)
                    .put("pid", pid)
                    .put("uid", uid)
                    .put("script", script)
                    .put("through", through)
                    .put("request", request);
        }
    }

    private final AtomicFile file;
    private final int boot;
    private Map<String, Entry> entries = new LinkedHashMap<>();

    StartupStopStore(Context context) throws IOException {
        file = new AtomicFile(new File(context.getFilesDir(), "startup-stops-v1.json"));
        boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (boot < 0) throw new IOException("Cannot establish boot identity for pending stops");
        byte[] bytes;
        try (InputStream input = file.openRead()) {
            bytes = readBounded(input);
        } catch (FileNotFoundException absent) {
            if (file.getBaseFile().exists() || new File(file.getBaseFile() + ".bak").exists()) throw absent;
            return;
        }
        if (bytes.length > 131072) throw new IOException("Oversized pending stop journal");
        try {
            JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            int version = root.getInt("version");
            if (root.length() != 3 || (version != 1 && version != 2))
                throw new IOException("Invalid pending stop journal");
            if (root.getInt("boot") != boot) {
                save(Map.of());
                return;
            }
            JSONArray rows = root.getJSONArray("entries");
            if (rows.length() > 64) throw new IOException("Pending stop journal quota exceeded");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row.length() != (version == 1 ? 7 : 8)) throw new IOException("Invalid pending stop entry");
                Entry entry = new Entry(
                        row.getString("instance"),
                        row.getString("package"),
                        row.getString("process"),
                        row.getInt("pid"),
                        row.getInt("uid"),
                        row.getString("script"),
                        row.getLong("through"),
                        version == 1 ? UUID.randomUUID().toString() : row.getString("request"));
                if (entries.put(entry.key(), entry) != null) throw new IOException("Duplicate pending stop entry");
            }
            if (version == 1) save(entries);
        } catch (JSONException | IllegalArgumentException failure) {
            throw new IOException("Invalid pending stop journal", failure);
        }
    }

    synchronized List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized Entry get(String key) {
        return entries.get(key);
    }

    synchronized void add(Collection<Entry> values) throws IOException {
        Map<String, Entry> next = new LinkedHashMap<>(entries);
        for (Entry entry : values) next.put(entry.key(), entry);
        save(next);
    }

    synchronized boolean fence(String key, String request, long through) throws IOException {
        Entry old = entries.get(key);
        if (old == null || !old.request.equals(request)) return false;
        if (old.through >= 0 && old.through != through) throw new IOException("Pending stop fence changed");
        Map<String, Entry> next = new LinkedHashMap<>(entries);
        next.put(key, old.through(through));
        save(next);
        return true;
    }

    synchronized boolean acknowledge(String key, String request) throws IOException {
        Entry entry = entries.get(key);
        if (entry == null || !entry.request.equals(request)) return false;
        remove(key);
        return true;
    }

    synchronized void remove(String key) throws IOException {
        if (!entries.containsKey(key)) return;
        Map<String, Entry> next = new LinkedHashMap<>(entries);
        next.remove(key);
        save(next);
    }

    private void save(Map<String, Entry> next) throws IOException {
        if (next.size() > 64) throw new IOException("Pending stop journal quota exceeded");
        byte[] bytes;
        try {
            JSONArray rows = new JSONArray();
            for (Entry entry : next.values()) rows.put(entry.json());
            bytes = new JSONObject()
                    .put("version", 2)
                    .put("boot", boot)
                    .put("entries", rows)
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
        } catch (JSONException error) {
            throw new IOException(error);
        }
        if (bytes.length > 131072) throw new IOException("Pending stop journal too large");
        FileOutputStream output = file.startWrite();
        try {
            output.write(bytes);
            file.finishWrite(output);
        } catch (IOException failure) {
            file.failWrite(output);
            throw failure;
        }
        // AtomicFile logs some rename/sync failures. Read back before treating the commit as durable.
        try (InputStream input = file.openRead()) {
            if (!Arrays.equals(bytes, readBounded(input)))
                throw new IOException("Pending stop journal commit unconfirmed");
        }
        entries = new LinkedHashMap<>(next);
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        while (output.size() <= 131072) {
            int count = input.read(buffer, 0, Math.min(buffer.length, 131073 - output.size()));
            if (count < 0) return output.toByteArray();
            output.write(buffer, 0, count);
        }
        throw new IOException("Oversized pending stop journal");
    }
}
