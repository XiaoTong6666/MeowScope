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

package io.github.xiaotong6666.meowscope.module;

import android.system.Os;
import android.system.OsConstants;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.bundle.DexTypeAliases;
import io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile;
import io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost;
import io.github.xiaotong6666.meowscope.runtime.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;

/** Verified .so files in the target's own code cache; ART owns System.loadLibrary/JNI_OnLoad. */
final class LspPayloadLoader implements ScriptSession.EntryFactory {
    // LSP Native API has no unregister-loader-callback operation. Retain its module code/loader
    // for process life, including failed initializations that may already have published hooks.
    private static final Map<String, ClassLoader> owners = new HashMap<>();
    private final File directory;
    private final String moduleNativeDirectory;

    LspPayloadLoader(String dataDirectory, String moduleNativeDirectory) {
        directory = new File(dataDirectory, "code_cache/meowscope-native");
        this.moduleNativeDirectory = moduleNativeDirectory;
    }

    @Override
    public ScriptSession.LoadedEntry load(String entry, ByteBuffer[] dexes) throws Exception {
        ClassLoader loader = new ScriptClassLoaderFactory().create(DexTypeAliases.apply(dexes, LspApiNames.current()));
        return new ScriptSession.LoadedEntry(new ScriptEntryLoader().load(loader, entry), loader);
    }

    @Override
    public ScriptSession.LoadedEntry load(String entry, ByteBuffer[] dexes, List<NativeLibraryFile> libraries)
            throws Exception {
        if (libraries.isEmpty()) return load(entry, dexes);
        LspNativeHost.initialize(moduleNativeDirectory);
        if (android.os.Build.VERSION.SDK_INT < 29 || LspNativeHost.apiVersion() < 2)
            throw new UnsupportedOperationException("Native payloads require Android 10+ and LSP Native API");
        String abi = android.os.Build.SUPPORTED_ABIS.length == 0 ? "" : android.os.Build.SUPPORTED_ABIS[0];
        List<NativeLibraryFile> selected = new ArrayList<>();
        Set<String> required = new HashSet<>(), provided = new HashSet<>();
        for (NativeLibraryFile library : libraries) {
            if (library.entry) required.add(library.name);
            if (abi.equals(library.abi)) {
                selected.add(library);
                if (library.entry) provided.add(library.name);
            }
        }
        if (selected.isEmpty() || !required.equals(provided))
            throw new UnsupportedOperationException("Native payload has no complete entry set for " + abi);
        selected.sort(Comparator.comparing(l -> l.name));
        StringBuilder receipt = new StringBuilder();
        for (NativeLibraryFile library : selected)
            receipt.append(library.name).append(':').append(library.sha256).append('\n');
        String digest = BundleSigner.sha256Hex(receipt.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        File cache = new File(directory, digest).getCanonicalFile();
        ClassLoader loader;
        synchronized (owners) {
            if (owners.size() + selected.size() > 32)
                throw new IllegalStateException("Native module quota: restart target");
            for (NativeLibraryFile library : selected)
                if (owners.containsKey(library.name))
                    throw new IllegalStateException("NATIVE_RESTART_REQUIRED: " + library.name);
            Files.createDirectories(cache.toPath());
            Os.chmod(directory.getPath(), 0700);
            Os.chmod(cache.getPath(), 0700);
            for (NativeLibraryFile library : selected) materialize(new File(cache, library.name), library);
            loader = new ScriptClassLoaderFactory()
                    .create(DexTypeAliases.apply(dexes, LspApiNames.current()), cache.getPath());
            // Reserve/pin BEFORE initializing user classes: static blocks may load native code.
            for (NativeLibraryFile library : selected) owners.put(library.name, loader);
            for (NativeLibraryFile library : selected)
                if (library.entry) LspNativeHost.register(new File(cache, library.name).getPath(), loader);
        }
        return new ScriptSession.LoadedEntry(new ScriptEntryLoader().load(loader, entry), loader);
    }

    private static void materialize(File file, NativeLibraryFile library) throws Exception {
        File temporary = new File(file.getParentFile(), file.getName() + "." + UUID.randomUUID() + ".tmp");
        try {
            // Read-only before the first byte is written; the already-open owned FD can write it.
            var fd = Os.open(
                    temporary.getPath(),
                    OsConstants.O_WRONLY
                            | OsConstants.O_CREAT
                            | OsConstants.O_EXCL
                            | OsConstants.O_NOFOLLOW
                            | OsConstants.O_CLOEXEC,
                    0444);
            try (FileOutputStream out = new FileOutputStream(fd)) {
                out.write(library.bytes());
                out.getFD().sync();
            } finally {
                // Android's FileOutputStream(FileDescriptor) does not own the supplied FD.
                Os.close(fd);
            }
            verify(temporary, library);
            // Same-directory rename publishes a complete immutable file atomically across
            // target processes. A concurrent publisher has the same verified bytes/digest.
            Os.rename(temporary.getPath(), file.getPath());
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
        verify(file, library);
    }

    private static void verify(File file, NativeLibraryFile library) throws Exception {
        if (Files.isSymbolicLink(file.toPath())
                || !Files.isRegularFile(file.toPath())
                || file.length() != library.bytes().length
                || !BundleSigner.sha256Hex(Files.readAllBytes(file.toPath())).equals(library.sha256))
            throw new IOException("Native library cache integrity failure: " + library.name);
    }
}
