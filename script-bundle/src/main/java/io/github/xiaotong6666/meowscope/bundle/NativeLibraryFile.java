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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Verified native attachment. This is artifact metadata, not a Hook API. */
public final class NativeLibraryFile {
    public static final int MAX_COUNT = 64;
    static final String NAME_PATTERN = "lib[A-Za-z0-9_+.-]{1,96}\\.so";
    public final String abi, name, sha256;
    public final boolean entry;
    private final byte[] bytes;

    NativeLibraryFile(String abi, String name, String sha256, boolean entry, byte[] bytes) {
        this.abi = abi;
        this.name = name;
        this.sha256 = sha256;
        this.entry = entry;
        this.bytes = bytes;
    }

    public static String path(String abi, String name) throws IOException {
        if (!("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi) || "x86_64".equals(abi) || "x86".equals(abi))
                || name == null
                || !name.matches(NAME_PATTERN))
            throw new IOException("Expected a supported Android ABI and libNAME.so");
        return "lib/" + abi + "/" + name;
    }

    public static NativeLibraryFile read(String name, boolean entry, byte[] input) throws Exception {
        byte[] bytes = input.clone();
        if (bytes.length < 20
                || ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0) != 0x464c457f)
            throw new IOException("Native library is not an ELF shared object");
        int machine = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(18);
        String abi = switch (machine) {
            case 183 -> "arm64-v8a";
            case 40 -> "armeabi-v7a";
            case 62 -> "x86_64";
            case 3 -> "x86";
            default -> "";
        };
        String path = path(abi, name);
        validateElf(bytes, abi, path);
        return new NativeLibraryFile(abi, name, BundleSigner.sha256Hex(bytes), entry, bytes);
    }

    static void validateElf(byte[] bytes, String abi, String path) throws IOException {
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int machine = switch (abi) {
            case "arm64-v8a" -> 183;
            case "armeabi-v7a" -> 40;
            case "x86_64" -> 62;
            case "x86" -> 3;
            default -> -1;
        };
        int elfClass = abi.equals("arm64-v8a") || abi.equals("x86_64") ? 2 : 1;
        int minimum = elfClass == 2 ? 64 : 52;
        if (machine < 0
                || bytes.length < minimum
                || header.getInt(0) != 0x464c457f
                || bytes[4] != elfClass
                || bytes[5] != 1
                || header.getShort(16) != 3
                || header.getShort(18) != machine) throw new IOException("Native ELF ABI mismatch: " + path);
    }

    public byte[] bytes() {
        return bytes.clone();
    }
}
