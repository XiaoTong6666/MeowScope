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

package io.github.xiaotong6666.meowscope.compiler;

import static io.github.xiaotong6666.meowscope.bundle.BuildMessages.message;

import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/** Android Clang/LLD compilation. User code is compiled and inspected, never loaded here. */
public final class NativeCompiler {
    public static String libraryName(String entry) throws Exception {
        return "libmeowscope_" + BundleSigner.sha256Hex(entry.getBytes(StandardCharsets.UTF_8)) + ".so";
    }

    public static String template(ScriptCompiler.Language language) {
        return "#include <lsp_native_api.h>\n#include <android/log.h>\n\n"
                + "// Put native callbacks and probe state in this file.\n"
                + (language == ScriptCompiler.Language.CPP ? "extern \"C\" " : "")
                + "__attribute__((visibility(\"default\")))\n"
                + "NativeOnModuleLoaded native_init(const NativeAPIEntries *api) {\n"
                + "    if (!api || api->version != 2) return 0;\n"
                + "    __android_log_print(ANDROID_LOG_INFO, \"MeowScopeProbe\",\n"
                + "                        \"Native probe ready, LSP API %u\", api->version);\n"
                + "    // api->hook_func and api->unhook_func are supplied by LSP.\n"
                + "    // Return a library-load callback if your probe needs one.\n"
                + "    return 0;\n}\n";
    }

    public ScriptCompiler.Result compile(
            ScriptCompiler.Language language,
            String entry,
            String source,
            File toolchain,
            File executables,
            String abi,
            int parentPid,
            File androidJar,
            File apiJar,
            File lambdaJar,
            File workspace)
            throws Exception {
        if (!language.nativeCode()) throw new IllegalArgumentException("Expected C/C++ source");
        ScriptCompiler.validateInput(entry, source);
        String libraryName = libraryName(entry);
        String triple = switch (abi) {
            case "arm64-v8a" -> "aarch64-linux-android";
            case "armeabi-v7a" -> "arm-linux-androideabi";
            case "x86_64" -> "x86_64-linux-android";
            case "x86" -> "i686-linux-android";
            default -> throw new IOException(message("native_abi"));
        };
        String compilerTriple = abi.equals("armeabi-v7a") ? "armv7a-linux-androideabi" : triple;
        File root = workspace.getCanonicalFile();
        Files.createDirectories(root.toPath());
        File input = new File(root, "module." + language.extension);
        File object = new File(root, "module.o"), output = new File(root, "module.so");
        Files.write(input.toPath(), source.getBytes(StandardCharsets.UTF_8));
        List<ScriptCompiler.Problem> problems = new ArrayList<>();
        String sysroot = new File(toolchain, "sysroot").getAbsolutePath();
        List<String> compile = new ArrayList<>(List.of(
                executable(executables, "clang"),
                "--target=" + compilerTriple + "29",
                "--sysroot=" + sysroot,
                "-resource-dir=" + new File(toolchain, "clang").getAbsolutePath(),
                "-fintegrated-cc1",
                "-fintegrated-as",
                "-fno-crash-diagnostics",
                "-fPIC",
                "-fvisibility=hidden",
                "-fstack-protector-strong",
                "-O1",
                "-fno-color-diagnostics",
                "-fno-caret-diagnostics",
                "-ferror-limit=30",
                language == ScriptCompiler.Language.C ? "-std=c17" : "-std=c++17",
                "-I" + new File(toolchain, "include").getAbsolutePath()));
        if (language == ScriptCompiler.Language.CPP)
            compile.addAll(List.of("-nostdinc++", "-isystem", sysroot + "/usr/include/c++/v1"));
        compile.addAll(List.of("-c", input.getAbsolutePath(), "-o", object.getAbsolutePath()));
        if (!run(compile, executables, parentPid, root, "NATIVE", input, problems))
            return new ScriptCompiler.Result(null, problems, false);
        String libraries = sysroot + "/usr/lib/" + triple;
        String platform = libraries + "/29";
        List<String> link = new ArrayList<>(List.of(
                executable(executables, "lld"),
                "-flavor",
                "gnu",
                "--shared",
                "--no-undefined",
                "--build-id=sha1",
                "--eh-frame-hdr",
                "--exclude-libs=ALL",
                "-z",
                "max-page-size=16384",
                "-z",
                "relro",
                "-z",
                "now",
                "-z",
                "nodelete",
                "-rpath",
                "$ORIGIN",
                "-soname",
                libraryName,
                "-o",
                output.getAbsolutePath(),
                platform + "/crtbegin_so.o",
                object.getAbsolutePath()));
        if (language == ScriptCompiler.Language.CPP)
            link.addAll(List.of(
                    "--start-group",
                    libraries + "/libc++_static.a",
                    libraries + "/libc++abi.a",
                    libraries + "/libunwind.a",
                    "--end-group"));
        link.addAll(List.of(
                new File(toolchain, "builtins/" + abi + ".a").getAbsolutePath(),
                "-L" + platform,
                "-lc",
                "-lm",
                "-ldl",
                "-llog",
                "-landroid",
                "-lz",
                platform + "/crtend_so.o"));
        if (!run(link, executables, parentPid, root, "LINK", input, problems))
            return new ScriptCompiler.Result(null, problems, false);
        if (output.length() > ScriptCompiler.MAX_OUTPUT_BYTES) throw new IOException(message("native_limit"));
        byte[] bytes = Files.readAllBytes(output.toPath());
        NativeLibraryFile library = NativeLibraryFile.read(libraryName, true, bytes);
        if (!abi.equals(library.abi)) throw new IOException(message("abi_mismatch"));
        if (!exportsNativeEntry(bytes)) {
            problems.add(new ScriptCompiler.Problem("NATIVE", "ERROR", -1, -1, message("native_export")));
            return new ScriptCompiler.Result(null, problems, false);
        }
        int separator = entry.lastIndexOf('.');
        String bootstrap = "package " + entry.substring(0, separator) + "; public final class "
                + entry.substring(separator + 1)
                + " implements io.github.xiaotong6666.meowscope.scriptapi.DynamicScript {"
                + " static { System.loadLibrary(\"" + libraryName.substring(3, libraryName.length() - 3) + "\"); }"
                + " public void onStart(io.github.xiaotong6666.meowscope.scriptapi.ScriptContext context) {"
                + " context.log(\"Native module loaded\"); } }";
        ScriptCompiler.Result dex = new ScriptCompiler()
                .compile(entry, bootstrap, androidJar, apiJar, lambdaJar, new File(root, "bootstrap"), () -> false);
        problems.addAll(dex.problems);
        if (!dex.success()) return new ScriptCompiler.Result(null, problems, dex.canceled);
        File artifact = new File(root, "script.dexs");
        Files.move(dex.artifact.toPath(), artifact.toPath());
        return new ScriptCompiler.Result(artifact, output, problems, false);
    }

    private static String executable(File directory, String name) throws IOException {
        File file = new File(directory, "libmeowscope_" + name + ".so");
        if (!file.isFile() || !file.canExecute()) throw new IOException(message("native_tool", name));
        return file.getAbsolutePath();
    }

    private static boolean run(
            List<String> arguments,
            File executables,
            int parentPid,
            File workspace,
            String stage,
            File input,
            List<ScriptCompiler.Problem> problems)
            throws Exception {
        List<String> command = new ArrayList<>();
        command.add(executable(executables, "compiler_process"));
        command.add(Integer.toString(parentPid));
        command.addAll(arguments);
        ProcessBuilder builder =
                new ProcessBuilder(command).directory(workspace).redirectErrorStream(true);
        builder.environment().put("TMPDIR", workspace.getAbsolutePath());
        builder.environment().put("LC_ALL", "C");
        Process process = builder.start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (InputStream stream = process.getInputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                if (count > 256 * 1024 - output.size()) {
                    process.destroyForcibly();
                    throw new IOException(message("native_diagnostics_limit"));
                }
                output.write(buffer, 0, count);
            }
            int result = process.waitFor();
            Pattern position = Pattern.compile(
                    Pattern.quote(input.getAbsolutePath()) + ":(\\d+):(\\d+): (?:fatal )?(error|warning|note): (.*)");
            for (String line : output.toString(StandardCharsets.UTF_8.name()).split("\\R")) {
                if (line.trim().isEmpty() || problems.size() >= ScriptCompiler.MAX_DIAGNOSTICS) continue;
                Matcher match = position.matcher(line);
                if (match.matches())
                    problems.add(new ScriptCompiler.Problem(
                            stage,
                            match.group(3).toUpperCase(Locale.ROOT),
                            Integer.parseInt(match.group(1)),
                            Integer.parseInt(match.group(2)),
                            match.group(4)));
                else problems.add(new ScriptCompiler.Problem(stage, result == 0 ? "INFO" : "ERROR", -1, -1, line));
            }
            if (result != 0 && output.size() == 0)
                problems.add(new ScriptCompiler.Problem(stage, "ERROR", -1, -1, message("native_exit", result)));
            return result == 0;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            process.waitFor();
        }
    }

    // Inspect dynsym rather than dlopen: loading a compiler output would execute user constructors.
    static boolean exportsNativeEntry(byte[] bytes) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        long offset = data.getLong(40);
        int size = Short.toUnsignedInt(data.getShort(58)), count = Short.toUnsignedInt(data.getShort(60));
        if (size < 64 || offset < 0 || offset > bytes.length - (long) size * count)
            throw new IOException(message("elf_sections"));
        for (int i = 0; i < count; i++) {
            int section = (int) (offset + (long) i * size);
            if (data.getInt(section + 4) != 11) continue;
            long symbols = data.getLong(section + 24), length = data.getLong(section + 32);
            int stringsIndex = data.getInt(section + 40);
            if (stringsIndex < 0 || stringsIndex >= count || data.getLong(section + 56) != 24)
                throw new IOException(message("elf_symbols"));
            int stringsSection = (int) (offset + (long) stringsIndex * size);
            long strings = data.getLong(stringsSection + 24), stringsSize = data.getLong(stringsSection + 32);
            if (symbols < 0
                    || length < 0
                    || symbols > bytes.length - length
                    || strings < 0
                    || stringsSize < 0
                    || strings > bytes.length - stringsSize) throw new IOException(message("elf_bounds"));
            byte[] expected = "native_init\0".getBytes(StandardCharsets.US_ASCII);
            for (long cursor = symbols; cursor + 24 <= symbols + length; cursor += 24) {
                int symbol = (int) cursor;
                long name = Integer.toUnsignedLong(data.getInt(symbol));
                int info = Byte.toUnsignedInt(data.get(symbol + 4)), visibility = data.get(symbol + 5) & 3;
                if (name > stringsSize - expected.length
                        || (info & 15) != 2
                        || (info >>> 4) == 0
                        || visibility != 0
                        || data.getShort(symbol + 6) == 0) continue;
                boolean matches = true;
                for (int j = 0; j < expected.length; j++)
                    if (bytes[(int) (strings + name + j)] != expected[j]) {
                        matches = false;
                        break;
                    }
                if (matches) return true;
            }
        }
        return false;
    }

    public static File unpack(File archive, File directory, String digest) throws IOException {
        File marker = new File(directory, ".complete");
        if (marker.isFile()
                && new String(Files.readAllBytes(marker.toPath()), StandardCharsets.US_ASCII).equals(digest))
            return directory;
        if (directory.exists()) {
            try (var files = Files.walk(directory.toPath())) {
                for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(file);
            }
        }
        Files.createDirectories(directory.toPath());
        long total = 0;
        int count = 0;
        try (ZipInputStream input = new ZipInputStream(new FileInputStream(archive))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                Path path = directory.toPath().resolve(entry.getName()).normalize();
                if (++count > 20000
                        || entry.isDirectory()
                        || !path.startsWith(directory.toPath())
                        || path.equals(directory.toPath())) throw new IOException(message("toolchain_archive"));
                Files.createDirectories(path.getParent());
                try (OutputStream output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    byte[] buffer = new byte[8192];
                    int length;
                    while ((length = input.read(buffer)) != -1) {
                        if ((total += length) > 256 * 1024 * 1024) throw new IOException(message("toolchain_limit"));
                        output.write(buffer, 0, length);
                    }
                }
            }
        }
        Files.write(marker.toPath(), digest.getBytes(StandardCharsets.US_ASCII));
        return directory;
    }
}
