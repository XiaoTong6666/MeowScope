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

package io.github.xiaotong6666.meowscope.editor;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.compiler.NativeCompiler;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Exercises the real application UID, compiler process death and publication fences. */
public final class CompilerProcessHarness {
    private final Instrumentation instrumentation;
    private final Context context;
    private final CompilationManager compiler;
    private final ScriptLibrary library;
    private int checks;

    private CompilerProcessHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        compiler = CompilationManager.get(context);
        library = ScriptLibrary.get(context);
    }

    public static Bundle run(Instrumentation instrumentation, String phase) throws Exception {
        CompilerProcessHarness test = new CompilerProcessHarness(instrumentation);
        if (phase.equals("compiler-processes")) test.processes();
        else if (phase.equals("compiler-native")) test.nativeSources();
        else if (phase.equals("compiler-plugin-missing")) test.missingPlugin();
        else if (phase.equals("compiler-recovery-seed")) test.recoverySeed(false);
        else if (phase.equals("compiler-native-recovery-seed")) test.recoverySeed(true);
        else if (phase.equals("compiler-recovery-check") || phase.equals("compiler-native-recovery-check"))
            test.recoveryCheck();
        else throw new IllegalArgumentException(phase);
        Bundle result = new Bundle();
        result.putString("stream", "COMPILER PASS phase=" + phase + " checks=" + test.checks + "\n");
        return result;
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private void await(BooleanSupplier condition, long millis, String message) throws Exception {
        long until = SystemClock.elapsedRealtime() + millis;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < until) Thread.sleep(30);
        check(condition.getAsBoolean(), message);
    }

    private int compilerPid() {
        var processes = context.getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (processes != null)
            for (var process : processes)
                if (process.uid == Process.myUid()
                        && process.processName.equals(context.getPackageName() + ":compiler")) return process.pid;
        return 0;
    }

    private File scratch() {
        return new File(context.getCacheDir(), "compiler-jobs");
    }

    private boolean hasCompilerInput() {
        File[] jobs = scratch().listFiles();
        if (jobs != null) for (File job : jobs) if (new File(job, "src/scripts/Main.kt").isFile()) return true;
        return false;
    }

    private int started() throws Exception {
        await(() -> hasCompilerInput() && compilerPid() > 0, 45000, "Kotlin compiler did not start in its own process");
        int pid = compilerPid();
        check(pid > 0 && pid != Process.myPid(), "Compiler shares controller process");
        check(compiler.busy(), "Compilation completed before fault injection");
        return pid;
    }

    private void idle(String id) throws Exception {
        await(() -> !compiler.busy(), 210000, "Compiler slot did not recover: " + compiler.message(id));
        File[] jobs = scratch().listFiles();
        check(jobs == null || jobs.length == 0, "Compilation scratch retained after process exit");
    }

    private void compiled(ScriptLibrary.Document document) throws Exception {
        compiler.compile(document);
        idle(document.id);
        check(
                compiler.message(document.id).contains(context.getString(R.string.compile_success)),
                "Compilation did not complete: " + compiler.message(document.id));
        var current = library.load(document.id);
        check(current.compiled(), "Compilation failed: " + compiler.message(document.id) + " " + current.diagnostics);
        try (InputStream input = library.openCompiled(document.id)) {
            var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
            check(bundle.meta().entryPoint.equals(current.entry), "Wrong compiled entry");
        }
        File orphan =
                new File(context.getFilesDir(), "scripts-v1/" + document.id + "/artifact-" + "0".repeat(64) + ".dexs");
        Files.write(orphan.toPath(), new byte[] {1});
        library.load(document.id);
        check(!orphan.exists(), "Orphan artifact was not pruned");
    }

    private void processes() throws Exception {
        var document = library.create(ScriptCompiler.Language.KOTLIN);
        try {
            compiled(document);
            String artifact = library.load(document.id).artifactHash;
            compiler.compile(document);
            int canceledPid = started();
            synchronized (compiler) {
                check(compiler.cancel(document.id), "Cancel rejected during Kotlin compilation");
                check(compiler.busy(), "Cancel released the slot before compiler exit");
                try {
                    compiler.compile(document);
                    throw new AssertionError("Concurrent compiler admitted");
                } catch (IllegalStateException expected) {
                    checks++;
                }
            }
            idle(document.id);
            check(!new File("/proc/" + canceledPid).exists(), "Canceled compiler still alive");
            check(
                    compiler.message(document.id).contains(context.getString(R.string.compile_canceled)),
                    "Cancellation not reported");
            check(
                    artifact.equals(library.load(document.id).artifactHash),
                    "Cancellation replaced the published artifact");

            compiler.compile(document);
            int timeoutPid = started();
            // Advance this job's deadline without changing the system clock or sleeping for two minutes.
            synchronized (compiler) {
                var active = CompilationManager.class.getDeclaredField("active");
                active.setAccessible(true);
                Object job = active.get(compiler);
                var deadline = job.getClass().getDeclaredField("deadline");
                deadline.setAccessible(true);
                deadline.setLong(job, SystemClock.elapsedRealtime() - 1);
            }
            idle(document.id);
            check(!new File("/proc/" + timeoutPid).exists(), "Timed-out compiler still alive");
            check(
                    compiler.message(document.id).contains(context.getString(R.string.compile_timeout)),
                    "Timeout not reported");
            check(artifact.equals(library.load(document.id).artifactHash), "Timeout replaced the published artifact");

            compiler.compile(document);
            int crashedPid = started();
            Process.killProcess(crashedPid);
            idle(document.id);
            check(
                    compiler.message(document.id).contains(context.getString(R.string.compiler_exited)),
                    "Compiler death not reported");
            check(
                    artifact.equals(library.load(document.id).artifactHash),
                    "Compiler death replaced the published artifact");
            compiled(document);
        } finally {
            compiler.cancel(document.id);
            idle(document.id);
            library.delete(document.id);
        }
        earlyCancellation();
        legacyDocument();
    }

    private void nativeSources() throws Exception {
        NativeCompilerPlugin plugin = NativeCompilerPlugin.installed(context);
        check(
                plugin.context.getPackageName().equals(NativeCompilerPlugin.PACKAGE),
                "Compiler resources belong to controller");
        check(
                !plugin.executables.equals(new File(context.getApplicationInfo().nativeLibraryDir)),
                "Compiler executables still bundled");
        NativeCompilerPlugin.validateArchive(context, new File(plugin.context.getApplicationInfo().sourceDir));
        checks++;
        try {
            NativeCompilerPlugin.validateArchive(context, new File(context.getApplicationInfo().sourceDir));
            throw new AssertionError("Controller APK accepted as compiler plugin");
        } catch (IOException expected) {
            check(
                    expected.getMessage().equals(context.getString(R.string.compiler_plugin_invalid)),
                    "Wrong invalid-plugin diagnostic");
        }
        for (var language : new ScriptCompiler.Language[] {ScriptCompiler.Language.C, ScriptCompiler.Language.CPP}) {
            var document = library.create(language);
            try {
                String source = document.source;
                if (language == ScriptCompiler.Language.CPP)
                    source += "\n#include <string>\n#include <vector>\n#include <stdexcept>\n" + nativeWorkload()
                            + "extern \"C\" __attribute__((visibility(\"default\"))) int runtime_test(int n) {\n"
                            + " try { std::vector<std::string> values(n, \"native\");\n"
                            + " if (n == 3) throw std::runtime_error(values.at(0));\n"
                            + " return values.size(); } catch (const std::exception&) { return 3; } }\n";
                document = library.save(document.id, "Native compiler acceptance", document.entry, source);
                compiled(document);
                if (language == ScriptCompiler.Language.CPP) nativeCancellation(document);
                try (InputStream input = library.openCompiled(document.id)) {
                    var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
                    check(bundle.nativeLibraries().size() == 1, "Native compiler did not pack its library");
                    var nativeFile = bundle.nativeLibraries().get(0);
                    check(
                            nativeFile.name.equals(NativeCompiler.libraryName(document.entry)) && nativeFile.entry,
                            "Missing native entry");
                    check(nativeFile.abi.equals(android.os.Build.SUPPORTED_ABIS[0]), "Wrong native compiler ABI");
                }
                var invalid =
                        library.save(document.id, document.title, document.entry, source + "\nthis is invalid;\n");
                compiler.compile(invalid);
                idle(document.id);
                var failed = library.load(document.id);
                check(!failed.compiled() && failed.diagnostics.contains("NATIVE"), "Native syntax error was accepted");
                check(
                        new org.json.JSONArray(failed.diagnostics)
                                        .getJSONObject(0)
                                        .getInt("line")
                                > 0,
                        "Native diagnostic lost line");
                var missing = library.save(
                        document.id, document.title, document.entry, "int ordinary_function(void) { return 1; }\n");
                compiler.compile(missing);
                idle(document.id);
                check(
                        library.load(document.id).diagnostics.contains("native_init"),
                        "Missing exported entry not diagnosed");
                compiled(library.save(document.id, document.title, document.entry, source));
            } finally {
                compiler.cancel(document.id);
                idle(document.id);
                library.delete(document.id);
            }
        }
    }

    private void missingPlugin() throws Exception {
        for (var language : ScriptCompiler.Language.values()) {
            var document = library.create(language);
            try {
                if (!language.nativeCode()) compiled(document);
                else {
                    compiler.compile(document);
                    idle(document.id);
                    check(!library.load(document.id).compiled(), "Native compilation succeeded without plugin");
                    check(
                            compiler.message(document.id).contains(context.getString(R.string.compiler_plugin_missing)),
                            "Missing plugin not diagnosed");
                }
            } finally {
                compiler.cancel(document.id);
                idle(document.id);
                library.delete(document.id);
            }
        }
    }

    private static String nativeWorkload() {
        return "#include <regex>\nextern \"C\" __attribute__((visibility(\"default\")))\n"
                + "int regex_value(const char *s) { return std::regex_match(s, std::regex(\"[a-z]+\")) ? 1 : 0; }\n";
    }

    private int nativeChild(int parent) throws Exception {
        if (parent == 0) return 0;
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        instrumentation.getUiAutomation().executeShellCommand("ps -A -o PID,PPID,NAME"))))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] columns = line.trim().split("\\s+");
                if (columns.length == 3
                        && columns[1].equals(Integer.toString(parent))
                        && columns[2].contains("libmeowscope_")) return Integer.parseInt(columns[0]);
            }
        }
        return 0;
    }

    private int nativeStarted() throws Exception {
        long until = SystemClock.elapsedRealtime() + 20000;
        int child;
        do {
            child = nativeChild(compilerPid());
            if (child > 0) break;
            Thread.sleep(15);
        } while (compiler.busy() && SystemClock.elapsedRealtime() < until);
        check(child > 0 && new File("/proc/" + child).exists(), "Native compiler child was not observed");
        return child;
    }

    private void nativeCancellation(ScriptLibrary.Document document) throws Exception {
        String artifact = library.load(document.id).artifactHash;
        for (String action : new String[] {"cancel", "death", "timeout"}) {
            compiler.compile(document);
            int child = nativeStarted(), parent = compilerPid();
            if (action.equals("cancel")) check(compiler.cancel(document.id), "Native cancellation rejected");
            else if (action.equals("death")) Process.killProcess(parent);
            else
                synchronized (compiler) {
                    var active = CompilationManager.class.getDeclaredField("active");
                    active.setAccessible(true);
                    Object job = active.get(compiler);
                    var deadline = job.getClass().getDeclaredField("deadline");
                    deadline.setAccessible(true);
                    deadline.setLong(job, SystemClock.elapsedRealtime() - 1);
                }
            idle(document.id);
            await(() -> !new File("/proc/" + child).exists(), 5000, "Orphan native compiler after " + action);
            check(!new File("/proc/" + parent).exists(), "Native compiler service survived " + action);
            check(
                    artifact.equals(library.load(document.id).artifactHash),
                    "Interrupted native compiler replaced artifact");
            check(
                    compiler.message(document.id)
                            .contains(
                                    action.equals("cancel")
                                            ? context.getString(R.string.compile_canceled)
                                            : action.equals("timeout")
                                                    ? context.getString(R.string.compile_timeout)
                                                    : context.getString(R.string.compiler_exited)),
                    "Native interruption not reported: " + compiler.message(document.id));
        }
        compiled(document);
    }

    private void earlyCancellation() throws Exception {
        var document = library.create();
        try {
            for (int i = 0; i < 3; i++) {
                synchronized (compiler) {
                    compiler.compile(document);
                    check(compiler.cancel(document.id), "Early cancellation rejected");
                }
                idle(document.id);
                check(
                        compiler.message(document.id).contains(context.getString(R.string.compile_canceled)),
                        "Early cancellation not reported");
                compiled(document);
            }
        } finally {
            compiler.cancel(document.id);
            idle(document.id);
            library.delete(document.id);
        }
    }

    private void legacyDocument() throws Exception {
        var document = library.create();
        try {
            compiled(document);
            var built = library.load(document.id);
            check(built.buildFingerprint.matches("[0-9a-f]{64}"), "Build fingerprint was not persisted");
            check(
                    built.revision.equals(BundleSigner.sha256Hex(
                            (built.entry + "\u0000" + built.source).getBytes(StandardCharsets.UTF_8))),
                    "Java revision format changed");
            File metadata = new File(context.getFilesDir(), "scripts-v1/" + document.id + "/script.json");
            JSONObject data = new JSONObject(new String(Files.readAllBytes(metadata.toPath()), StandardCharsets.UTF_8));
            data.put("buildFingerprint", "0".repeat(64));
            ScriptLibrary.writeAtomic(metadata, data.toString().getBytes(StandardCharsets.UTF_8));
            check(!library.load(document.id).compiled(), "Changed build fingerprint remained compiled");
            data.put("buildFingerprint", built.buildFingerprint);
            data.remove("language");
            ScriptLibrary.writeAtomic(metadata, data.toString().getBytes(StandardCharsets.UTF_8));
            var restored = library.load(document.id);
            check(
                    restored.language == ScriptCompiler.Language.JAVA && restored.compiled(),
                    "Legacy document requires recompilation");
            check(
                    restored.revision.equals(built.revision) && restored.artifactHash.equals(built.artifactHash),
                    "Legacy identity lost");
        } finally {
            library.delete(document.id);
        }
    }

    private File recoveryFile() {
        return new File(context.getFilesDir(), "compiler-recovery.json");
    }

    private void recoverySeed(boolean nativeCode) throws Exception {
        if (recoveryFile().isFile()) {
            JSONObject prior =
                    new JSONObject(new String(Files.readAllBytes(recoveryFile().toPath()), StandardCharsets.UTF_8));
            library.delete(prior.getString("id"));
            Files.delete(recoveryFile().toPath());
        }
        var document = library.create(nativeCode ? ScriptCompiler.Language.CPP : ScriptCompiler.Language.KOTLIN);
        if (nativeCode)
            document = library.save(document.id, document.title, document.entry, document.source + nativeWorkload());
        compiler.compile(document);
        int child = nativeCode ? nativeStarted() : 0;
        int pid = nativeCode ? compilerPid() : started();
        JSONObject proof = new JSONObject()
                .put("id", document.id)
                .put("revision", document.revision)
                .put("controllerPid", Process.myPid())
                .put("compilerPid", pid)
                .put("nativeChild", child);
        ScriptLibrary.writeAtomic(recoveryFile(), proof.toString().getBytes(StandardCharsets.UTF_8));
        Bundle status = new Bundle();
        status.putString("stream", "COMPILER RECOVERY ARMED controller=" + Process.myPid() + " compiler=" + pid + "\n");
        instrumentation.sendStatus(0, status);
        // SIGKILL exercises real Binder death without requiring run-as or root on the host.
        Process.killProcess(Process.myPid());
        Thread.sleep(5000);
        throw new AssertionError("Controller survived its termination signal");
    }

    private void recoveryCheck() throws Exception {
        JSONObject proof =
                new JSONObject(new String(Files.readAllBytes(recoveryFile().toPath()), StandardCharsets.UTF_8));
        int orphanPid = proof.getInt("compilerPid");
        var document = library.load(proof.getString("id"));
        try {
            check(Process.myPid() != proof.getInt("controllerPid"), "Controller did not restart");
            check(!compiler.busy(), "Dead controller retained the compiler slot");
            await(() -> !new File("/proc/" + orphanPid).exists(), 15000, "Orphan compiler survived controller death");
            if (proof.optInt("nativeChild") > 0)
                await(
                        () -> !new File("/proc/" + proof.optInt("nativeChild")).exists(),
                        5000,
                        "Native child survived controller death");
            check(document.revision.equals(proof.getString("revision")), "Controller death lost saved source");
            check(!document.compiled(), "Interrupted compilation was published");
            compiled(document);
        } finally {
            library.delete(document.id);
            Files.deleteIfExists(recoveryFile().toPath());
        }
    }
}
