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

import android.content.*;
import android.os.*;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One compiler process at a time. A job retains its slot until that process exits. */
public final class CompilationManager {
    public enum State {
        COMPILING,
        CANCELING,
        PUBLISHING,
        SUCCEEDED,
        FAILED,
        CANCELED,
        TIMED_OUT,
        SUPERSEDED
    }

    public record Snapshot(
            String jobId,
            String documentId,
            String revision,
            ScriptCompiler.Language language,
            State state,
            String message,
            boolean complete) {}

    public static final class JobNotFoundException extends NoSuchElementException {
        private JobNotFoundException(Context context) {
            super(context.getString(R.string.job_not_found));
        }
    }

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
    private final Map<String, Snapshot> completed = new LinkedHashMap<>();
    private Job active;
    private Snapshot last;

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

    List<File> cacheDirectories() {
        return List.of(
                new File(context.getNoBackupFilesDir(), "compiler-v2"),
                new File(context.getNoBackupFilesDir(), "native-toolchain-v1"));
    }

    synchronized void clearCache() throws IOException {
        if (active != null) throw new IOException(context.getString(R.string.compiler_busy));
        for (File directory : cacheDirectories()) ScriptLibrary.deleteTree(directory.toPath());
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
                    ? context.getString(R.string.compile_canceling)
                    : active.publishing
                            ? context.getString(R.string.compile_saving)
                            : context.getString(
                                    active.document.language.nativeCode()
                                            ? R.string.compiling_native
                                            : R.string.compiling_dex,
                                    active.document.language.label);
        return last != null && document.equals(last.documentId()) ? last.message() : "";
    }

    public synchronized boolean cancel(String document) {
        if (!owns(document) || active.publishing) return false;
        active.canceled.set(true);
        notifyUi();
        return true;
    }

    public synchronized Snapshot compile(ScriptLibrary.Document document) {
        if (active != null) throw new IllegalStateException(context.getString(R.string.compiler_busy));
        active = new Job(document);
        Job job = active;
        worker.execute(() -> execute(job));
        notifyUi();
        return snapshot(job.workspaceId);
    }

    /** The job identity, unlike the document identity, cannot cancel a later compilation. */
    public synchronized Snapshot cancelJob(String jobId) {
        Objects.requireNonNull(jobId);
        Snapshot current = snapshot(jobId);
        if (!current.complete()) cancel(current.documentId());
        return snapshot(jobId);
    }

    public synchronized Snapshot snapshot(String jobId) {
        if (active != null && (jobId == null || active.workspaceId.equals(jobId)))
            return snapshot(
                    active,
                    active.publishing ? State.PUBLISHING : active.canceled() ? State.CANCELING : State.COMPILING,
                    message(active.document.id),
                    false);
        if (jobId == null) return last;
        Snapshot result = completed.get(jobId);
        if (result == null) throw new JobNotFoundException(context);
        return result;
    }

    private static Snapshot snapshot(Job job, State state, String message, boolean complete) {
        return new Snapshot(
                job.workspaceId,
                job.document.id,
                job.document.revision,
                job.document.language,
                state,
                message,
                complete);
    }

    public synchronized boolean deleteDocument(String id, String editRevision) throws Exception {
        var library = ScriptLibrary.get(context);
        synchronized (library) {
            library.load(id).requireEditRevision(editRevision);
            // Compiler input lives in a separate workspace; cancellation fences its later publication.
            if (owns(id) && !cancel(id))
                throw new IllegalStateException(context.getString(R.string.delete_after_publish));
            boolean retained = library.hasDeploymentRecord(id);
            library.delete(id);
            return retained;
        }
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
        String message = context.getString(R.string.compile_aborted);
        State state = State.FAILED;
        try {
            ScriptCompiler.Result result = compileInProcess(job, workspace);
            synchronized (this) {
                if (job.canceled() || result.canceled) throw new CancellationException();
                job.publishing = true;
            }
            boolean published = ScriptLibrary.get(context).publish(job.document.id, job.document.revision, result);
            state = !published ? State.SUPERSEDED : result.success() ? State.SUCCEEDED : State.FAILED;
            message = !published
                    ? context.getString(R.string.compile_superseded)
                    : result.success()
                            ? context.getString(R.string.compile_success)
                            : context.getString(R.string.compile_failure);
        } catch (CancellationException canceled) {
            state = SystemClock.elapsedRealtime() >= job.deadline ? State.TIMED_OUT : State.CANCELED;
            message = state == State.TIMED_OUT
                    ? context.getString(R.string.compile_timeout)
                    : context.getString(R.string.compile_canceled);
        } catch (Exception | LinkageError failure) {
            message = context.getString(
                    R.string.compile_incomplete, failure.getClass().getSimpleName(), failure.getMessage());
            android.util.Log.e("meowscope-compiler", "Compilation failed", failure);
        } finally {
            try {
                ScriptLibrary.deleteTree(workspace.toPath());
            } catch (IOException cleanup) {
                android.util.Log.w("meowscope-compiler", "Scratch cleanup failed", cleanup);
            }
            synchronized (this) {
                active = null;
                last = snapshot(job, state, message, true);
                completed.put(job.workspaceId, last);
                if (completed.size() > 16)
                    completed.remove(completed.keySet().iterator().next());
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
                    if (SystemClock.elapsedRealtime() >= connectDeadline)
                        throw new IOException(context.getString(R.string.compiler_connection_timeout));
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
                if (connection.response == null) throw new IOException(context.getString(R.string.compiler_exited));
                return ScriptCompiler.Result.deserialize(connection.response, workspace);
            } finally {
                connection.close();
                // Unbinding suppresses automatic service restarts; a retained binder must actually die.
                if (connection.service != null) while (!connection.dead.await(100, TimeUnit.MILLISECONDS)) {}
            }
        }
        throw new IOException(context.getString(R.string.compiler_not_ready));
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
                if (!bound) throw new IOException(context.getString(R.string.compiler_start_failed));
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
