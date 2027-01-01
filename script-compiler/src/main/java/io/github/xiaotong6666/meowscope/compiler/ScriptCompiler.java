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

import com.android.tools.r8.*;
import com.android.tools.r8.position.TextPosition;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import java.io.*;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.*;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.CompilationProgress;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.batch.Main;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.json.*;

/** Java/Kotlin -> D8 -> DEXLab v2. Compiled user classes are never loaded by the compiler. */
public final class ScriptCompiler {
    public enum Language {
        JAVA("Java", "java"),
        KOTLIN("Kotlin", "kt"),
        C("C", "c"),
        CPP("C++", "cpp");
        public final String label, extension;

        Language(String label, String extension) {
            this.label = label;
            this.extension = extension;
        }

        public boolean nativeCode() {
            return this == C || this == CPP;
        }
    }

    public static final int MAX_SOURCE_BYTES = 128 * 1024;
    public static final int MAX_OUTPUT_BYTES = 8 * 1024 * 1024;
    public static final int MAX_DIAGNOSTICS = 100;

    public static final class Problem {
        public final String stage, severity, message;
        public final int line, column;

        Problem(String stage, String severity, int line, int column, String message) {
            this.stage = stage;
            this.severity = severity;
            this.line = line;
            this.column = column;
            this.message = message.length() > 4096 ? message.substring(0, 4096) : message;
        }
    }

    public static final class Result {
        public final File artifact;
        public final File nativeLibrary;
        public final List<Problem> problems;
        public final boolean canceled;
        public final String buildFingerprint;

        Result(File artifact, List<Problem> problems, boolean canceled) {
            this(artifact, null, problems, canceled, "");
        }

        Result(File artifact, File nativeLibrary, List<Problem> problems, boolean canceled) {
            this(artifact, nativeLibrary, problems, canceled, "");
        }

        Result(File artifact, File nativeLibrary, List<Problem> problems, boolean canceled, String buildFingerprint) {
            this.artifact = artifact;
            this.nativeLibrary = nativeLibrary;
            this.problems = Collections.unmodifiableList(new ArrayList<>(problems));
            this.canceled = canceled;
            this.buildFingerprint = buildFingerprint == null ? "" : buildFingerprint;
        }

        public boolean success() {
            return artifact != null && !canceled;
        }

        public String serialize() throws JSONException {
            JSONArray items = new JSONArray();
            for (Problem p : problems)
                items.put(new JSONObject()
                        .put("stage", p.stage)
                        .put("severity", p.severity)
                        .put("line", p.line)
                        .put("column", p.column)
                        .put("message", p.message));
            JSONObject data = new JSONObject()
                    .put("success", success())
                    .put("native", nativeLibrary != null)
                    .put("canceled", canceled)
                    .put("buildFingerprint", buildFingerprint)
                    .put("problems", items);
            while (true) {
                String text = data.toString();
                if (text.length() <= 256 * 1024) return text;
                items.remove(items.length() - 1);
            }
        }

        public static Result deserialize(String text, File workspace) throws Exception {
            if (text == null || text.length() > 256 * 1024) throw new IOException(message("compiler_reply"));
            JSONObject data = new JSONObject(text);
            if (data.has("failure")) throw new IOException(data.getString("failure"));
            boolean success = data.getBoolean("success"), canceled = data.getBoolean("canceled");
            JSONArray items = data.getJSONArray("problems");
            if (items.length() > MAX_DIAGNOSTICS || (success && canceled))
                throw new IOException(message("compiler_reply"));
            List<Problem> problems = new ArrayList<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject p = items.getJSONObject(i);
                String stage = p.getString("stage"), severity = p.getString("severity");
                if (stage.length() > 32 || severity.length() > 32)
                    throw new IOException(message("compiler_diagnostic"));
                problems.add(
                        new Problem(stage, severity, p.getInt("line"), p.getInt("column"), p.getString("message")));
            }
            boolean nativeCode = data.optBoolean("native", false);
            if (nativeCode && !success) throw new IOException(message("native_reply"));
            String buildFingerprint = data.optString("buildFingerprint", "");
            if (!buildFingerprint.isEmpty() && !buildFingerprint.matches("[0-9a-f]{64}"))
                throw new IOException(message("compiler_reply"));
            return new Result(
                    success ? new File(workspace, "script.dexs") : null,
                    nativeCode ? new File(workspace, "module.so") : null,
                    problems,
                    canceled,
                    buildFingerprint);
        }

        public Result withBuildFingerprint(String fingerprint) {
            if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid build fingerprint");
            return new Result(artifact, nativeLibrary, problems, canceled, fingerprint);
        }
    }

    public static String revision(String entryClass, String source) {
        return revision(Language.JAVA, entryClass, source);
    }

    public static String revision(Language language, String entryClass, String source) {
        try {
            return BundleSigner.sha256Hex(
                    ((language == Language.JAVA ? "" : language.name() + "\u0000") + entryClass + "\u0000" + source)
                            .getBytes(StandardCharsets.UTF_8));
        } catch (Exception unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    public static void validateInput(String entry, String source) {
        if (entry == null
                || entry.length() > 200
                || !entry.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw new IllegalArgumentException(message("entry_name"));
        if (entry.startsWith("java.")
                || entry.startsWith("javax.")
                || entry.startsWith("android.")
                || entry.startsWith("kotlin.")
                || entry.startsWith("meowscope.compiler.validation.")
                || entry.startsWith("io.github.xiaotong6666.meowscope."))
            throw new IllegalArgumentException(message("reserved_package"));
        if (source == null
                || source.trim().isEmpty()
                || source.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES)
            throw new IllegalArgumentException(message("source_limit"));
    }

    public Result compile(
            String entry,
            String source,
            File androidJar,
            File apiJar,
            File lambdaJar,
            File workspace,
            BooleanSupplier canceled)
            throws Exception {
        return compile(Language.JAVA, entry, source, androidJar, apiJar, lambdaJar, null, null, workspace, canceled);
    }

    public Result compile(
            Language language,
            String entry,
            String source,
            File androidJar,
            File apiJar,
            File lambdaJar,
            File stdlibJar,
            ClassLoader kotlinLoader,
            File workspace,
            BooleanSupplier canceled)
            throws Exception {
        Objects.requireNonNull(language);
        if (language.nativeCode()) throw new IllegalArgumentException("C/C++ requires the native compiler");
        if (language == Language.KOTLIN && (stdlibJar == null || !stdlibJar.isFile() || kotlinLoader == null))
            throw new IOException(message("kotlin_dependencies"));
        validateInput(entry, source);
        if (!androidJar.isFile() || !apiJar.isFile() || !lambdaJar.isFile())
            throw new IOException(message("compiler_dependencies"));
        List<Problem> problems = Collections.synchronizedList(new ArrayList<>());
        if (canceled.getAsBoolean()) return new Result(null, problems, true);
        // ECJ canonicalizes file names; Android's /data/user/0 and /data/data aliases must match diagnostics.
        Path root = workspace.getCanonicalFile().toPath();
        Files.createDirectories(root);
        Path sources = Files.createDirectory(root.resolve("src"));
        Path classes = Files.createDirectory(root.resolve("classes"));
        Path dex = Files.createDirectory(root.resolve("dex"));
        Path input = sources.resolve(entry.replace('.', '/') + "." + language.extension);
        Files.createDirectories(input.getParent());
        Files.write(input, source.getBytes(StandardCharsets.UTF_8));
        Path contract = sources.resolve("meowscope/compiler/validation/EntryContract." + language.extension);
        Files.createDirectories(contract.getParent());
        String contractSource = language == Language.JAVA
                ? "package meowscope.compiler.validation; final class EntryContract { static "
                        + "io.github.xiaotong6666.meowscope.scriptapi.DynamicScript check() { return new " + entry
                        + "(); } }"
                : "package meowscope.compiler.validation\ninternal fun check(): "
                        + "io.github.xiaotong6666.meowscope.scriptapi.DynamicScript { val instance: " + entry + " = "
                        + entry + "(); return instance }\n";
        Files.write(contract, contractSource.getBytes(StandardCharsets.UTF_8));
        boolean success = language == Language.JAVA
                ? compileJava(source, input, contract, classes, androidJar, apiJar, lambdaJar, canceled, problems)
                : compileKotlin(input, contract, classes, root, androidJar, apiJar, stdlibJar, kotlinLoader, problems);
        if (canceled.getAsBoolean()) return new Result(null, problems, true);
        if (!success) return new Result(null, problems, false);
        // Kotlin aliases and callable objects can satisfy a source-level call without a loadable constructor.
        if (!hasEntryConstructor(classes, entry)) {
            add(problems, new Problem(language.name(), "ERROR", -1, -1, message("entry_contract")));
            return new Result(null, problems, false);
        }
        List<Path> program = programFiles(classes);
        DiagnosticsHandler diagnostics = new DiagnosticsHandler() {
            private void report(Diagnostic diagnostic, String severity) {
                int line = -1, column = -1;
                if (diagnostic.getPosition() instanceof TextPosition) {
                    TextPosition position = (TextPosition) diagnostic.getPosition();
                    line = position.getLine();
                    column = position.getColumn();
                }
                add(problems, new Problem("DEX", severity, line, column, diagnostic.getDiagnosticMessage()));
            }

            @Override
            public void error(Diagnostic diagnostic) {
                report(diagnostic, "ERROR");
            }

            @Override
            public void warning(Diagnostic diagnostic) {
                report(diagnostic, "WARNING");
            }

            @Override
            public void info(Diagnostic diagnostic) {
                report(diagnostic, "INFO");
            }
        };
        List<Path> classpath = new ArrayList<>(Arrays.asList(apiJar.toPath(), lambdaJar.toPath()));
        if (language == Language.KOTLIN) classpath.add(stdlibJar.toPath());
        try {
            D8.run(D8Command.builder(diagnostics)
                    .addProgramFiles(program)
                    .addLibraryFiles(androidJar.toPath())
                    .addClasspathFiles(classpath)
                    .setMinApiLevel(27)
                    .setMode(CompilationMode.RELEASE)
                    .setCancelCompilationChecker(canceled::getAsBoolean)
                    .setOutput(dex, OutputMode.DexIndexed)
                    .build());
        } catch (CompilationFailedException failure) {
            failure.printStackTrace();
            if (problems.stream().noneMatch(p -> p.severity.equals("ERROR")))
                add(problems, new Problem("DEX", "ERROR", -1, -1, message("dex_failed", failure.getMessage())));
            return new Result(null, problems, canceled.getAsBoolean());
        }
        if (canceled.getAsBoolean()) return new Result(null, problems, true);
        File bundle = root.resolve("script.dexs").toFile();
        pack(entry, dex, bundle);
        if (canceled.getAsBoolean()) {
            Files.deleteIfExists(bundle.toPath());
            return new Result(null, problems, true);
        }
        return new Result(bundle, problems, false);
    }

    private static boolean compileJava(
            String source,
            Path input,
            Path contract,
            Path classes,
            File androidJar,
            File apiJar,
            File lambdaJar,
            BooleanSupplier canceled,
            List<Problem> problems) {
        BoundedWriter output = new BoundedWriter();
        CompilationProgress progress = new CompilationProgress() {
            public void begin(int remainingWork) {}

            public void done() {}

            public boolean isCanceled() {
                return canceled.getAsBoolean();
            }

            public void setTaskName(String name) {}

            public void worked(int work, int remainingWork) {}
        };
        Map<String, String> options = new HashMap<>();
        // Android has no StringConcatFactory; emit equivalent StringBuilder bytecode at Java 17.
        options.put(CompilerOptions.OPTION_UseStringConcatFactory, CompilerOptions.DISABLED);
        Main compiler = new Main(new PrintWriter(output), new PrintWriter(output), false, options, progress) {
            // Android supplies a flat API jar, not a JDK module image. Never discover host JRT.
            @Override
            protected ArrayList<org.eclipse.jdt.internal.compiler.batch.FileSystem.Classpath> handleBootclasspath(
                    ArrayList<String> paths, String encoding) {
                return new ArrayList<>();
            }

            @Override
            public ICompilerRequestor getBatchRequestor() {
                ICompilerRequestor delegate = super.getBatchRequestor();
                return result -> {
                    CategorizedProblem[] errors = result.getAllProblems();
                    if (errors != null)
                        for (CategorizedProblem error : errors) {
                            boolean user = new String(error.getOriginatingFileName()).equals(input.toString());
                            int column = -1;
                            if (user && error.getSourceStart() >= 0 && error.getSourceStart() <= source.length()) {
                                int start = error.getSourceStart();
                                column = start - source.lastIndexOf('\n', start - 1);
                            }
                            add(
                                    problems,
                                    new Problem(
                                            "JAVA",
                                            error.isError() ? "ERROR" : "WARNING",
                                            user ? error.getSourceLineNumber() : -1,
                                            column,
                                            user ? error.getMessage() : message("entry_error", error.getMessage())));
                        }
                    delegate.acceptResult(result);
                };
            }
        };
        boolean success = compiler.compile(new String[] {
            "-source",
            "17",
            "-target",
            "17",
            "-proc:none",
            "-encoding",
            "UTF-8",
            "-classpath",
            androidJar.getAbsolutePath()
                    + File.pathSeparator
                    + apiJar.getAbsolutePath()
                    + File.pathSeparator
                    + lambdaJar.getAbsolutePath(),
            "-d",
            classes.toString(),
            input.toString(),
            contract.toString()
        });
        if (!success) {
            if (problems.isEmpty()) add(problems, new Problem("JAVA", "ERROR", -1, -1, output.toString()));
        }
        return success;
    }

    private static boolean compileKotlin(
            Path input,
            Path contract,
            Path classes,
            Path home,
            File androidJar,
            File apiJar,
            File stdlibJar,
            ClassLoader loader,
            List<Problem> problems)
            throws Exception {
        String[] arguments = {
            "-kotlin-home",
            home.toString(),
            "-Xallow-pre-17-runtime-jdk",
            "-no-jdk",
            "-no-stdlib",
            "-no-reflect",
            "-jvm-target",
            "17",
            "-Xstring-concat=inline",
            "-classpath",
            androidJar + File.pathSeparator + apiJar + File.pathSeparator + stdlibJar,
            "-d",
            classes.toString(),
            input.toString(),
            contract.toString()
        };
        List<String[]> diagnostics = new ArrayList<>();
        String status;
        try {
            status = (String) loader.loadClass("io.github.xiaotong6666.meowscope.compiler.KotlinCompilerBridge")
                    .getMethod("compile", String[].class, List.class)
                    .invoke(null, arguments, diagnostics);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error) throw (Error) cause;
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IllegalStateException("Kotlin compiler failed", cause);
        }
        for (String[] diagnostic : diagnostics) {
            boolean user = !diagnostic[1].isEmpty()
                    && new File(diagnostic[1]).getCanonicalFile().toPath().equals(input);
            boolean entryError = !diagnostic[1].isEmpty() && !user;
            add(
                    problems,
                    new Problem(
                            "KOTLIN",
                            diagnostic[0],
                            user ? Integer.parseInt(diagnostic[2]) : -1,
                            user ? Integer.parseInt(diagnostic[3]) : -1,
                            entryError ? message("entry_error", diagnostic[4]) : diagnostic[4]));
        }
        if (!"OK".equals(status) && problems.stream().noneMatch(p -> p.severity.equals("ERROR")))
            add(problems, new Problem("KOTLIN", "ERROR", -1, -1, message("kotlin_failed", status)));
        return "OK".equals(status);
    }

    private static synchronized void add(List<Problem> problems, Problem problem) {
        if (problems.size() < MAX_DIAGNOSTICS) problems.add(problem);
    }

    private static boolean hasEntryConstructor(Path classes, String entry) throws Exception {
        Path file = classes.resolve(entry.replace('.', '/') + ".class");
        if (!Files.isRegularFile(file)) return false;
        ClassFileReader type = ClassFileReader.read(file.toFile());
        int modifiers = type.getModifiers();
        if (!Modifier.isPublic(modifiers) || Modifier.isAbstract(modifiers)) return false;
        if (type.getMethods() != null)
            for (var method : type.getMethods())
                if (method.isConstructor()
                        && Modifier.isPublic(method.getModifiers())
                        && Arrays.equals(method.getMethodDescriptor(), new char[] {'(', ')', 'V'})) return true;
        return false;
    }

    private static List<Path> programFiles(Path classes) throws IOException {
        List<Path> program = new ArrayList<>();
        long total = 0;
        try (var paths = Files.walk(classes)) {
            for (Path file : (Iterable<Path>) paths.filter(p -> p.toString().endsWith(".class"))::iterator) {
                if (file.startsWith(classes.resolve("meowscope/compiler/validation"))) continue;
                total += Files.size(file);
                if (program.size() >= 1024 || total > MAX_OUTPUT_BYTES) throw new IOException(message("output_limit"));
                program.add(file);
            }
        }
        if (program.isEmpty()) throw new IOException(message("missing_classes"));
        return program;
    }

    private static void pack(String entry, Path dex, File bundle) throws Exception {
        List<Path> files;
        try (var paths = Files.list(dex)) {
            files = paths.filter(p -> p.getFileName().toString().endsWith(".dex"))
                    .sorted(Comparator.comparingInt(
                            p -> p.getFileName().toString().equals("classes.dex")
                                    ? 1
                                    : Integer.parseInt(p.getFileName()
                                            .toString()
                                            .replace("classes", "")
                                            .replace(".dex", ""))))
                    .collect(java.util.stream.Collectors.toList());
        }
        if (files.isEmpty() || files.size() > 64) throw new IOException(message("dex_count"));
        JSONArray descriptors = new JSONArray();
        int classes = 0;
        long size = 0;
        for (Path file : files) {
            long length = Files.size(file);
            size += length;
            if (length < 112 || size > MAX_OUTPUT_BYTES) throw new IOException(message("dex_limit"));
            byte[] data = Files.readAllBytes(file);
            classes += ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(96);
            descriptors.put(new JSONObject()
                    .put("file", file.getFileName().toString())
                    .put("size", length)
                    .put("sha256", BundleSigner.sha256Hex(data)));
        }
        JSONObject metadata = new JSONObject()
                .put("version", 2)
                .put("namePOC", entry)
                .put("authorPOC", "meowscope local")
                .put("entryFile", "classes.dex")
                .put("entryPoint", entry)
                .put("method", "onStart")
                .put("classes", classes)
                .put("dexCount", files.size())
                .put("files", descriptors);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(bundle))) {
            zip.putNextEntry(new ZipEntry("config.json"));
            zip.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (Path file : files) {
                zip.putNextEntry(new ZipEntry(file.getFileName().toString()));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
        if (bundle.length() > MAX_OUTPUT_BYTES) {
            Files.deleteIfExists(bundle.toPath());
            throw new IOException(message("artifact_limit"));
        }
    }

    private static final class BoundedWriter extends Writer {
        private final StringBuilder value = new StringBuilder();

        @Override
        public void write(char[] chars, int offset, int count) {
            value.append(chars, offset, Math.min(count, 16384 - value.length()));
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}

        @Override
        public String toString() {
            return value.toString();
        }
    }
}
