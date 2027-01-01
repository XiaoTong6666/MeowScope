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

package io.github.xiaotong6666.meowscope.control;

import static io.github.xiaotong6666.meowscope.control.ControlSection.*;
import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.*;
import android.system.*;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.annotation.StringRes;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.editor.DocumentImport;
import io.github.xiaotong6666.meowscope.editor.DocumentImport.ImportCancellation;
import io.github.xiaotong6666.meowscope.editor.DocumentImport.PollingDocumentInputStream;
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary;
import io.github.xiaotong6666.meowscope.protocol.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Shared DEPLOYMENT transport controls for private source documents and imported bundles. */
public final class ControlActivity extends ComponentActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ControlScreen screen = new ControlScreen();
    private Deployment deployment;
    private String documentId;
    private String reloadRequest;
    private ScriptLibrary.Document document;

    private Bundle importedArtifact;
    private String importedName;
    private static final int OPEN_BUNDLE = 3103;
    private final List<Bundle> targets = new ArrayList<>();
    private boolean destroyed, actionBusy;
    private long uiEpoch;
    private ImportJob importing;
    private static final Handler IMPORT_UI = new Handler(Looper.getMainLooper());

    private interface Work {
        String run() throws Exception;
    }

    private void action(ControlSection group, @StringRes int name, Work work) {
        screen.add(group, name, () -> {
            if (actionBusy || screen.getImporting()) return;
            actionBusy = true;
            uiEpoch++;
            deployment.packageInput = screen.getPackageInput().trim();
            deployment.scriptInput = documentId == null
                    ? screen.getScriptId().trim()
                    : ScriptLibrary.get(this).scriptId(documentId);
            int position = screen.getSelected();
            deployment.selection =
                    position >= 0 && position < targets.size() ? new Bundle(targets.get(position)) : null;
            deployment.startupMode = screen.getMode() != 0;
            deployment.terminateAfterDeploy = screen.getMode() == 2;
            deployment.processInput = screen.getProcess().trim();
            deployment.stageInput =
                    screen.getStage() == 1 ? StartupProfile.Stage.PACKAGE_LOADED : StartupProfile.Stage.PACKAGE_READY;
            // One UI operation at a time. The view snapshot belongs to this operation until its worker returns.
            screen.setBusy(true);
            screen.setOutput(getString(R.string.processing));
            worker.execute(() -> {
                String text;
                try {
                    text = work.run();
                } catch (Exception error) {
                    android.util.Log.w("meowscope-control-ui", "Control action failed", error);
                    text = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                }
                String value = text;
                runOnUiThread(() -> {
                    if (destroyed) return;
                    screen.setOutput(value);
                    actionBusy = false;
                    screen.setBusy(false);
                    screen.setImporting(importing != null && !importing.cancellation.canceled());
                });
            });
        });
    }

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        documentId = getIntent().getStringExtra("documentId");
        String documentTitle = null;
        if (documentId != null) {
            try {
                var library = ScriptLibrary.get(this);
                try {
                    document = library.load(documentId);
                    documentTitle = document.title;
                } catch (FileNotFoundException missing) {
                    documentTitle = library.deletedDeployments().get(documentId);
                    if (documentTitle == null) throw missing;
                }
            } catch (Exception invalid) {
                Toast.makeText(this, getString(R.string.open_script_failed, invalid.getMessage()), Toast.LENGTH_LONG)
                        .show();
                finish();
                return;
            }
        }
        deployment = new Deployment(getApplicationContext(), documentId);
        var storage = deployment.storage();
        if (storage.contains("import.file")) {
            importedArtifact = new Bundle();
            importedArtifact.putString("file", storage.getString("import.file", null));
            importedArtifact.putString("sha256", storage.getString("import.sha256", null));
            importedArtifact.putInt("size", storage.getInt("import.size", 0));
            importedArtifact.putInt("sdk", 1);
            importedName = storage.getString("import.name", getString(R.string.selected_bundle));
        }

        screen.setScriptId(
                documentId == null
                        ? storage.getString("selectedScriptId", "deployment")
                        : ScriptLibrary.get(this).scriptId(documentId));
        if (documentId != null) setTitle(documentTitle);
        if (document != null && (document.language.nativeCode() || !document.nativeLibraries.isEmpty()))
            screen.setMode(1);
        screen.setRestoredInstance(
                saved == null ? storage.getString("latest.instance", null) : saved.getString("selectedInstance"));
        addTargetActions();
        addScriptActions();
        screen.setArtifact(
                document != null
                        ? getString(
                                R.string.source_artifact,
                                document.title,
                                document.nativeLibraries.size() + (document.language.nativeCode() ? 1 : 0))
                        : documentId != null
                                ? getString(R.string.deployment_record, documentTitle)
                                : importedArtifact == null
                                        ? getString(R.string.no_bundle_selected)
                                        : getString(R.string.selected_script, importedName));
        if (saved != null) {
            screen.setPackageInput(saved.getString("targetPackage", ""));
            if (documentId == null) screen.setScriptId(saved.getString("scriptId", screen.getScriptId()));
            screen.setProcess(saved.getString("startupProcess", ""));
            screen.setMode(saved.getInt("deploymentMode", screen.getMode()));
            screen.setStage(saved.getInt("startupStage", 0));
        }
        screen.attach(this, documentId != null, documentId != null && document == null);
    }

    void chooseBundle() {
        try {
            startActivityForResult(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*"),
                    OPEN_BUNDLE);
        } catch (android.content.ActivityNotFoundException unavailable) {
            screen.setOutput(getString(R.string.picker_unavailable));
        }
    }

    void cancelImport() {
        ImportJob job = importing;
        if (job == null) return;
        if (job.cancellation.cancel()) {
            screen.setOutput(getString(R.string.import_cancel_requested));
            setImportControls(false);
        } else screen.setOutput(getString(R.string.import_saving));
    }

    void openObservation() {
        if (deployment.latest == null) {
            screen.setOutput(getString(R.string.select_session_first));
            return;
        }
        startActivity(new Intent(this, ObservationActivity.class).putExtras(new Bundle(deployment.latest)));
    }

    void openLogs() {
        int position = screen.getSelected();
        if (position < 0 || position >= targets.size()) {
            screen.setOutput(getString(R.string.select_target_first));
            return;
        }
        Bundle target = targets.get(position);
        startActivity(new Intent(this, TargetLogsActivity.class)
                .putExtra("instance", target.getString("instance"))
                .putExtra("process", target.getString("process")));
    }

    private String selectedInstance() {
        int position = screen.getSelected();
        return position >= 0 && position < targets.size()
                ? targets.get(position).getString("instance")
                : screen.getRestoredInstance();
    }

    private void addTargetActions() {
        action(Connection, R.string.refresh_targets, () -> {
            var state = ControlState.get(this);
            var info = state.info();
            var inventory = state.inventory();
            ArrayList<Bundle> list = inventory.getParcelableArrayList("targets");
            runOnUiThread(() -> {
                if (destroyed) return;
                String previous = selectedInstance();
                targets.clear();
                targets.addAll(list);
                List<String> labels = new ArrayList<>();
                for (Bundle b : targets)
                    labels.add(b.getString("process") + " / " + b.getInt("pid")
                            + (b.containsKey("role") ? " / " + b.getString("role") : ""));
                screen.setTargets(labels);
                int index = -1;
                for (int i = 0; i < targets.size(); i++)
                    if (targets.get(i).getString("instance").equals(previous)) index = i;
                screen.setSelected(index);
                screen.setOffline(previous != null && index < 0);
                screen.setRestoredInstance(previous);
            });
            return getString(
                    R.string.connection_details, info.getInt("api"), info.getStringArrayList("scope"), list.size());
        });
        action(Connection, R.string.connection_diagnostics, () -> {
            var lines = ControlState.get(this).connectionDiagnostics();
            return lines.isEmpty() ? getString(R.string.connection_diagnostics_empty) : String.join("\n", lines);
        });
        action(Scope, R.string.request_scope, () -> {
            Bundle request = ControlState.get(this).requestScope(deployment.packageInput);
            if (request.getString("requestId") == null) return deployment.display(request);
            for (int i = 0; i < 100; i++) {
                Bundle result = ControlState.get(this).scopeResult(request.getString("requestId"));
                if (!"PENDING".equals(result.getString("code"))) return deployment.display(result);
                Thread.sleep(200);
            }
            return getString(R.string.scope_pending);
        });
        action(
                Scope,
                R.string.remove_scope,
                () -> deployment.display(ControlState.get(this).removeScope(deployment.packageInput)));
        action(
                Scope,
                R.string.enable_isolated,
                () -> deployment.display(ControlState.get(this).enableDebugProcesses(deployment.packageInput, true)));
        action(
                Scope,
                R.string.disable_isolated,
                () -> deployment.display(ControlState.get(this).enableDebugProcesses(deployment.packageInput, false)));
        action(Inspection, R.string.root_trace, () -> {
            String pkg = deployment.packageInput;
            runOnUiThread(() -> {
                if (!destroyed) startActivity(new Intent(this, RootTraceActivity.class).putExtra("package", pkg));
            });
            return getString(R.string.trace_opened);
        });
    }

    private void addScriptActions() {
        if (documentId == null || document != null)
            action(Deployment, R.string.deploy_selected, () -> {
                if (document != null) {
                    return deployment.deployDocument(null);
                }
                if (importedArtifact == null) return getString(R.string.choose_bundle_first);
                return deployment.deploySelected(new Bundle(importedArtifact));
            });
        if (io.github.xiaotong6666.meowscope.BuildConfig.DEBUG && documentId == null)
            action(Deployment, R.string.deploy_example, () -> {
                if (!"io.github.xiaotong6666.meowscope.testtarget"
                        .equals(deployment.selected().getString("package")))
                    return getString(R.string.example_target_only);
                Bundle artifact;
                try (var in = getAssets().open("deployment-hook.dexs")) {
                    artifact = ControlState.get(this).stage(in);
                }
                return deployment.deploySelected(artifact);
            });
        action(Session, R.string.stop_script, () -> deployment.stopLatest(true));
        action(Session, R.string.stop_session, () -> deployment.stopLatest(false));
        action(Session, R.string.end_process, () -> {
            String instance = deployment.selected().getString("instance");
            deployment.rememberProcessExit(instance);
            return deployment.display(ControlState.get(this).terminateTarget(instance));
        });
        action(Session, R.string.check_exit, () -> {
            String instance = deployment.storage().getString("processExitInstance", null);
            return instance == null
                    ? getString(R.string.exit_not_requested)
                    : deployment.display(ControlState.get(this).processExitResult(instance));
        });
        action(Startup, R.string.check_startup, () -> {
            Bundle configuration = ControlState.get(this).startupProfiles();
            if (!"OK".equals(configuration.getString("code"))) return getString(R.string.startup_unconfirmed);
            StringBuilder text = new StringBuilder();
            for (StartupProfile p : deployment.profiles())
                if (p.scriptId.equals(deployment.scriptInput))
                    text.append(getString(
                                    R.string.startup_scheduled,
                                    p.packageName,
                                    p.processName,
                                    p.generation,
                                    p.revision,
                                    p.stage))
                            .append('\n');
            String summary = text.length() == 0
                    ? getString(R.string.startup_missing)
                    : text + getString(R.string.startup_session_hint);
            return summary + "\n" + getString(R.string.pending_stop_count, configuration.getInt("pendingStops"));
        });
        action(Startup, R.string.disable_startup, () -> deployment.disableMatchingStartup(true));
        action(Session, R.string.take_over, () -> {
            Bundle query = deployment.selected();
            query.putString("scriptId", deployment.scriptInput);
            Bundle response = ControlState.get(this).route("current", query);
            if ("OK".equals(response.getString("code")) && response.getString("sessionId") != null)
                deployment.rememberLatest(response, response);
            return deployment.display(response);
        });
        action(Session, R.string.check_script, () -> {
            if (deployment.pending != null) {
                Bundle query = new Bundle(deployment.pending);
                Bundle response = ControlState.get(this).route("result", query);
                deployment.acceptResponse(response, query);
                return deployment.display(response);
            }
            if (deployment.latest == null || deployment.latest.getString("sessionId") == null)
                return getString(R.string.no_current_script);
            return deployment.display(ControlState.get(this).route("status", new Bundle(deployment.latest)));
        });
        action(Session, R.string.stop_waiting, () -> {
            if (deployment.pending == null) return getString(R.string.no_pending_request);
            deployment.clearPendingTracking();
            return getString(R.string.waiting_cleared);
        });
        action(Inspection, R.string.native_capabilities, () -> {
            Bundle response = ControlState.get(this).route("describe", deployment.selected());
            if (!"OK".equals(response.getString("code"))) return deployment.display(response);
            int api = response.getInt("lspNativeApi");
            return getString(R.string.native_info, api == 0 ? getString(R.string.native_lazy) : Integer.toString(api));
        });
        action(Reload, R.string.reload_all, () -> {
            Bundle response =
                    ControlState.get(this).reloadFramework(deployment.selected().getString("instance"), new Bundle());
            reloadRequest = response.getString("request");
            return deployment.display(response);
        });
        action(Reload, R.string.check_reload, () -> {
            if (reloadRequest == null) return getString(R.string.reload_not_requested);
            Bundle response = ControlState.get(this).reloadFrameworkResult(reloadRequest);
            return deployment.display(response)
                    + ("SUCCEEDED".equals(response.getString("code"))
                            ? "\n" + getString(R.string.refresh_takeover)
                            : "");
        });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (documentId != null) return;
        if (request != OPEN_BUNDLE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) {
            screen.setOutput(getString(R.string.select_script_file));
            return;
        }
        if (importing != null) {
            screen.setOutput(getString(R.string.import_finishing));
            return;
        }
        ImportJob job = new ImportJob(getApplicationContext(), uri, this, ++uiEpoch);
        importing = job;
        setImportControls(true);
        screen.setOutput(getString(R.string.uploading_script));
        try {
            DocumentImport.execute(job);
        } catch (RejectedExecutionException busy) {
            importing = null;
            setImportControls(false);
            screen.setOutput(getString(R.string.provider_busy_no_deploy));
        }
    }

    private void setImportControls(boolean busy) {
        screen.setImporting(busy);
    }

    /** Only the application context is strong. A blocked provider cannot retain a destroyed Activity. */
    private static final class ImportJob implements Runnable {
        private final Context application;
        private final Uri uri;
        private final WeakReference<ControlActivity> owner;
        private final long uiEpoch;
        final ImportCancellation cancellation = new ImportCancellation();

        ImportJob(Context application, Uri uri, ControlActivity activity, long uiEpoch) {
            this.application = application;
            this.uri = uri;
            this.uiEpoch = uiEpoch;
            owner = new WeakReference<>(activity);
        }

        @Override
        public void run() {
            Bundle selected = null;
            String selectedName = null, text;
            try {
                cancellation.check();
                String name = uri.getLastPathSegment();
                try (var cursor = application
                        .getContentResolver()
                        .query(
                                uri,
                                new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                                null,
                                null,
                                null,
                                cancellation.signal)) {
                    if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                }
                cancellation.check();
                if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".dexs"))
                    throw new IllegalArgumentException(application.getString(R.string.select_dexs));
                if (name.length() > 200)
                    throw new IllegalArgumentException(application.getString(R.string.filename_too_long));
                AssetFileDescriptor asset =
                        application.getContentResolver().openAssetFileDescriptor(uri, "r", cancellation.signal);
                if (asset == null) throw new IOException(application.getString(R.string.file_unreadable));
                Bundle artifact;
                try (InputStream input = PollingDocumentInputStream.take(asset, cancellation)) {
                    artifact = ControlState.get(application).stage(input);
                }
                // Reading and every source descriptor have finished before durable deployment.selection publication.
                cancellation.saving();
                ControlState.get(application).selectImportedBundle(artifact, name);
                selected = artifact;
                selectedName = name;
                int size = artifact.getInt("size");
                text = application.getResources().getQuantityString(R.plurals.bundle_selected, size, name, size);
            } catch (Exception failure) {
                text = cancellation.canceled()
                        ? application.getString(R.string.import_canceled)
                        : application.getString(
                                R.string.import_failed, failure.getClass().getSimpleName());
            } finally {
                cancellation.done();
            }
            Bundle artifact = selected;
            String name = selectedName, message = text;
            IMPORT_UI.post(() -> {
                ControlActivity activity = owner.get();
                if (activity == null || activity.destroyed || activity.importing != this) return;
                activity.importing = null;
                if (artifact != null) {
                    activity.importedArtifact = artifact;
                    activity.importedName = name;
                }
                if (activity.uiEpoch == uiEpoch && !activity.actionBusy) activity.screen.setOutput(message);
                activity.screen.setArtifact(
                        activity.importedArtifact == null
                                ? activity.getString(R.string.no_bundle_selected)
                                : activity.getString(R.string.selected_script, activity.importedName));
                if (!activity.actionBusy) activity.setImportControls(false);
            });
        }
    }

    @Override
    public void onSaveInstanceState(Bundle saved) {
        saved.putString("selectedInstance", selectedInstance());
        saved.putString("targetPackage", screen.getPackageInput());
        saved.putString("scriptId", screen.getScriptId());
        saved.putString("startupProcess", screen.getProcess());
        saved.putInt("deploymentMode", screen.getMode());
        saved.putInt("startupStage", screen.getStage());
        super.onSaveInstanceState(saved);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (importing != null) importing.cancellation.cancel();
        worker.shutdownNow();
        super.onDestroy();
    }
}
