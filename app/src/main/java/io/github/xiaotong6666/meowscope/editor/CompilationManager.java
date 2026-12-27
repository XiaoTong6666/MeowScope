package io.github.xiaotong6666.meowscope.editor;

import android.content.Context;
import android.os.*;
import io.github.xiaotong6666.meowscope.compiler.JavaScriptCompiler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One application-owned compile at a time. UI observers detach; cancellation never releases a running worker slot. */
public final class CompilationManager {
    public interface Listener {
        void changed();
    }

    private static CompilationManager singleton;

    public static synchronized CompilationManager get(Context context) {
        if (singleton == null) singleton = new CompilationManager(context.getApplicationContext());
        return singleton;
    }

    private final Context context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Set<Listener> listeners = new HashSet<>();
    private Job active;
    private String lastDocument = "", lastMessage = "";

    private static final class Job {
        final ScriptLibrary.Document document;
        final AtomicBoolean canceled = new AtomicBoolean();
        final long deadline = SystemClock.elapsedRealtime() + 60000;
        boolean publishing;

        Job(ScriptLibrary.Document document) {
            this.document = document;
        }

        boolean canceled() {
            return canceled.get() || SystemClock.elapsedRealtime() >= deadline;
        }
    }

    private CompilationManager(Context context) {
        this.context = context;
        // The queue is empty at singleton creation: recover scratch left by controller process death.
        worker.execute(() -> {
            try {
                ScriptLibrary.deleteTree(new File(context.getCacheDir(), "compiler-jobs").toPath());
            } catch (IOException failure) {
                android.util.Log.w("meowscope-compiler", "Old scratch cleanup failed", failure);
            }
        });
    }

    public synchronized void listen(Listener listener) {
        listeners.add(listener);
    }

    public synchronized void unlisten(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized boolean busy() {
        return active != null;
    }

    public synchronized boolean owns(String document) {
        return active != null && active.document.id.equals(document);
    }

    public synchronized String message(String document) {
        if (owns(document))
            return active.canceled() ? "取消中，等待编译器结束…" : active.publishing ? "正在保存编译结果…" : "正在手机上编译 Java → DEX…";
        return document.equals(lastDocument) ? lastMessage : "";
    }

    public synchronized boolean cancel(String document) {
        if (!owns(document) || active.publishing) return false;
        active.canceled.set(true);
        notifyUi();
        return true;
    }

    public synchronized void compile(ScriptLibrary.Document document) {
        if (active != null) throw new IllegalStateException("已有编译任务，请等待或取消后再试");
        active = new Job(document);
        Job job = active;
        lastDocument = document.id;
        lastMessage = "";
        worker.execute(() -> execute(job));
        notifyUi();
    }

    private void notifyUi() {
        ui.post(() -> {
            List<Listener> copy;
            synchronized (CompilationManager.this) {
                copy = new ArrayList<>(listeners);
            }
            for (Listener listener : copy) listener.changed();
        });
    }

    private void execute(Job job) {
        File workspace = new File(context.getCacheDir(), "compiler-jobs/" + UUID.randomUUID());
        String message = "编译意外终止，未发布新产物。";
        try {
            File androidJar = library("android.jar"), apiJar = library("script-api.jar");
            JavaScriptCompiler.Result result = new JavaScriptCompiler()
                    .compile(
                            job.document.entry,
                            job.document.source,
                            androidJar,
                            apiJar,
                            library("core-lambda-stubs.jar"),
                            workspace,
                            job::canceled);
            synchronized (this) {
                if (job.canceled() || result.canceled) throw new CancellationException();
                job.publishing = true;
            }
            boolean published = ScriptLibrary.get(context).publish(job.document.id, job.document.revision, result);
            message = !published
                    ? "源码已变化，本次结果未替换当前脚本，请重新编译。"
                    : result.success() ? "编译成功，可选择目标部署。" : "编译失败，请查看诊断；目标中已有脚本继续运行。";
        } catch (CancellationException canceled) {
            message = SystemClock.elapsedRealtime() >= job.deadline ? "编译超时，未发布新产物。" : "编译已取消，未发布新产物。";
        } catch (Exception | LinkageError failure) {
            message = "编译未完成：" + failure.getClass().getSimpleName() + " " + String.valueOf(failure.getMessage());
            android.util.Log.e("meowscope-compiler", "Compilation failed", failure);
        } finally {
            try {
                ScriptLibrary.deleteTree(workspace.toPath());
            } catch (IOException cleanup) {
                android.util.Log.w("meowscope-compiler", "Scratch cleanup failed", cleanup);
            }
            synchronized (this) {
                active = null;
                lastDocument = job.document.id;
                lastMessage = message;
            }
            notifyUi();
        }
    }

    private File library(String name) throws Exception {
        File directory = new File(context.getNoBackupFilesDir(), "compiler-v1");
        Files.createDirectories(directory.toPath());
        String expected;
        try (InputStream input = context.getAssets().open("compiler/" + name + ".sha256")) {
            expected = new String(ScriptLibrary.readBounded(input, 128), StandardCharsets.US_ASCII).trim();
        }
        File output = new File(directory, name);
        if (output.isFile() && expected.equals(sha256(output))) return output;
        File temporary = new File(directory, name + ".tmp");
        try {
            try (InputStream input = context.getAssets().open("compiler/" + name);
                    OutputStream stream = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) stream.write(buffer, 0, count);
            }
            if (!expected.equals(sha256(temporary))) throw new IOException("编译依赖校验失败");
            Files.move(temporary.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
        return output;
    }

    private String sha256(File file) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder value = new StringBuilder();
        for (byte b : digest.digest()) value.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return value.toString();
    }
}
