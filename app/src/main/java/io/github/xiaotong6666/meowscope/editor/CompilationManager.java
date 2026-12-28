package io.github.xiaotong6666.meowscope.editor;

import android.content.*;
import android.os.*;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One compiler process at a time. A job retains its slot until that process exits. */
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
        final String workspaceId = UUID.randomUUID().toString();
        final long deadline;
        boolean publishing;

        Job(ScriptLibrary.Document document) {
            this.document = document;
            deadline = SystemClock.elapsedRealtime()
                    + (document.language.nativeCode()
                            ? 180000
                            : document.language == ScriptCompiler.Language.KOTLIN ? 120000 : 60000);
        }

        boolean canceled() {
            return canceled.get() || SystemClock.elapsedRealtime() >= deadline;
        }
    }

    private CompilationManager(Context context) {
        this.context = context;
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
            return active.canceled()
                    ? "取消中，等待编译器结束…"
                    : active.publishing
                            ? "正在保存编译结果…"
                            : "正在手机上编译 " + active.document.language.label
                                    + (active.document.language.nativeCode() ? " → 原生模块…" : " → DEX…");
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
        File workspace = new File(context.getCacheDir(), "compiler-jobs/" + job.workspaceId);
        String message = "编译意外终止，未发布新产物。";
        try {
            ScriptCompiler.Result result = compileInProcess(job, workspace);
            synchronized (this) {
                if (job.canceled() || result.canceled) throw new CancellationException();
                job.publishing = true;
            }
            boolean published = ScriptLibrary.get(context).publish(job.document.id, job.document.revision, result);
            message = !published
                    ? "源码已变化或原生库已更新，本次结果未替换当前脚本，请重新编译。"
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

    private ScriptCompiler.Result compileInProcess(Job job, File workspace) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            CompilerConnection connection = new CompilerConnection(job.workspaceId);
            try {
                long connectDeadline = Math.min(job.deadline, SystemClock.elapsedRealtime() + 15000);
                while (!connection.connected.await(100, TimeUnit.MILLISECONDS)) {
                    if (job.canceled()) throw new CancellationException();
                    if (SystemClock.elapsedRealtime() >= connectDeadline) throw new IOException("编译进程连接超时");
                }
                if (job.canceled()) throw new CancellationException();
                ICompilerService service = connection.service;
                // Android may deliver the previous service's dying binding. No request has been sent yet.
                if (service == null || connection.dead.getCount() == 0) continue;
                try {
                    if (!service.compile(
                            job.workspaceId,
                            job.document.language.name(),
                            job.document.entry,
                            job.document.source,
                            connection)) continue;
                } catch (RemoteException disconnected) {
                    // A very fast process may deliver its result and exit before compile() returns.
                    connection.close();
                }
                while (!connection.dead.await(100, TimeUnit.MILLISECONDS)) if (job.canceled()) connection.close();
                if (job.canceled()) throw new CancellationException();
                if (connection.response == null) throw new IOException("编译进程意外退出，可以重新编译");
                return ScriptCompiler.Result.deserialize(connection.response, workspace);
            } finally {
                connection.close();
                // Unbinding suppresses automatic service restarts; a retained binder must actually die.
                if (connection.service != null) while (!connection.dead.await(100, TimeUnit.MILLISECONDS)) {}
            }
        }
        throw new IOException("旧编译进程尚未恢复，请重新编译");
    }

    private final class CompilerConnection extends ICompilerReply.Stub implements ServiceConnection, AutoCloseable {
        final String id;
        final CountDownLatch connected = new CountDownLatch(1), dead = new CountDownLatch(1);
        volatile ICompilerService service;
        volatile String response;
        private boolean bound, closed;

        CompilerConnection(String id) throws IOException {
            this.id = id;
            synchronized (this) {
                bound = context.bindService(new Intent(context, CompilerService.class), this, Context.BIND_AUTO_CREATE);
                if (!bound) throw new IOException("无法启动编译进程");
            }
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            boolean reject;
            synchronized (this) {
                reject = closed || service != null;
                if (!reject) {
                    service = ICompilerService.Stub.asInterface(binder);
                    try {
                        binder.linkToDeath(dead::countDown, 0);
                    } catch (RemoteException alreadyDead) {
                        dead.countDown();
                    }
                    connected.countDown();
                }
            }
            // A replacement service may already belong to the next job. Cancel only our captured binder.
            if (reject) close();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            dead.countDown();
        }

        @Override
        public void onBindingDied(ComponentName name) {
            close();
            connected.countDown();
        }

        @Override
        public void onNullBinding(ComponentName name) {
            connected.countDown();
        }

        @Override
        public void complete(String jobId, String result) {
            if (Binder.getCallingUid() != android.os.Process.myUid() || !id.equals(jobId))
                throw new SecurityException("Unexpected compiler reply");
            synchronized (this) {
                if (closed || response != null) return;
                response = result;
            }
            // The synchronous callback records the result before the compiler can exit.
            close();
        }

        @Override
        public void close() {
            ICompilerService current;
            boolean unbind;
            synchronized (this) {
                if (closed) return;
                closed = true;
                unbind = bound;
                bound = false;
                current = service;
            }
            if (unbind) context.unbindService(this);
            if (current != null)
                try {
                    current.cancel();
                } catch (RemoteException ignored) {
                }
        }
    }
}
