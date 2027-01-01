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

import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.Test;

public class DexsBundleReaderTest {
    private Map<String, byte[]> fixture() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip =
                new ZipInputStream(Files.newInputStream(Path.of(System.getProperty("runtime.fixture"))))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) entries.put(entry.getName(), zip.readAllBytes());
        }
        return entries;
    }

    private byte[] archive(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private DexsBundleReader.Bundle read(Map<String, byte[]> entries, DexsBundleReader.Trust trust) throws Exception {
        return new DexsBundleReader().read(new ByteArrayInputStream(archive(entries)), trust);
    }

    private void reject(Map<String, byte[]> entries) throws Exception {
        assertThrows(Exception.class, () -> read(entries, DexsBundleReader.LOCAL_FIXTURE));
    }

    @Test
    public void dexlabFixtureInteroperatesAndBuffersAreReadOnly() throws Exception {
        var result = read(fixture(), DexsBundleReader.LOCAL_FIXTURE);
        assertEquals("payload.HelloScript", result.meta().entryPoint);
        assertTrue(result.buffers()[0].isReadOnly());
        assertEquals(1, result.meta().dexCount);
        assertTrue(result.nativeLibraries().isEmpty());
    }

    private Map<String, byte[]> nativeFixture() throws Exception {
        var entries = fixture();
        byte[] elf = new byte[64];
        var header = java.nio.ByteBuffer.wrap(elf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        header.putInt(0, 0x464c457f).put(4, (byte) 2).put(5, (byte) 1);
        header.putShort(16, (short) 3).putShort(18, (short) 183);
        entries.put("lib/arm64-v8a/libprobe.so", elf);
        entries.put("META-INF/xposed/native_init.list", "libprobe.so\n".getBytes(StandardCharsets.US_ASCII));
        nativeMetadata(entries);
        return entries;
    }

    private void nativeMetadata(Map<String, byte[]> entries) throws Exception {
        var meta = new JSONObject(new String(entries.get("config.json"), StandardCharsets.UTF_8));
        var files = new JSONArray();
        for (var item : entries.entrySet()) {
            String name = item.getKey();
            byte[] bytes = item.getValue();
            if (name.startsWith("lib/"))
                files.put(new JSONObject()
                        .put("file", name)
                        .put("size", bytes.length)
                        .put("sha256", BundleSigner.sha256Hex(bytes)));
        }
        meta.put("nativeFiles", files)
                .put("nativeInitSha256", BundleSigner.sha256Hex(entries.get("META-INF/xposed/native_init.list")));
        entries.put("config.json", meta.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void nativeAttachmentsAreVerifiedAndImmutable() throws Exception {
        var result = read(nativeFixture(), DexsBundleReader.LOCAL_FIXTURE);
        assertEquals(1, result.nativeLibraries().size());
        var library = result.nativeLibraries().get(0);
        assertEquals("arm64-v8a", library.abi);
        assertEquals("libprobe.so", library.name);
        assertTrue(library.entry);
        library.bytes()[0] = 0;
        assertEquals(0x7f, library.bytes()[0]);
        assertThrows(
                UnsupportedOperationException.class,
                () -> result.nativeLibraries().clear());
    }

    @Test
    public void nativeBytesAndEntryManifestAreBoundToConfig() throws Exception {
        var entries = nativeFixture();
        entries.get("lib/arm64-v8a/libprobe.so")[63] ^= 1;
        reject(entries);
        entries = nativeFixture();
        entries.put("META-INF/xposed/native_init.list", "libother.so\n".getBytes(StandardCharsets.US_ASCII));
        reject(entries);
    }

    @Test
    public void nativeElfMustMatchDeclaredAbiEvenWithValidDigest() throws Exception {
        for (int field : new int[] {0, 4, 5, 16, 18}) {
            var entries = nativeFixture();
            entries.get("lib/arm64-v8a/libprobe.so")[field] = 0;
            nativeMetadata(entries);
            reject(entries);
        }
        var entries = nativeFixture();
        entries.put("lib/arm64-v8a/libprobe.so", new byte[10]);
        nativeMetadata(entries);
        reject(entries);
    }

    @Test
    public void nativeManifestRejectsMissingDuplicateAndTraversalEntries() throws Exception {
        for (String text : new String[] {"", "libabsent.so\n", "libprobe.so\nlibprobe.so\n", "../libprobe.so\n"}) {
            var entries = nativeFixture();
            entries.put("META-INF/xposed/native_init.list", text.getBytes(StandardCharsets.US_ASCII));
            nativeMetadata(entries);
            reject(entries);
        }
    }

    @Test
    public void nativeFilesCannotBeUnlistedOrRepeated() throws Exception {
        var entries = nativeFixture();
        entries.put("lib/arm64-v8a/libextra.so", entries.get("lib/arm64-v8a/libprobe.so"));
        reject(entries);
        entries = nativeFixture();
        var meta = new JSONObject(new String(entries.get("config.json"), StandardCharsets.UTF_8));
        meta.getJSONArray("nativeFiles").put(meta.getJSONArray("nativeFiles").getJSONObject(0));
        entries.put("config.json", meta.toString().getBytes(StandardCharsets.UTF_8));
        reject(entries);
        entries = nativeFixture();
        meta = new JSONObject(new String(entries.get("config.json"), StandardCharsets.UTF_8));
        meta.remove("nativeFiles");
        meta.remove("nativeInitSha256");
        entries.put("config.json", meta.toString().getBytes(StandardCharsets.UTF_8));
        reject(entries);
    }

    @Test
    public void rejectsTamperedPayload() throws Exception {
        var entries = fixture();
        entries.get("classes.dex")[100] ^= 1;
        reject(entries);
    }

    @Test
    public void rejectsMissingAndUnlistedDex() throws Exception {
        var entries = fixture();
        entries.remove("classes.dex");
        reject(entries);
        entries = fixture();
        entries.put("classes2.dex", entries.get("classes.dex"));
        reject(entries);
    }

    @Test
    public void rejectsTraversalAndUnknownEntries() throws Exception {
        var entries = fixture();
        entries.put("../escape", new byte[] {1});
        reject(entries);
        entries = fixture();
        entries.put("extra.txt", new byte[] {1});
        reject(entries);
    }

    @Test
    public void unsignedNeedsExplicitTrust() throws Exception {
        var trust = new DexsBundleReader.Trust() {
            public boolean allowUnsigned() {
                return false;
            }

            public byte[] keyFor(BundleMeta meta) {
                return null;
            }
        };
        assertThrows(IOException.class, () -> read(fixture(), trust));
    }

    @Test
    public void rejectsOversizedConfigAndUnexpectedSignature() throws Exception {
        var entries = fixture();
        entries.put("config.json", new byte[1024 * 1024 + 1]);
        reject(entries);
        entries = fixture();
        entries.put("signature.bin", new byte[32]);
        reject(entries);
    }

    @Test
    public void rejectsUnsupportedFormat() throws Exception {
        var entries = fixture();
        var meta = new JSONObject(new String(entries.get("config.json"), StandardCharsets.UTF_8));
        meta.put("version", 3);
        entries.put("config.json", meta.toString().getBytes(StandardCharsets.UTF_8));
        reject(entries);
    }

    @Test
    public void signedBundleRequiresTrustedKeyAndValidSignature() throws Exception {
        var entries = fixture();
        byte[] salt = new byte[16];
        Arrays.fill(salt, (byte) 7);
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 9);
        var signer = new JSONObject()
                .put("id", BundleSigner.signerId(salt))
                .put("salt", Base64.getEncoder().encodeToString(salt))
                .put("kdf", "PBKDF2-HMAC-SHA256")
                .put("iterations", 100000);
        var meta = new JSONObject(new String(entries.get("config.json"), StandardCharsets.UTF_8)).put("signer", signer);
        byte[] config = meta.toString().getBytes(StandardCharsets.UTF_8);
        entries.put("config.json", config);
        entries.put("signature.bin", BundleSigner.hmacSha256(key, config));
        var trust = new DexsBundleReader.Trust() {
            public boolean allowUnsigned() {
                return false;
            }

            public byte[] keyFor(BundleMeta m) {
                return key.clone();
            }
        };
        assertTrue(read(entries, trust).meta().signed);
        assertThrows(IOException.class, () -> read(entries, DexsBundleReader.LOCAL_FIXTURE));
        entries.get("signature.bin")[0] ^= 1;
        assertThrows(IOException.class, () -> read(entries, trust));
    }

    @Test
    public void rejectsSharedApiDefinitionsBeforeLoading() throws Exception {
        var entries = fixture();
        byte[] name = "Lio/github/xiaotong6666/meowscope/scriptapi/Forged;".getBytes(StandardCharsets.UTF_8);
        byte[] dex = new byte[112 + 4 + 4 + 32 + 1 + name.length + 1];
        var data = java.nio.ByteBuffer.wrap(dex).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        data.put(new byte[] {'d', 'e', 'x', '\n', '0', '3', '5', 0});
        data.putInt(32, dex.length).putInt(36, 112).putInt(40, 0x12345678);
        data.putInt(56, 1).putInt(60, 112).putInt(64, 1).putInt(68, 116);
        data.putInt(96, 1).putInt(100, 120).putInt(112, 152).putInt(116, 0).putInt(120, 0);
        dex[152] = (byte) name.length;
        System.arraycopy(name, 0, dex, 153, name.length);
        entries.put("classes.dex", dex);
        var meta = new JSONObject(new String(entries.get("config.json"), StandardCharsets.UTF_8));
        meta.getJSONArray("files").getJSONObject(0).put("size", dex.length).put("sha256", BundleSigner.sha256Hex(dex));
        entries.put("config.json", meta.toString().getBytes(StandardCharsets.UTF_8));
        var error = assertThrows(IOException.class, () -> read(entries, DexsBundleReader.LOCAL_FIXTURE));
        assertTrue(error.getMessage().contains("shared API"));
    }

    @Test
    public void rejectsDuplicateZipEntryNames() throws Exception {
        var entries = fixture();
        entries.put("config.jsox", entries.get("config.json"));
        byte[] zip = archive(entries);
        byte[] needle = "config.jsox".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i <= zip.length - needle.length; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++)
                if (zip[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            if (match) zip[i + needle.length - 1] = 'n';
        }
        assertThrows(
                IOException.class,
                () -> new DexsBundleReader().read(new ByteArrayInputStream(zip), DexsBundleReader.LOCAL_FIXTURE));
    }

    @Test
    public void reusedKeyDerivationMatchesEstablishedProvider() throws Exception {
        byte[] salt = new byte[16];
        char[] password = "fixture-only".toCharArray();
        var spec = new javax.crypto.spec.PBEKeySpec(password, salt, 100000, 256);
        byte[] expected = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .getEncoded();
        assertArrayEquals(expected, BundleSigner.deriveKey(password, salt, 100000));
    }
}
