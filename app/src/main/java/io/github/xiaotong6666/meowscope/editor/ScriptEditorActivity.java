package io.github.xiaotong6666.meowscope.editor;

import android.content.*;
import android.net.Uri;
import android.os.*;
import androidx.activity.ComponentActivity;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import io.github.xiaotong6666.meowscope.control.ControlActivity;
import io.github.xiaotong6666.meowscope.editor.DocumentImport.ImportCancellation;
import io.github.xiaotong6666.meowscope.editor.DocumentImport.PollingDocumentInputStream;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

public final class ScriptEditorActivity extends ComponentActivity implements CompilationManager.Listener {
    private final EditorScreen screen = new EditorScreen();
    private String documentId;
    private ScriptLibrary.Document saved;
    private String editRevision;
    private NativeImport importing;
    private static final int OPEN_NATIVE = 3104;
    private static final Handler IMPORT_UI = new Handler(Looper.getMainLooper());
    private CompilationManager manager;
    private boolean ready;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            documentId = getIntent().getStringExtra("documentId");
            saved = ScriptLibrary.get(this).load(documentId);
            editRevision = state == null ? saved.editRevision() : state.getString("editRevision", saved.editRevision());
            setTitle(getString(
                    saved.language.nativeCode() ? R.string.native_editor_title : R.string.script_editor_title,
                    saved.language.label));
            manager = CompilationManager.get(this);
            screen.setName(state == null ? saved.title : state.getString("title", saved.title));
            screen.setEntry(state == null ? saved.entry : state.getString("entry", saved.entry));
            screen.setSource(state == null ? saved.source : state.getString("source", saved.source));
            ready = true;
            refresh();
        } catch (Exception failure) {
            screen.setFailure(getString(R.string.open_script_failed, failure.getMessage()));
        }
        screen.attach(this);
    }

    boolean dirty() {
        return !screen.getName().equals(saved.title)
                || !screen.getEntry().equals(saved.entry)
                || !screen.getSource().equals(saved.source);
    }

    boolean save() {
        try {
            saved = ScriptLibrary.get(this)
                    .save(documentId, screen.getName(), screen.getEntry().trim(), screen.getSource(), editRevision);
            editRevision = saved.editRevision();
            refresh();
            return true;
        } catch (Exception failure) {
            screen.setFailure(getString(R.string.save_failed, failure.getMessage()));
            return false;
        }
    }

    void reload() {
        try {
            saved = ScriptLibrary.get(this).load(documentId);
            editRevision = saved.editRevision();
            screen.setName(saved.title);
            screen.setEntry(saved.entry);
            screen.setSource(saved.source);
            refresh();
        } catch (Exception failure) {
            screen.setFailure(getString(R.string.read_failed, failure.getMessage()));
        }
    }

    Runnable runShortcut;

    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (runShortcut != null && keyCode == android.view.KeyEvent.KEYCODE_F5) {
            if (event.getRepeatCount() == 0) runShortcut.run();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private String runJob, runInstance;
    private static final int RUN_BUILD = 3105;

    void runBuild() {
        if (manager.busy() || importing != null || runJob != null || !save()) return;
        screen.setConsoleOpen(true);
        screen.setOutput("");
        runInstance = screen.getTargetInstance();
        try {
            runJob = manager.compile(saved).jobId();
            refresh();
        } catch (Exception error) {
            screen.setFailure(error.getMessage());
        }
    }

    private void finishBuild() {
        if (runJob == null) return;
        var job = manager.snapshot(runJob);
        if (!job.complete()) return;
        runJob = null;
        if (job.state() != CompilationManager.State.SUCCEEDED) return;
        if (dirty() || !saved.revision.equals(job.revision()) || !saved.compiled()) {
            screen.setOutput(getString(R.string.run_changed));
            return;
        }
        if (runInstance.isEmpty() || !runInstance.equals(screen.getTargetInstance())) {
            screen.setOutput(getString(R.string.run_select));
            return;
        }
        startActivityForResult(
                new Intent(this, ControlActivity.class)
                        .putExtra("documentId", documentId)
                        .putExtra("runInstance", runInstance)
                        .putExtra("runHash", saved.artifactHash),
                RUN_BUILD);
    }

    void compile() {
        if (!save()) return;
        try {
            manager.compile(saved);
            refresh();
        } catch (Exception failure) {
            screen.setFailure(failure.getMessage());
        }
    }

    void insertHookTemplate() {
        try {
            screen.setSource(ScriptLibrary.insertHookTemplate(screen.getSource(), saved.language));
            screen.setFailure(null);
        } catch (Exception failure) {
            screen.setFailure(getString(R.string.hook_template_insert_failed, failure.getMessage()));
        }
    }

    void cancelCompilation() {
        runJob = null;
        manager.cancel(documentId);
        refresh();
    }

    void deploy() {
        if (save()) startActivity(new Intent(this, ControlActivity.class).putExtra("documentId", documentId));
    }

    private void refresh() {
        if (!ready) return;
        var prefs = ScriptLibrary.get(this).deploymentState(documentId);
        screen.setTargetInstance(
                saved.scriptId().equals(prefs.getString("latest.scriptId", ""))
                        ? prefs.getString("latest.instance", "")
                        : "");
        screen.setDocument(saved);
        var job = manager.snapshot(null);
        boolean busy = job != null && !job.complete();
        boolean own = busy && documentId.equals(job.documentId());
        screen.setBusy(busy);
        screen.setCompiling(own);
        screen.setCanCancel(own && job.state() == CompilationManager.State.COMPILING);
        screen.setImporting(importing != null);
        screen.setProgress(manager.message(documentId));
        screen.setFailure(null);
    }

    void addNative() {
        if (!save()) return;
        try {
            startActivityForResult(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*"),
                    OPEN_NATIVE);
        } catch (ActivityNotFoundException unavailable) {
            screen.setNativeStatus(getString(R.string.picker_unavailable));
        }
    }

    void cancelImport() {
        NativeImport job = importing;
        if (job != null && job.cancellation.cancel())
            screen.setNativeStatus(getString(R.string.native_import_canceling));
    }

    void setNativeEntry(ScriptLibrary.NativeAttachment library, boolean checked) {
        try {
            saved = ScriptLibrary.get(this).nativeEntry(documentId, library.name, checked, editRevision);
            editRevision = saved.editRevision();
            screen.setNativeStatus(getString(R.string.entry_saved));
        } catch (Exception failure) {
            screen.setNativeStatus(getString(R.string.entry_update_failed, failure.getMessage()));
        }
        refresh();
    }

    void copyLoadCode(ScriptLibrary.NativeAttachment library) {
        String code;
        try {
            code = saved.nativeLoadingCode(library.name);
        } catch (Exception invalid) {
            screen.setNativeStatus(getString(R.string.generate_loader_failed, invalid.getMessage()));
            return;
        }
        getSystemService(android.content.ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("Native load", code));
        screen.setNativeStatus(
                saved.language.nativeCode()
                        ? getString(R.string.native_loader_copied)
                        : getString(R.string.script_loader_copied));
    }

    void removeNative(ScriptLibrary.NativeAttachment library) {
        try {
            saved = ScriptLibrary.get(this).removeNativeLibrary(documentId, library.abi, library.name, editRevision);
            editRevision = saved.editRevision();
            screen.setNativeStatus(getString(R.string.library_removed));
        } catch (Exception failure) {
            screen.setNativeStatus(getString(R.string.remove_failed, failure.getMessage()));
        }
        refresh();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == RUN_BUILD) {
            screen.setOutput(
                    result == RESULT_OK && data != null
                            ? data.getStringExtra("output")
                            : getString(R.string.previous_unconfirmed));
            return;
        }
        if (request != OPEN_NATIVE || result != RESULT_OK || data == null || data.getData() == null) return;
        if (importing != null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) {
            screen.setNativeStatus(getString(R.string.select_so));
            return;
        }
        NativeImport job = new NativeImport(getApplicationContext(), documentId, editRevision, uri, this);
        importing = job;
        screen.setNativeStatus(getString(R.string.checking_library));
        refresh();
        try {
            DocumentImport.execute(job);
        } catch (RejectedExecutionException busy) {
            importing = null;
            screen.setNativeStatus(getString(R.string.provider_busy));
            refresh();
        }
    }

    /** Import work may outlive a screen; it retains only the application and a weak UI reference. */
    private static final class NativeImport implements Runnable {
        private final Context application;
        private final String id, editRevision;
        private final Uri uri;
        private final WeakReference<ScriptEditorActivity> owner;
        final ImportCancellation cancellation = new ImportCancellation();

        NativeImport(Context application, String id, String editRevision, Uri uri, ScriptEditorActivity activity) {
            this.application = application;
            this.id = id;
            this.editRevision = editRevision;
            this.uri = uri;
            owner = new WeakReference<>(activity);
        }

        @Override
        public void run() {
            String message;
            try {
                cancellation.check();
                ContentResolver resolver = application.getContentResolver();
                String name = uri.getLastPathSegment();
                try (var cursor = resolver.query(
                        uri,
                        new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                        null,
                        null,
                        null,
                        cancellation.signal)) {
                    if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                }
                NativeLibraryFile.path(Build.SUPPORTED_ABIS[0], name);
                cancellation.check();
                var asset = resolver.openAssetFileDescriptor(uri, "r", cancellation.signal);
                if (asset == null) throw new IOException(application.getString(R.string.file_unreadable));
                byte[] bytes;
                try (InputStream input = PollingDocumentInputStream.take(asset, cancellation)) {
                    bytes = ScriptLibrary.readBounded(application, input, ScriptCompiler.MAX_OUTPUT_BYTES);
                }
                cancellation.saving();
                ScriptLibrary.get(application).addNativeLibrary(id, name, bytes, editRevision);
                message = application.getString(R.string.library_added, name);
            } catch (Exception failure) {
                message = cancellation.canceled()
                        ? application.getString(R.string.native_import_canceled)
                        : application.getString(R.string.native_import_failed, failure.getMessage());
            } finally {
                cancellation.done();
            }
            String text = message;
            IMPORT_UI.post(() -> {
                ScriptEditorActivity activity = owner.get();
                if (activity == null || activity.isDestroyed() || activity.importing != this) return;
                activity.importing = null;
                activity.changed();
                activity.screen.setNativeStatus(text);
            });
        }
    }

    @Override
    public void onDestroy() {
        if (importing != null) importing.cancellation.cancel();
        super.onDestroy();
    }

    @Override
    public void changed() {
        if (!ready) return;
        try {
            var current = ScriptLibrary.get(this).load(documentId);
            boolean sameSource = saved.title.equals(current.title)
                    && saved.entry.equals(current.entry)
                    && saved.source.equals(current.source);
            boolean reload = !dirty() && editRevision.equals(saved.editRevision());
            if (reload || (sameSource && editRevision.equals(saved.editRevision())))
                editRevision = current.editRevision();
            saved = current;
            if (reload) {
                screen.setName(saved.title);
                screen.setEntry(saved.entry);
                screen.setSource(saved.source);
            }
            refresh();
            finishBuild();
        } catch (Exception failure) {
            screen.setFailure(getString(R.string.compile_status_failed, failure.getMessage()));
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (ready) {
            manager.listen(this);
            changed();
        }
    }

    @Override
    public void onStop() {
        runJob = null;
        if (manager != null) manager.unlisten(this);
        super.onStop();
    }

    @Override
    public void onSaveInstanceState(Bundle state) {
        if (ready) {
            state.putString("title", screen.getName());
            state.putString("entry", screen.getEntry());
            state.putString("source", screen.getSource());
            state.putString("editRevision", editRevision);
        }
        super.onSaveInstanceState(state);
    }
}
