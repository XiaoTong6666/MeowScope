package io.github.xiaotong6666.meowscope.control;

import static io.github.xiaotong6666.meowscope.control.ControlSection.*;
import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.content.ComponentName;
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
    private String scriptInput;
    private String documentId;
    private String reloadRequest;
    private ScriptLibrary.Document document;

    private android.content.SharedPreferences storage() {
        return documentId == null
                ? getSharedPreferences("ui-control", 0)
                : ScriptLibrary.get(this).deploymentState(documentId);
    }

    private Bundle importedArtifact, pending;
    private String importedName;
    private static final int OPEN_BUNDLE = 3103;
    private boolean startupMode, terminateAfterDeploy;
    private String processInput;
    private StartupProfile.Stage stageInput;
    private final List<Bundle> targets = new ArrayList<>();
    private Bundle latest;
    private Bundle selection;
    private String packageInput;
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
            packageInput = screen.getPackageInput().trim();
            scriptInput = documentId == null
                    ? screen.getScriptId().trim()
                    : ScriptLibrary.get(this).scriptId(documentId);
            int position = screen.getSelected();
            selection = position >= 0 && position < targets.size() ? new Bundle(targets.get(position)) : null;
            startupMode = screen.getMode() != 0;
            terminateAfterDeploy = screen.getMode() == 2;
            processInput = screen.getProcess().trim();
            stageInput =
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
        var storage = storage();
        restoreState(storage);
        screen.setScriptId(
                documentId == null
                        ? storage.getString("selectedScriptId", "deployment")
                        : ScriptLibrary.get(this).scriptId(documentId));
        if (documentId != null) setTitle(documentTitle);
        if (document != null && (document.language.nativeCode() || !document.nativeLibraries.isEmpty()))
            screen.setMode(1);
        if (document != null
                && getIntent().hasExtra("runInstance")
                && new ComponentName(this, io.github.xiaotong6666.meowscope.editor.ScriptEditorActivity.class)
                        .equals(getCallingActivity())) {
            if (saved != null) {
                finish();
                return;
            }
            setContentView(new ProgressBar(this));
            worker.execute(() -> {
                String output;
                try {
                    output = runEditorBuild();
                } catch (Exception e) {
                    output = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                String result = output;
                runOnUiThread(() -> {
                    if (destroyed) return;
                    setResult(RESULT_OK, new Intent().putExtra("output", result));
                    finish();
                });
            });
            return;
        }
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
        if (latest == null) {
            screen.setOutput(getString(R.string.select_session_first));
            return;
        }
        startActivity(new Intent(this, ObservationActivity.class).putExtras(new Bundle(latest)));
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

    private void restoreState(android.content.SharedPreferences storage) {
        if (storage.contains("latest.sessionId")
                && storage.contains("latest.instance")
                && storage.contains("latest.scriptId")
                && storage.contains("latest.generation")) {
            latest = new Bundle();
            latest.putString("sessionId", storage.getString("latest.sessionId", null));
            latest.putString("instance", storage.getString("latest.instance", null));
            latest.putString("scriptId", storage.getString("latest.scriptId", null));
            latest.putLong("generation", storage.getLong("latest.generation", 0));
        }
        if (storage.contains("import.file")) {
            importedArtifact = new Bundle();
            importedArtifact.putString("file", storage.getString("import.file", null));
            importedArtifact.putString("sha256", storage.getString("import.sha256", null));
            importedArtifact.putInt("size", storage.getInt("import.size", 0));
            importedArtifact.putInt("sdk", 1);
            importedName = storage.getString("import.name", getString(R.string.selected_bundle));
        }
        if (storage.contains("pending.requestId")) {
            pending = new Bundle();
            for (String key : new String[] {"instance", "requestId", "scriptId", "action"})
                pending.putString(key, storage.getString("pending." + key, null));
            pending.putLong("generation", storage.getLong("pending.generation", 0));
            if (storage.contains("pending.sessionId"))
                pending.putString("sessionId", storage.getString("pending.sessionId", null));
        }
    }

    private void addTargetActions() {
        action(Connection, R.string.refresh_targets, () -> {
            var state = ControlState.get(this);
            var info = state.info();
            var inventory = state.inventory();
            ArrayList<Bundle> list = inventory.getParcelableArrayList("targets");
            runOnUiThread(() -> {
                if (destroyed) return;
                targets.clear();
                targets.addAll(list);
                List<String> labels = new ArrayList<>();
                for (Bundle b : targets)
                    labels.add(b.getString("process") + " / " + b.getInt("pid")
                            + (b.containsKey("role") ? " / " + b.getString("role") : ""));
                screen.setTargets(labels);
                screen.setSelected(0);
            });
            return getString(
                    R.string.connection_details, info.getInt("api"), info.getStringArrayList("scope"), list.size());
        });
        action(Scope, R.string.request_scope, () -> {
            Bundle request = ControlState.get(this).requestScope(packageInput);
            if (request.getString("requestId") == null) return display(request);
            for (int i = 0; i < 100; i++) {
                Bundle result = ControlState.get(this).scopeResult(request.getString("requestId"));
                if (!"PENDING".equals(result.getString("code"))) return display(result);
                Thread.sleep(200);
            }
            return getString(R.string.scope_pending);
        });
        action(
                Scope,
                R.string.remove_scope,
                () -> display(ControlState.get(this).removeScope(packageInput)));
        action(
                Scope,
                R.string.enable_isolated,
                () -> display(ControlState.get(this).enableDebugProcesses(packageInput, true)));
        action(
                Scope,
                R.string.disable_isolated,
                () -> display(ControlState.get(this).enableDebugProcesses(packageInput, false)));
        action(Inspection, R.string.root_trace, () -> {
            String pkg = packageInput;
            runOnUiThread(() -> {
                if (!destroyed) startActivity(new Intent(this, RootTraceActivity.class).putExtra("package", pkg));
            });
            return getString(R.string.trace_opened);
        });
    }

    private String runEditorBuild() throws Exception {
        String instance = getIntent().getStringExtra("runInstance");
        scriptInput = document.scriptId();
        if (latest == null
                || !Objects.equals(instance, latest.getString("instance"))
                || !scriptInput.equals(latest.getString("scriptId"))) return getString(R.string.run_select);
        for (Bundle target : ControlState.get(this).inventory().<Bundle>getParcelableArrayList("targets")) {
            if (instance.equals(target.getString("instance"))) {
                selection = target;
                return deployDocument(getIntent().getStringExtra("runHash"));
            }
        }
        return getString(R.string.run_select);
    }

    private String deployDocument(String expectedHash) throws Exception {
        if (pending != null) return getString(R.string.previous_unconfirmed);
        // Save navigation before staging: deletion can race the first remote deployment.
        ScriptLibrary.get(this).rememberDeployment(documentId);
        Bundle compiled;
        try (InputStream input = ScriptLibrary.get(this).openCompiled(documentId)) {
            compiled = ControlState.get(this).stage(input);
        }
        if (expectedHash != null && !expectedHash.equals(compiled.getString("sha256")))
            return getString(R.string.compiler_changed);
        return deploySelected(compiled);
    }

    private void addScriptActions() {
        if (documentId == null || document != null)
            action(Deployment, R.string.deploy_selected, () -> {
                if (document != null) {
                    return deployDocument(null);
                }
                if (importedArtifact == null) return getString(R.string.choose_bundle_first);
                return deploySelected(new Bundle(importedArtifact));
            });
        if (io.github.xiaotong6666.meowscope.BuildConfig.DEBUG && documentId == null)
            action(Deployment, R.string.deploy_example, () -> {
                if (!"io.github.xiaotong6666.meowscope.testtarget"
                        .equals(selected().getString("package"))) return getString(R.string.example_target_only);
                Bundle artifact;
                try (var in = getAssets().open("deployment-hook.dexs")) {
                    artifact = ControlState.get(this).stage(in);
                }
                return deploySelected(artifact);
            });
        action(Session, R.string.stop_script, () -> stopLatest(true));
        action(Session, R.string.stop_session, () -> stopLatest(false));
        action(Session, R.string.end_process, () -> {
            String instance = selected().getString("instance");
            rememberProcessExit(instance);
            return display(ControlState.get(this).terminateTarget(instance));
        });
        action(Session, R.string.check_exit, () -> {
            String instance = storage().getString("processExitInstance", null);
            return instance == null
                    ? getString(R.string.exit_not_requested)
                    : display(ControlState.get(this).processExitResult(instance));
        });
        action(Startup, R.string.check_startup, () -> {
            Bundle configuration = ControlState.get(this).startupProfiles();
            if (!"OK".equals(configuration.getString("code"))) return getString(R.string.startup_unconfirmed);
            StringBuilder text = new StringBuilder();
            for (StartupProfile p : profiles())
                if (p.scriptId.equals(scriptInput))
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
        action(Startup, R.string.disable_startup, () -> disableMatchingStartup(true));
        action(Session, R.string.take_over, () -> {
            Bundle query = selected();
            query.putString("scriptId", scriptInput);
            Bundle response = ControlState.get(this).route("current", query);
            if ("OK".equals(response.getString("code")) && response.getString("sessionId") != null)
                rememberLatest(response, response);
            return display(response);
        });
        action(Session, R.string.check_script, () -> {
            if (pending != null) {
                Bundle query = new Bundle(pending);
                Bundle response = ControlState.get(this).route("result", query);
                acceptResponse(response, query);
                return display(response);
            }
            if (latest == null || latest.getString("sessionId") == null) return getString(R.string.no_current_script);
            return display(ControlState.get(this).route("status", new Bundle(latest)));
        });
        action(Session, R.string.stop_waiting, () -> {
            if (pending == null) return getString(R.string.no_pending_request);
            clearPendingTracking();
            return getString(R.string.waiting_cleared);
        });
        action(Inspection, R.string.native_capabilities, () -> {
            Bundle response = ControlState.get(this).route("describe", selected());
            if (!"OK".equals(response.getString("code"))) return display(response);
            int api = response.getInt("lspNativeApi");
            return getString(R.string.native_info, api == 0 ? getString(R.string.native_lazy) : Integer.toString(api));
        });
        action(Inspection, R.string.read_target_logs, () -> {
            Bundle query = selected();
            query.putInt("limit", 16);
            query.putLong("cursor", 0);
            Bundle response = ControlState.get(this).route("logs", query);
            if (!"OK".equals(response.getString("code"))) return display(response);
            StringBuilder lines = new StringBuilder();
            for (Bundle line : response.<Bundle>getParcelableArrayList("lines"))
                lines.append(line.getString("text")).append('\n');
            return lines.length() == 0 ? getString(R.string.no_logs) : lines.toString();
        });
        action(Reload, R.string.reload_all, () -> {
            Bundle response = ControlState.get(this).reloadFramework(selected().getString("instance"), new Bundle());
            reloadRequest = response.getString("request");
            return display(response);
        });
        action(Reload, R.string.check_reload, () -> {
            if (reloadRequest == null) return getString(R.string.reload_not_requested);
            Bundle response = ControlState.get(this).reloadFrameworkResult(reloadRequest);
            return display(response)
                    + ("SUCCEEDED".equals(response.getString("code"))
                            ? "\n" + getString(R.string.refresh_takeover)
                            : "");
        });
    }

    private String stopLatest(boolean disableFuture) throws Exception {
        String disabled = disableFuture ? disableMatchingStartup() : getString(R.string.stop_session_only);
        Bundle session = latest;
        if (pending != null) {
            if (!"DEPLOY".equals(pending.getString("action"))) return getString(R.string.stop_unconfirmed);
            if (pending.getString("sessionId") == null) return getString(R.string.session_id_pending);
            session = new Bundle(pending);
        }
        if (session == null || session.getString("sessionId") == null)
            return disabled + "\n" + getString(R.string.no_current_script);
        Bundle command = command(
                "STOP", session.getString("instance"), session.getString("scriptId"), session.getLong("generation"));
        command.putString("sessionId", session.getString("sessionId"));
        rememberPending(command);
        Bundle response = await(command);
        acceptResponse(response, command);
        if ("STALE_SESSION".equals(response.getString("code")))
            response = ControlState.get(this).route("status", new Bundle(session));
        return disabled + "\n" + display(response);
    }

    private String deploySelected(Bundle artifact) throws Exception {
        if (pending != null) return getString(R.string.previous_action_pending);
        scriptId(scriptInput);
        Bundle target = startupMode && !terminateAfterDeploy ? selection : selected();
        String pkg = startupMode ? startupPackage() : target.getString("package");
        String process = startupMode ? startupProcessName() : target.getString("process");
        String instance = target == null ? "startup" : target.getString("instance");
        var prefs = storage();
        String key = "highWater." + instance + "." + scriptInput;
        long highWater = prefs.getLong(key, 0);
        // Preserve the oldest per-instance generation fence when upgrading to per-script storage.
        highWater = Math.max(highWater, prefs.getLong("highWater." + instance, 0));
        List<StartupProfile> configured = profiles();
        for (StartupProfile p : configured)
            if (p.packageName.equals(pkg)
                    && p.scriptId.equals(scriptInput)
                    && (p.processName.equals("*") || process.equals("*") || p.processName.equals(process)))
                highWater = Math.max(highWater, p.generation);
        if (target != null && pkg.equals(target.getString("package"))) {
            Bundle query = new Bundle(target);
            query.putString("scriptId", scriptInput);
            Bundle current = ControlState.get(this).route("current", query);
            if (Arrays.asList("OK", "UNKNOWN_SESSION").contains(current.getString("code")))
                highWater = Math.max(highWater, current.getLong("highWater", current.getLong("generation")));
            else if (!startupMode && !"WAITING_FOR_TARGET".equals(current.getString("code"))) return display(current);
            // Frozen targets can still accept a queued DEPLOY. Its identity is persisted as before;
            // activation admission rejects a stale/conflicting optimistic generation on the target.
        }
        if (highWater == Long.MAX_VALUE) throw new IllegalStateException(getString(R.string.generation_limit));
        long generation = highWater + 1;
        if (!prefs.edit()
                .putLong(key, generation)
                .putString("selectedScriptId", scriptInput)
                .commit()) throw new IllegalStateException(getString(R.string.save_version_failed));
        if (startupMode) {
            Bundle configuration = startupCommand(pkg, process, generation, stageInput, artifact);
            if (terminateAfterDeploy) {
                rememberProcessExit(instance);
                return display(ControlState.get(this).armStartupAndTerminate(instance, configuration));
            }
            return display(ControlState.get(this).armStartup(configuration));
        }
        String future = "";
        for (StartupProfile p : configured)
            if (p.matches(pkg, process) && p.scriptId.equals(scriptInput)) {
                Bundle armed = ControlState.get(this)
                        .armStartup(startupCommand(p.packageName, p.processName, generation, p.stage, artifact));
                if (!"ARMED".equals(armed.getString("code"))) return display(armed);
                future = getString(R.string.startup_updated, generation);
            }
        Bundle command = command("DEPLOY", instance, scriptInput, generation);
        command.putAll(artifact);
        rememberPending(command);
        Bundle response = await(command);
        acceptResponse(response, command);
        return future + display(response);
    }

    private List<StartupProfile> profiles() {
        return StartupProfile.decode(ControlState.get(this).startupProfiles().getString("profiles"));
    }

    private String startupPackage() {
        String pkg = packageInput;
        if ((pkg == null || pkg.isEmpty()) && selection != null) pkg = selection.getString("package");
        if (pkg == null || pkg.isEmpty()) throw new IllegalStateException(getString(R.string.enter_package_or_target));
        return pkg;
    }

    private String startupProcessName() {
        return processInput == null || processInput.isEmpty() ? startupPackage() : processInput;
    }

    private Bundle startupCommand(
            String pkg, String process, long generation, StartupProfile.Stage stage, Bundle artifact) {
        Bundle config = new Bundle(artifact);
        config.putInt("startupSdk", 1);
        config.putString("package", pkg);
        config.putString("process", process);
        config.putString("scriptId", scriptInput);
        config.putLong("generation", generation);
        config.putString("stage", stage.name());
        return config;
    }

    private String disableMatchingStartup() throws Exception {
        return disableMatchingStartup(false);
    }

    private String disableMatchingStartup(boolean retry) throws Exception {
        List<StartupProfile> configured = profiles();
        if (configured.stream().noneMatch(p -> p.scriptId.equals(scriptInput))) {
            if (!retry) return getString(R.string.no_active_startup);
            if (selection == null && (packageInput == null || packageInput.isEmpty()))
                return getString(R.string.no_active_startup);
            return ControlState.get(this)
                    .disableStartup(startupPackage(), startupProcessName(), scriptInput)
                    .getString("message");
        }
        String pkg = startupPackage();
        StringBuilder text = new StringBuilder();
        for (StartupProfile p : configured)
            if (p.packageName.equals(pkg) && p.scriptId.equals(scriptInput))
                text.append(ControlState.get(this)
                                .disableStartup(pkg, p.processName, scriptInput)
                                .getString("message"))
                        .append('\n');
        return text.length() == 0 ? getString(R.string.no_active_startup) : text.toString();
    }

    private void rememberPending(Bundle command) {
        Bundle copy = new Bundle();
        var edit = storage().edit();
        for (String key : new String[] {"instance", "requestId", "scriptId", "action"}) {
            String value = command.getString(key);
            copy.putString(key, value);
            edit.putString("pending." + key, value);
        }
        copy.putLong("generation", command.getLong("generation"));
        edit.putLong("pending.generation", command.getLong("generation"));
        if (command.getString("sessionId") != null) {
            copy.putString("sessionId", command.getString("sessionId"));
            edit.putString("pending.sessionId", command.getString("sessionId"));
        } else edit.remove("pending.sessionId");
        pending = copy;
        if (!edit.commit()) throw new IllegalStateException(getString(R.string.save_request_failed));
    }

    private void acceptResponse(Bundle response, Bundle command) {
        String code = response.getString("code");
        boolean confirmed = response.getBoolean("remoteConfirmed");
        if (confirmed
                && "DEPLOY".equals(command.getString("action"))
                && response.getString("sessionId") != null
                && ("OK".equals(code) || "RUNNING".equals(code))) {
            if (!command.getString("instance").equals(response.getString("instance"))
                    || !command.getString("scriptId").equals(response.getString("scriptId"))
                    || command.getLong("generation") != response.getLong("generation"))
                throw new IllegalStateException(getString(R.string.pending_session_mismatch));
            token(response.getString("sessionId"));
            if ("OK".equals(code) && "ACTIVE".equals(response.getString("state"))) rememberLatest(response, command);
            else if (pending != null && pending.getString("sessionId") == null) {
                pending.putString("sessionId", response.getString("sessionId"));
                if (!storage()
                        .edit()
                        .putString("pending.sessionId", response.getString("sessionId"))
                        .commit()) throw new IllegalStateException(getString(R.string.save_pending_session_failed));
            }
        }
        // A broker timeout/offline response cannot prove whether the original command executed.
        if (confirmed
                && Arrays.asList(
                                "OK",
                                "DEPLOY_FAILED",
                                "INVALID_BUNDLE",
                                "STALE_SESSION",
                                "BAD_REQUEST",
                                "EXPIRED",
                                "BUSY",
                                "REVOKED",
                                "REQUEST_CONFLICT",
                                "LOADER_MISMATCH")
                        .contains(code)) {
            clearPendingTracking();
        }
    }

    private void clearPendingTracking() {
        pending = null;
        var edit = storage().edit();
        for (String key : new String[] {"instance", "requestId", "scriptId", "action", "generation", "sessionId"})
            edit.remove("pending." + key);
        if (!edit.commit()) throw new IllegalStateException(getString(R.string.save_request_state_failed));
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
                // Reading and every source descriptor have finished before durable selection publication.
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

    private void rememberLatest(Bundle response, Bundle command) {
        if (!command.getString("instance").equals(response.getString("instance"))
                || !command.getString("scriptId").equals(response.getString("scriptId"))
                || command.getLong("generation") != response.getLong("generation"))
            throw new IllegalStateException(getString(R.string.session_mismatch));
        token(response.getString("sessionId"));
        Bundle session = new Bundle();
        session.putString("instance", command.getString("instance"));
        session.putString("scriptId", command.getString("scriptId"));
        session.putLong("generation", command.getLong("generation"));
        session.putString("sessionId", response.getString("sessionId"));
        // Retain the exact live identity even if durable storage fails after deployment succeeded.
        latest = session;
        if (!storage()
                .edit()
                .putString("latest.instance", session.getString("instance"))
                .putString("latest.scriptId", session.getString("scriptId"))
                .putLong("latest.generation", session.getLong("generation"))
                .putString("latest.sessionId", session.getString("sessionId"))
                .commit()) throw new IllegalStateException(getString(R.string.save_session_failed));
    }

    private Bundle selected() {
        if (selection == null) throw new IllegalStateException(getString(R.string.select_target_first));
        return new Bundle(selection);
    }

    private String display(Bundle response) {
        String code = response.getString("code");
        if (response.getBoolean("startupArmed")) {
            Bundle exit = new Bundle(response);
            exit.remove("startupArmed");
            return getString(R.string.startup_published, response.getLong("generation"), response.getLong("revision"))
                    + "\n" + display(exit);
        }
        if ("PROCESS_EXITED".equals(code)) return getString(R.string.process_exited, response.getInt("pid"));
        if ("EXIT_PENDING".equals(code) || "EXIT_UNCONFIRMED".equals(code)) return response.getString("message");
        if ("ARMED".equals(code))
            return getString(R.string.startup_armed, response.getLong("generation"), response.getLong("revision"));
        if ("APPROVED".equals(code)) return getString(R.string.scope_granted);
        if ("DENIED".equals(code)) return getString(R.string.scope_denied);
        if ("OK".equals(code)) {
            if (!response.containsKey("state")) return getString(R.string.action_done);
            String text = getString(
                    R.string.script_state_detail,
                    getString(R.string.script_state, response.getString("state")),
                    response.getLong("generation"),
                    getString(response.getBoolean("complete") ? R.string.yes : R.string.no),
                    response.getInt("retiring"));
            if (response.getLong("failureCount") > 0)
                text += "\n"
                        + getString(
                                R.string.script_failures,
                                response.getLong("failureCount"),
                                response.getString("failurePhase", ""),
                                response.getString("message", ""));
            return text;
        }
        if ("WAITING_FOR_TARGET".equals(code)) return getString(R.string.waiting_for_target);
        if ("REVOKE_PENDING".equals(code)) return getString(R.string.revocation_pending);
        if ("QUEUED".equals(code) || "RUNNING".equals(code)) return getString(R.string.target_busy);
        return getString(R.string.action_incomplete, code, response.getString("message", ""));
    }

    private void rememberProcessExit(String instance) {
        if (!storage().edit().putString("processExitInstance", instance).commit())
            throw new IllegalStateException(getString(R.string.save_exit_failed));
    }

    private Bundle await(Bundle command) throws Exception {
        var state = ControlState.get(this);
        Bundle result = state.route("submit", command);
        for (int i = 0; i < 100 && Arrays.asList("QUEUED", "RUNNING").contains(result.getString("code")); i++) {
            if ("RUNNING".equals(result.getString("code"))) acceptResponse(result, command);
            Thread.sleep(100);
            result = state.route("result", command);
        }
        return result;
    }

    @Override
    public void onSaveInstanceState(Bundle saved) {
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
