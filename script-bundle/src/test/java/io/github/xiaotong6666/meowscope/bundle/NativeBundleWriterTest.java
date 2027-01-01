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
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.junit.Test;

public class NativeBundleWriterTest {
    private byte[] source() throws Exception {
        return Files.readAllBytes(Path.of(System.getProperty("runtime.fixture")));
    }

    private byte[] elf(int machine, int length) {
        byte[] bytes = new byte[length];
        new Random(7).nextBytes(bytes);
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0, 0x464c457f).put(4, (byte) (length < 64 ? 1 : 2)).put(5, (byte) 1);
        header.putShort(16, (short) 3).putShort(18, (short) machine);
        return bytes;
    }

    private DexsBundleReader.Bundle read(byte[] bytes) throws Exception {
        return new DexsBundleReader().read(new ByteArrayInputStream(bytes), DexsBundleReader.LOCAL_FIXTURE);
    }

    @Test
    public void detectsAbiWithoutRetainingMutableInput() throws Exception {
        byte[] input = elf(183, 64);
        NativeLibraryFile arm = NativeLibraryFile.read("libprobe.so", true, input);
        input[0] = 0;
        assertEquals("arm64-v8a", arm.abi);
        assertEquals(0x7f, arm.bytes()[0]);
        assertEquals("x86_64", NativeLibraryFile.read("libprobe.so", true, elf(62, 64)).abi);
        assertEquals("armeabi-v7a", NativeLibraryFile.read("libprobe.so", true, elf(40, 52)).abi);
        assertEquals("x86", NativeLibraryFile.read("libprobe.so", true, elf(3, 52)).abi);
        assertThrows(IOException.class, () -> NativeLibraryFile.read("libprobe.so", true, elf(40, 64)));
        assertThrows(IOException.class, () -> NativeLibraryFile.read("../libprobe.so", true, elf(183, 64)));
        assertThrows(IOException.class, () -> NativeLibraryFile.read("libprobe.so", true, input));
    }

    @Test
    public void preservesDexAndPacksBothAbisWithDependency() throws Exception {
        byte[] source = source();
        var libraries = List.of(
                NativeLibraryFile.read("libprobe++.so", true, elf(183, 64)),
                NativeLibraryFile.read("libprobe++.so", true, elf(62, 64)),
                NativeLibraryFile.read("libc++_shared.so", false, elf(183, 64)));
        byte[] output = NativeBundleWriter.attach(source, libraries, 8 * 1024 * 1024);
        var result = read(output);
        assertEquals(read(source).meta().entryPoint, result.meta().entryPoint);
        assertEquals(read(source).buffers()[0], result.buffers()[0]);
        assertEquals(3, result.nativeLibraries().size());
        assertEquals(
                2, result.nativeLibraries().stream().filter(file -> file.entry).count());
        assertTrue(result.nativeLibraries().stream()
                .anyMatch(file -> file.name.equals("libc++_shared.so") && !file.entry));
        assertArrayEquals(output, NativeBundleWriter.attach(source, libraries, 8 * 1024 * 1024));
    }

    @Test
    public void refusesAbsentEntryDuplicateAndInconsistentAbiFlags() throws Exception {
        var arm = NativeLibraryFile.read("libprobe.so", true, elf(183, 64));
        assertThrows(
                IOException.class,
                () -> NativeBundleWriter.attach(
                        source(),
                        List.of(NativeLibraryFile.read("libprobe.so", false, elf(183, 64))),
                        8 * 1024 * 1024));
        assertThrows(IOException.class, () -> NativeBundleWriter.attach(source(), List.of(arm, arm), 8 * 1024 * 1024));
        assertThrows(
                IOException.class,
                () -> NativeBundleWriter.attach(
                        source(),
                        List.of(arm, NativeLibraryFile.read("libprobe.so", false, elf(62, 64))),
                        8 * 1024 * 1024));
    }

    @Test
    public void refusesRepackingAndOversizedOutput() throws Exception {
        var library = NativeLibraryFile.read("libprobe.so", true, elf(183, 4096));
        byte[] source = source();
        byte[] packed = NativeBundleWriter.attach(source, List.of(library), 8 * 1024 * 1024);
        assertThrows(IOException.class, () -> NativeBundleWriter.attach(packed, List.of(library), 8 * 1024 * 1024));
        assertThrows(IOException.class, () -> NativeBundleWriter.attach(source, List.of(library), source.length + 100));
    }
}
