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

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Bounded, in-memory v2 reader. Never extracts archive paths to disk. */
public final class DexsBundleReader {
    public static final int MAX_DEX_ENTRY_BYTES = 64 * 1024 * 1024;
    public static final int MAX_BUNDLE_BYTES = 64 * 1024 * 1024;
    private static final String NATIVE_LIBRARY_PATH =
            "lib/(arm64-v8a|armeabi-v7a|x86_64|x86)/" + NativeLibraryFile.NAME_PATTERN;

    public interface Trust {
        boolean allowUnsigned();

        byte[] keyFor(BundleMeta meta) throws Exception;
    }
    /** Explicit opt-in, only for the fixture embedded in the installed module APK. */
    public static final Trust LOCAL_FIXTURE = new Trust() {
        public boolean allowUnsigned() {
            return true;
        }

        public byte[] keyFor(BundleMeta meta) {
            return null;
        }
    };

    public static final class Bundle {
        private final BundleMeta meta;
        private final List<byte[]> dexes;
        private final List<NativeLibraryFile> libraries;

        private Bundle(BundleMeta meta, List<byte[]> dexes, List<NativeLibraryFile> libraries) {
            this.meta = meta;
            this.dexes = dexes;
            this.libraries = List.copyOf(libraries);
        }

        public List<NativeLibraryFile> nativeLibraries() {
            return libraries;
        }

        public BundleMeta meta() {
            return meta;
        }

        public ByteBuffer[] buffers() {
            return dexes.stream()
                    .map(b -> ByteBuffer.wrap(b.clone()).asReadOnlyBuffer())
                    .toArray(ByteBuffer[]::new);
        }
    }

    public Bundle read(InputStream input, Trust trust) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new LimitedInputStream(input, MAX_BUNDLE_BYTES))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory()
                        || !(name.equals("config.json")
                                || name.equals("signature.bin")
                                || name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")
                                || name.equals("META-INF/xposed/native_init.list")
                                || name.matches(NATIVE_LIBRARY_PATH)))
                    throw new IOException("Unexpected ZIP entry: " + name);
                if (entries.size() >= 131 || entries.containsKey(name))
                    throw new IOException("Duplicate/excess ZIP entries");
                int limit = name.equals("config.json")
                        ? 1024 * 1024
                        : name.equals("signature.bin") ? 32 : MAX_DEX_ENTRY_BYTES;
                byte[] bytes = readBounded(zip, (int) Math.min(limit, MAX_BUNDLE_BYTES - total));
                total += bytes.length;
                entries.put(name, bytes);
                zip.closeEntry();
            }
        }
        byte[] config = entries.remove("config.json");
        if (config == null) throw new IOException("Missing config.json");
        JSONObject json = new JSONObject(new String(config, StandardCharsets.UTF_8));
        BundleMeta meta = BundleMeta.fromJson(json);
        byte[] signature = entries.remove("signature.bin");
        if (meta.signed) {
            byte[] salt = Base64.getDecoder().decode(meta.signerSalt);
            if (salt.length < BundleSigner.MIN_SALT_BYTES
                    || salt.length > BundleSigner.MAX_SALT_BYTES
                    || !BundleSigner.signerId(salt).equals(meta.signerId))
                throw new IOException("Invalid signer identity");
            byte[] key = trust.keyFor(meta);
            if (key == null) throw new IOException("Untrusted signer");
            try {
                if (!BundleSigner.verifyHmac(key, config, signature)) throw new IOException("Invalid bundle signature");
            } finally {
                Arrays.fill(key, (byte) 0);
            }
        } else if (signature != null || !trust.allowUnsigned()) throw new IOException("Unsigned bundle rejected");
        List<byte[]> dexes = new ArrayList<>();
        for (BundleMeta.DexDescriptor descriptor : meta.dexFiles) {
            byte[] dex = entries.remove(descriptor.file);
            if (dex == null
                    || dex.length != descriptor.size
                    || !BundleSigner.sha256Hex(dex).equals(descriptor.sha256))
                throw new IOException("DEX integrity failure: " + descriptor.file);
            validateDex(dex);
            dexes.add(dex);
        }
        List<NativeLibraryFile> libraries = nativeLibraries(json, entries);
        if (!entries.isEmpty()) throw new IOException("Unlisted bundle entries");
        return new Bundle(meta, dexes, libraries);
    }

    private static List<NativeLibraryFile> nativeLibraries(JSONObject config, Map<String, byte[]> entries)
            throws Exception {
        if (!config.has("nativeFiles")) {
            if (config.has("nativeInitSha256")) throw new IOException("Native manifest without libraries");
            return List.of();
        }
        JSONArray files = config.getJSONArray("nativeFiles");
        if (files.length() < 1 || files.length() > NativeLibraryFile.MAX_COUNT)
            throw new IOException("Native library count");
        byte[] manifest = entries.remove("META-INF/xposed/native_init.list");
        if (manifest == null
                || manifest.length > 4096
                || !BundleSigner.sha256Hex(manifest).equals(config.getString("nativeInitSha256")))
            throw new IOException("Native entry manifest integrity failure");
        Set<String> names = new HashSet<>();
        for (String line : new String(manifest, StandardCharsets.US_ASCII).split("\\n")) {
            if (!line.matches(NativeLibraryFile.NAME_PATTERN) || !names.add(line))
                throw new IOException("Invalid or duplicate native entry");
        }
        if (names.isEmpty()) throw new IOException("Empty native entry manifest");
        Set<String> found = new HashSet<>();
        List<NativeLibraryFile> result = new ArrayList<>();
        for (int i = 0; i < files.length(); i++) {
            JSONObject item = files.getJSONObject(i);
            String path = item.getString("file");
            if (!path.matches(NATIVE_LIBRARY_PATH)) throw new IOException("Invalid native library path");
            byte[] bytes = entries.remove(path);
            String digest = item.getString("sha256");
            if (bytes == null
                    || bytes.length != item.getLong("size")
                    || !BundleSigner.sha256Hex(bytes).equals(digest))
                throw new IOException("Native library integrity failure: " + path);
            String[] parts = path.split("/");
            NativeLibraryFile.validateElf(bytes, parts[1], path);
            if (names.contains(parts[2])) found.add(parts[2]);
            result.add(new NativeLibraryFile(parts[1], parts[2], digest, names.contains(parts[2]), bytes));
        }
        if (!found.equals(names)) throw new IOException("Native entry library is absent");
        return result;
    }

    static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer, 0, Math.min(buffer.length, limit - out.size() + 1))) != -1) {
            if (count > limit - out.size()) throw new IOException("Size limit exceeded");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private static void validateDex(byte[] dex) throws IOException {
        if (dex.length < 112 || dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n' || dex[7] != 0)
            throw new IOException("Invalid DEX header");
        ByteBuffer data = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
        if (data.getInt(32) != dex.length || data.getInt(36) != 112 || data.getInt(40) != 0x12345678)
            throw new IOException("Invalid DEX layout");
        // Reject SDK/API definitions before loading; these types must belong to the parent loader.
        int strings = data.getInt(56), offsets = data.getInt(60);
        int types = data.getInt(64), typeOffset = data.getInt(68);
        int classes = data.getInt(96), classOffset = data.getInt(100);
        if (!range(dex.length, offsets, strings, 4)
                || !range(dex.length, typeOffset, types, 4)
                || !range(dex.length, classOffset, classes, 32)) throw new IOException("Invalid DEX tables");
        for (int i = 0; i < classes; i++) {
            int type = data.getInt(classOffset + i * 32);
            if (type < 0 || type >= types) throw new IOException("Invalid DEX type");
            int string = data.getInt(typeOffset + type * 4);
            if (string < 0 || string >= strings) throw new IOException("Invalid DEX descriptor");
            int position = data.getInt(offsets + string * 4);
            if (position < 0 || position >= dex.length) throw new IOException("Invalid DEX string");
            int n = 0;
            while (true) {
                if (position >= dex.length || ++n > 5) throw new IOException("Invalid DEX string length");
                if ((dex[position++] & 0x80) == 0) break;
            }
            int end = position;
            while (end < dex.length && dex[end] != 0 && end - position < 4096) end++;
            if (end >= dex.length || dex[end] != 0) throw new IOException("Invalid DEX string terminator");
            String descriptor = new String(dex, position, end - position, StandardCharsets.UTF_8);
            if (descriptor.startsWith("Lio/github/xiaotong6666/meowscope/scriptapi/")
                    || descriptor.startsWith("Lio/github/libxposed/"))
                throw new IOException("Script defines shared API: " + descriptor);
        }
    }

    private static boolean range(int length, int offset, int count, int width) {
        return offset >= 0 && count >= 0 && (long) offset + (long) count * width <= length;
    }

    private static final class LimitedInputStream extends FilterInputStream {
        private long remaining;

        LimitedInputStream(InputStream in, long limit) {
            super(in);
            remaining = limit;
        }

        public int read() throws IOException {
            int b = super.read();
            if (b >= 0 && --remaining < 0) throw new IOException("Archive size limit exceeded");
            return b;
        }

        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, (int) Math.min(len, remaining + 1));
            if (n > 0 && (remaining -= n) < 0) throw new IOException("Archive size limit exceeded");
            return n;
        }
    }
}
