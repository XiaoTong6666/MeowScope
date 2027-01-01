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

package io.github.xiaotong6666.meowscope.bundle;

import static io.github.xiaotong6666.meowscope.bundle.BuildMessages.message;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Adds native attachments to a locally compiled unsigned DEXLab bundle. */
public final class NativeBundleWriter {
    private NativeBundleWriter() {}

    public static byte[] attach(byte[] source, List<NativeLibraryFile> libraries, int limit) throws Exception {
        if (source.length > limit) throw new IOException("Bundle exceeds size limit");
        if (libraries.isEmpty() || libraries.size() > NativeLibraryFile.MAX_COUNT)
            throw new IOException("Native library count");
        Map<String, byte[]> files = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(source))) {
            ZipEntry item;
            while ((item = input.getNextEntry()) != null) {
                String name = item.getName();
                if (item.isDirectory()
                        || files.containsKey(name)
                        || files.size() >= 65
                        || !(name.equals("config.json") || name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")))
                    throw new IOException("Expected an unsigned bundle without native attachments");
                byte[] bytes = DexsBundleReader.readBounded(input, (int) (DexsBundleReader.MAX_BUNDLE_BYTES - total));
                total += bytes.length;
                files.put(name, bytes);
            }
        }
        byte[] config = files.get("config.json");
        if (config == null) throw new IOException("Missing config.json");
        JSONObject metadata = new JSONObject(new String(config, StandardCharsets.UTF_8));
        if (metadata.has("signer") || metadata.has("nativeFiles") || metadata.has("nativeInitSha256"))
            throw new IOException("Expected an unsigned bundle without native attachments");
        JSONArray descriptors = new JSONArray();
        Map<String, Boolean> entries = new TreeMap<>();
        List<NativeLibraryFile> ordered = new ArrayList<>(libraries);
        ordered.sort(Comparator.comparing((NativeLibraryFile file) -> file.abi).thenComparing(file -> file.name));
        for (NativeLibraryFile library : ordered) {
            String path = NativeLibraryFile.path(library.abi, library.name);
            byte[] bytes = library.bytes();
            if (files.putIfAbsent(path, bytes) != null) throw new IOException("Duplicate native library: " + path);
            Boolean entry = entries.putIfAbsent(library.name, library.entry);
            if (entry != null && entry != library.entry) throw new IOException("Native entry differs between ABIs");
            total += bytes.length;
            if (total > DexsBundleReader.MAX_BUNDLE_BYTES)
                throw new IOException("Native attachments exceed size limit");
            descriptors.put(
                    new JSONObject().put("file", path).put("size", bytes.length).put("sha256", library.sha256));
        }
        StringBuilder manifest = new StringBuilder();
        for (var entry : entries.entrySet())
            if (entry.getValue()) manifest.append(entry.getKey()).append('\n');
        if (manifest.length() == 0) throw new IOException(message("native_entry_required"));
        if (manifest.length() > 4096) throw new IOException("Native entry manifest exceeds size limit");
        byte[] nativeManifest = manifest.toString().getBytes(StandardCharsets.US_ASCII);
        metadata.put("nativeFiles", descriptors).put("nativeInitSha256", BundleSigner.sha256Hex(nativeManifest));
        files.put("config.json", metadata.toString().getBytes(StandardCharsets.UTF_8));
        files.put("META-INF/xposed/native_init.list", nativeManifest);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                if (output.size() >= limit) throw new IOException(message("artifact_limit"));
                output.write(value);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                if (length > limit - output.size()) throw new IOException(message("artifact_limit"));
                output.write(bytes, offset, length);
            }
        })) {
            for (var item : files.entrySet()) {
                ZipEntry entry = new ZipEntry(item.getKey());
                entry.setTime(0);
                zip.putNextEntry(entry);
                zip.write(item.getValue());
                zip.closeEntry();
            }
        }
        byte[] result = output.toByteArray();
        new DexsBundleReader().read(new ByteArrayInputStream(result), new DexsBundleReader.Trust() {
            public boolean allowUnsigned() {
                return true;
            }

            public byte[] keyFor(BundleMeta meta) {
                return null;
            }
        });
        return result;
    }
}
