package io.github.xiaotong6666.meowscope.compiler;

import com.android.tools.r8.*;
import com.android.tools.r8.position.TextPosition;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import java.io.*;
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
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.json.*;

/** ECJ -> D8 -> DEXLab v2. Compiled user classes are never loaded in the controller. */
public final class JavaScriptCompiler {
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
        public final List<Problem> problems;
        public final boolean canceled;

        Result(File artifact, List<Problem> problems, boolean canceled) {
            this.artifact = artifact;
            this.problems = Collections.unmodifiableList(new ArrayList<>(problems));
            this.canceled = canceled;
        }

        public boolean success() {
            return artifact != null && !canceled;
        }
    }

    public static String revision(String entryClass, String source) {
        try {
            return BundleSigner.sha256Hex((entryClass + "\u0000" + source).getBytes(StandardCharsets.UTF_8));
        } catch (Exception unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    public static void validateInput(String entry, String source) {
        if (entry == null
                || entry.length() > 200
                || !entry.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw new IllegalArgumentException("入口类须为完整 Java 类名，例如 scripts.MyScript");
        if (entry.startsWith("java.")
                || entry.startsWith("javax.")
                || entry.startsWith("android.")
                || entry.startsWith("meowscope.compiler.validation.")
                || entry.startsWith("io.github.xiaotong6666.meowscope."))
            throw new IllegalArgumentException("入口不能使用平台或工具保留的包名");
        if (source == null
                || source.trim().isEmpty()
                || source.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES)
            throw new IllegalArgumentException("源码须为 1～128 KiB");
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
        validateInput(entry, source);
        if (!androidJar.isFile() || !apiJar.isFile() || !lambdaJar.isFile()) throw new IOException("编译依赖未准备好");
        List<Problem> problems = Collections.synchronizedList(new ArrayList<>());
        if (canceled.getAsBoolean()) return new Result(null, problems, true);
        // ECJ canonicalizes file names; Android's /data/user/0 and /data/data aliases must match diagnostics.
        Path root = workspace.getCanonicalFile().toPath();
        Files.createDirectories(root);
        Path sources = Files.createDirectory(root.resolve("src"));
        Path classes = Files.createDirectory(root.resolve("classes"));
        Path dex = Files.createDirectory(root.resolve("dex"));
        Path input = sources.resolve(entry.replace('.', '/') + ".java");
        Files.createDirectories(input.getParent());
        Files.write(input, source.getBytes(StandardCharsets.UTF_8));
        Path contract = sources.resolve("meowscope/compiler/validation/EntryContract.java");
        Files.createDirectories(contract.getParent());
        Files.write(
                contract,
                ("package meowscope.compiler.validation; final class EntryContract { "
                                + "static io.github.xiaotong6666.meowscope.scriptapi.DynamicScript check() { return new "
                                + entry + "(); } }")
                        .getBytes(StandardCharsets.UTF_8));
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
                                            (user ? "" : "入口须公开、实现 DynamicScript 并具有公开无参构造：") + error.getMessage()));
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
        if (canceled.getAsBoolean()) return new Result(null, problems, true);
        if (!success) {
            if (problems.isEmpty()) add(problems, new Problem("JAVA", "ERROR", -1, -1, output.toString()));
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
        try {
            D8.run(D8Command.builder(diagnostics)
                    .addProgramFiles(program)
                    .addLibraryFiles(androidJar.toPath())
                    .addClasspathFiles(apiJar.toPath(), lambdaJar.toPath())
                    .setMinApiLevel(27)
                    .setMode(CompilationMode.RELEASE)
                    .setCancelCompilationChecker(canceled::getAsBoolean)
                    .setOutput(dex, OutputMode.DexIndexed)
                    .build());
        } catch (CompilationFailedException failure) {
            failure.printStackTrace();
            if (problems.stream().noneMatch(p -> p.severity.equals("ERROR")))
                add(problems, new Problem("DEX", "ERROR", -1, -1, "DEX 生成失败：" + failure.getMessage()));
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

    private static synchronized void add(List<Problem> problems, Problem problem) {
        if (problems.size() < MAX_DIAGNOSTICS) problems.add(problem);
    }

    private static List<Path> programFiles(Path classes) throws IOException {
        List<Path> program = new ArrayList<>();
        long total = 0;
        try (var paths = Files.walk(classes)) {
            for (Path file : (Iterable<Path>) paths.filter(p -> p.toString().endsWith(".class"))::iterator) {
                if (file.equals(classes.resolve("meowscope/compiler/validation/EntryContract.class"))) continue;
                total += Files.size(file);
                if (program.size() >= 1024 || total > MAX_OUTPUT_BYTES) throw new IOException("编译输出超过限制");
                program.add(file);
            }
        }
        if (program.isEmpty()) throw new IOException("没有生成脚本 class");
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
        if (files.isEmpty() || files.size() > 64) throw new IOException("无效的 DEX 数量");
        JSONArray descriptors = new JSONArray();
        int classes = 0;
        long size = 0;
        for (Path file : files) {
            long length = Files.size(file);
            size += length;
            if (length < 112 || size > MAX_OUTPUT_BYTES) throw new IOException("DEX 大小超过限制");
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
            throw new IOException("产物超过 8 MiB");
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
