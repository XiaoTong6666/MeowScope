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

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.content.Context;
import android.os.Bundle;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary;
import io.github.xiaotong6666.meowscope.protocol.*;
import java.io.InputStream;
import java.util.*;

/** One control screen or editor run. Both use the same persistent command and session identities. */
public final class Deployment {
    private final Context context;
    private final String documentId;
    String scriptInput, packageInput;

    public Deployment(Context context, String documentId) {
        this.context = context.getApplicationContext();
        this.documentId = documentId;
        restoreState(storage());
    }

    android.content.SharedPreferences storage() {
        return documentId == null
                ? context.getSharedPreferences("ui-control", 0)
                : ScriptLibrary.get(context).deploymentState(documentId);
    }

    Bundle pending, latest, selection;
    boolean startupMode, terminateAfterDeploy;
    String processInput;
    StartupProfile.Stage stageInput;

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
        if (storage.contains("pending.requestId")) {
            pending = new Bundle();
            for (String key : new String[] {"instance", "requestId", "scriptId", "action"})
                pending.putString(key, storage.getString("pending." + key, null));
            pending.putLong("generation", storage.getLong("pending.generation", 0));
            if (storage.contains("pending.sessionId"))
                pending.putString("sessionId", storage.getString("pending.sessionId", null));
        }
    }

    public String runEditorBuild(String instance, String expectedHash) throws Exception {
        scriptInput = ScriptLibrary.get(context).scriptId(documentId);
        if (latest == null
                || !Objects.equals(instance, latest.getString("instance"))
                || !scriptInput.equals(latest.getString("scriptId"))) return context.getString(R.string.run_select);
        for (Bundle target : ControlState.get(context).inventory().<Bundle>getParcelableArrayList("targets")) {
            if (instance.equals(target.getString("instance"))) {
                selection = target;
                return deployDocument(expectedHash);
            }
        }
        return context.getString(R.string.run_select);
    }

    String deployDocument(String expectedHash) throws Exception {
        if (pending != null) return context.getString(R.string.previous_unconfirmed);
        // Save navigation before staging: deletion can race the first remote deployment.
        ScriptLibrary.get(context).rememberDeployment(documentId);
        Bundle compiled;
        try (InputStream input = ScriptLibrary.get(context).openCompiled(documentId)) {
            compiled = ControlState.get(context).stage(input);
        }
        if (expectedHash != null && !expectedHash.equals(compiled.getString("sha256")))
            return context.getString(R.string.compiler_changed);
        return deploySelected(compiled);
    }

    String stopLatest(boolean disableFuture) throws Exception {
        String disabled = disableFuture ? disableMatchingStartup() : context.getString(R.string.stop_session_only);
        Bundle session = latest;
        if (pending != null) {
            if (!"DEPLOY".equals(pending.getString("action"))) return context.getString(R.string.stop_unconfirmed);
            if (pending.getString("sessionId") == null) return context.getString(R.string.session_id_pending);
            session = new Bundle(pending);
        }
        if (session == null || session.getString("sessionId") == null)
            return disabled + "\n" + context.getString(R.string.no_current_script);
        Bundle command = command(
                "STOP", session.getString("instance"), session.getString("scriptId"), session.getLong("generation"));
        command.putString("sessionId", session.getString("sessionId"));
        rememberPending(command);
        Bundle response = await(command);
        acceptResponse(response, command);
        if ("STALE_SESSION".equals(response.getString("code")))
            response = ControlState.get(context).route("status", new Bundle(session));
        return disabled + "\n" + display(response);
    }

    String deploySelected(Bundle artifact) throws Exception {
        if (pending != null) return context.getString(R.string.previous_action_pending);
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
            Bundle current = ControlState.get(context).route("current", query);
            if (Arrays.asList("OK", "UNKNOWN_SESSION").contains(current.getString("code")))
                highWater = Math.max(highWater, current.getLong("highWater", current.getLong("generation")));
            else if (!startupMode && !"WAITING_FOR_TARGET".equals(current.getString("code"))) return display(current);
            // Frozen targets can still accept a queued DEPLOY. Its identity is persisted as before;
            // activation admission rejects a stale/conflicting optimistic generation on the target.
        }
        if (highWater == Long.MAX_VALUE) throw new IllegalStateException(context.getString(R.string.generation_limit));
        long generation = highWater + 1;
        if (!prefs.edit()
                .putLong(key, generation)
                .putString("selectedScriptId", scriptInput)
                .commit()) throw new IllegalStateException(context.getString(R.string.save_version_failed));
        if (startupMode) {
            Bundle configuration = startupCommand(pkg, process, generation, stageInput, artifact);
            if (terminateAfterDeploy) {
                rememberProcessExit(instance);
                return display(ControlState.get(context).armStartupAndTerminate(instance, configuration));
            }
            return display(ControlState.get(context).armStartup(configuration));
        }
        String future = "";
        for (StartupProfile p : configured)
            if (p.matches(pkg, process) && p.scriptId.equals(scriptInput)) {
                Bundle armed = ControlState.get(context)
                        .armStartup(startupCommand(p.packageName, p.processName, generation, p.stage, artifact));
                if (!"ARMED".equals(armed.getString("code"))) return display(armed);
                future = context.getString(R.string.startup_updated, generation);
            }
        Bundle command = command("DEPLOY", instance, scriptInput, generation);
        command.putAll(artifact);
        rememberPending(command);
        Bundle response = await(command);
        acceptResponse(response, command);
        return future + display(response);
    }

    List<StartupProfile> profiles() {
        return StartupProfile.decode(ControlState.get(context).startupProfiles().getString("profiles"));
    }

    private String startupPackage() {
        String pkg = packageInput;
        if ((pkg == null || pkg.isEmpty()) && selection != null) pkg = selection.getString("package");
        if (pkg == null || pkg.isEmpty())
            throw new IllegalStateException(context.getString(R.string.enter_package_or_target));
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

    String disableMatchingStartup() throws Exception {
        return disableMatchingStartup(false);
    }

    String disableMatchingStartup(boolean retry) throws Exception {
        List<StartupProfile> configured = profiles();
        if (configured.stream().noneMatch(p -> p.scriptId.equals(scriptInput))) {
            if (!retry) return context.getString(R.string.no_active_startup);
            if (selection == null && (packageInput == null || packageInput.isEmpty()))
                return context.getString(R.string.no_active_startup);
            return ControlState.get(context)
                    .disableStartup(startupPackage(), startupProcessName(), scriptInput)
                    .getString("message");
        }
        String pkg = startupPackage();
        StringBuilder text = new StringBuilder();
        for (StartupProfile p : configured)
            if (p.packageName.equals(pkg) && p.scriptId.equals(scriptInput))
                text.append(ControlState.get(context)
                                .disableStartup(pkg, p.processName, scriptInput)
                                .getString("message"))
                        .append('\n');
        return text.length() == 0 ? context.getString(R.string.no_active_startup) : text.toString();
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
        if (!edit.commit()) throw new IllegalStateException(context.getString(R.string.save_request_failed));
    }

    void acceptResponse(Bundle response, Bundle command) {
        String code = response.getString("code");
        boolean confirmed = response.getBoolean("remoteConfirmed");
        if (confirmed
                && "DEPLOY".equals(command.getString("action"))
                && response.getString("sessionId") != null
                && ("OK".equals(code) || "RUNNING".equals(code))) {
            if (!command.getString("instance").equals(response.getString("instance"))
                    || !command.getString("scriptId").equals(response.getString("scriptId"))
                    || command.getLong("generation") != response.getLong("generation"))
                throw new IllegalStateException(context.getString(R.string.pending_session_mismatch));
            token(response.getString("sessionId"));
            if ("OK".equals(code) && "ACTIVE".equals(response.getString("state"))) rememberLatest(response, command);
            else if (pending != null && pending.getString("sessionId") == null) {
                pending.putString("sessionId", response.getString("sessionId"));
                if (!storage()
                        .edit()
                        .putString("pending.sessionId", response.getString("sessionId"))
                        .commit())
                    throw new IllegalStateException(context.getString(R.string.save_pending_session_failed));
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

    void clearPendingTracking() {
        pending = null;
        var edit = storage().edit();
        for (String key : new String[] {"instance", "requestId", "scriptId", "action", "generation", "sessionId"})
            edit.remove("pending." + key);
        if (!edit.commit()) throw new IllegalStateException(context.getString(R.string.save_request_state_failed));
    }

    void rememberLatest(Bundle response, Bundle command) {
        if (!command.getString("instance").equals(response.getString("instance"))
                || !command.getString("scriptId").equals(response.getString("scriptId"))
                || command.getLong("generation") != response.getLong("generation"))
            throw new IllegalStateException(context.getString(R.string.session_mismatch));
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
                .commit()) throw new IllegalStateException(context.getString(R.string.save_session_failed));
    }

    Bundle selected() {
        if (selection == null) throw new IllegalStateException(context.getString(R.string.select_target_first));
        return new Bundle(selection);
    }

    String display(Bundle response) {
        String code = response.getString("code");
        if (response.getBoolean("startupArmed")) {
            Bundle exit = new Bundle(response);
            exit.remove("startupArmed");
            return context.getString(
                            R.string.startup_published, response.getLong("generation"), response.getLong("revision"))
                    + "\n" + display(exit);
        }
        if ("PROCESS_EXITED".equals(code)) return context.getString(R.string.process_exited, response.getInt("pid"));
        if ("EXIT_PENDING".equals(code) || "EXIT_UNCONFIRMED".equals(code)) return response.getString("message");
        if ("ARMED".equals(code))
            return context.getString(
                    R.string.startup_armed, response.getLong("generation"), response.getLong("revision"));
        if ("APPROVED".equals(code)) return context.getString(R.string.scope_granted);
        if ("DENIED".equals(code)) return context.getString(R.string.scope_denied);
        if ("OK".equals(code)) {
            if (!response.containsKey("state")) return context.getString(R.string.action_done);
            String text = context.getString(
                    R.string.script_state_detail,
                    context.getString(R.string.script_state, response.getString("state")),
                    response.getLong("generation"),
                    context.getString(response.getBoolean("complete") ? R.string.yes : R.string.no),
                    response.getInt("retiring"));
            if (response.getLong("failureCount") > 0)
                text += "\n"
                        + context.getString(
                                R.string.script_failures,
                                response.getLong("failureCount"),
                                response.getString("failurePhase", ""),
                                response.getString("message", ""));
            return text;
        }
        if ("WAITING_FOR_TARGET".equals(code)) return context.getString(R.string.waiting_for_target);
        if ("REVOKE_PENDING".equals(code)) return context.getString(R.string.revocation_pending);
        if ("QUEUED".equals(code) || "RUNNING".equals(code)) return context.getString(R.string.target_busy);
        return context.getString(R.string.action_incomplete, code, response.getString("message", ""));
    }

    void rememberProcessExit(String instance) {
        if (!storage().edit().putString("processExitInstance", instance).commit())
            throw new IllegalStateException(context.getString(R.string.save_exit_failed));
    }

    private Bundle await(Bundle command) throws Exception {
        var state = ControlState.get(context);
        Bundle result = state.route("submit", command);
        for (int i = 0; i < 100 && Arrays.asList("QUEUED", "RUNNING").contains(result.getString("code")); i++) {
            if ("RUNNING".equals(result.getString("code"))) acceptResponse(result, command);
            Thread.sleep(100);
            result = state.route("result", command);
        }
        return result;
    }
}
