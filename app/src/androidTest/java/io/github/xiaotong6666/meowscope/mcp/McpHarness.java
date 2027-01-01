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

package io.github.xiaotong6666.meowscope.mcp;

import android.app.*;
import android.content.*;
import android.os.*;
import android.util.AtomicFile;
import android.view.View;
import io.github.libxposed.service.XposedService;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import io.github.xiaotong6666.meowscope.control.ControlState;
import io.github.xiaotong6666.meowscope.editor.CompilationManager;
import io.github.xiaotong6666.meowscope.editor.ScriptEditorActivity;
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary;
import io.github.xiaotong6666.meowscope.protocol.ArtifactFile;
import io.github.xiaotong6666.meowscope.protocol.StartupProfile;
import io.github.xiaotong6666.meowscope.ui.ComposeUi;
import io.github.xiaotong6666.meowscope.ui.UiNavigation;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/** Coordinates local document/compiler acceptance with an external official MCP client. */
public final class McpHarness {
    private final Instrumentation instrumentation;
    private final Context context;
    private final List<String> documents = new ArrayList<>();
    private final List<String> uploads = new ArrayList<>();
    private final Set<String> existingUploads = new HashSet<>();
    private boolean fixtures;
    private JSONObject importedSelection;
    private int checks;
    private Activity activity;
    private ScriptEditorActivity editor;
    private String editingId, localSource;
    private boolean ownsService;

    private McpHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
    }

    public static Bundle run(Instrumentation instrumentation, Bundle arguments) throws Exception {
        return new McpHarness(instrumentation).execute(arguments);
    }

    public static Bundle packageControl(Instrumentation instrumentation, Bundle arguments) throws Exception {
        return new McpHarness(instrumentation)
                .packageControl(Boolean.parseBoolean(arguments.getString("rootPackageControl", "false")));
    }

    private Bundle packageControl(boolean root) throws Exception {
        String pkg = "io.github.xiaotong6666.meowscope.secondary";
        check(service(context).getScope().contains(pkg), "Secondary fixture must already be in scope");
        check(McpService.snapshot().state() == McpService.State.STOPPED, "Stop MCP before package acceptance");
        JSONArray evidence = new JSONArray();
        try {
            foreground();
            int port;
            try (ServerSocket socket = new ServerSocket(0)) {
                port = socket.getLocalPort();
            }
            start(port);
            waitState(McpService.State.RUNNING);
            JSONObject selector = new JSONObject().put("package", pkg);
            wireTool("target_launch", new JSONObject().put("package", "invalid/package"), true);
            wireTool("target_stop_package", new JSONObject().put("package", context.getPackageName()), true);
            JSONObject launched = wireTool("target_launch", selector, false);
            evidence.put(launched);
            check(
                    launched.getString("backend").equals(root ? "ROOT" : "ANDROID"),
                    "Unexpected launch backend: " + launched);
            JSONObject original = awaitPackageProcess(pkg, null, false);
            Bundle worker = context.getContentResolver()
                    .call(android.net.Uri.parse("content://" + pkg + ".observe"), "process", "ordinary", null);
            check(worker != null, "Worker fixture did not return a binder");
            IBinder binder = worker.getBinder("endpoint");
            check(binder != null && binder.isBinderAlive(), "Worker fixture binder unavailable");
            java.util.concurrent.CountDownLatch death = new java.util.concurrent.CountDownLatch(1);
            IBinder.DeathRecipient observer = death::countDown;
            binder.linkToDeath(observer, 0);
            try {
                awaitPackageProcess(pkg, null, true);
                JSONObject stopped = wireTool("target_stop_package", selector, false);
                evidence.put(stopped);
                check(
                        stopped.getString("backend").equals(root ? "ROOT" : "LSP"),
                        "Unexpected stop backend: " + stopped);
                check(stopped.getBoolean("stopped") == root, "Wrong Android stopped state: " + stopped);
                check(death.await(6, java.util.concurrent.TimeUnit.SECONDS), "Original worker did not die");
                if (!root) {
                    JSONArray receipts = stopped.getJSONArray("processes");
                    check(receipts.length() >= 2, "LSP fallback did not capture both fixture processes");
                    for (int i = 0; i < receipts.length(); i++) {
                        JSONObject receipt = receipts.getJSONObject(i);
                        JSONObject confirmed = wireTool(
                                "target_exit_result",
                                new JSONObject().put("instance", receipt.getString("instance")),
                                false);
                        check(
                                "PROCESS_EXITED".equals(confirmed.getString("code")),
                                "Missing exact process death: " + confirmed);
                    }
                }
            } finally {
                try {
                    binder.unlinkToDeath(observer, 0);
                } catch (NoSuchElementException ignored) {
                }
            }
            JSONObject state = wireTool("target_package_status", selector, false);
            check(state.getBoolean("stopped") == root, "Package status disagrees with stop receipt");
            if (root) {
                JSONObject repeated = wireTool("target_stop_package", selector, false);
                check(repeated.getBoolean("stopped"), "Repeated force-stop cleared stopped state");
            }
            foreground();
            evidence.put(wireTool("target_launch", selector, false));
            JSONObject restarted = awaitPackageProcess(pkg, original.getString("instance"), false);
            check(restarted.getInt("pid") != original.getInt("pid"), "Launch reused the terminated process");
            check(
                    !wireTool("target_package_status", selector, false).getBoolean("stopped"),
                    "Launch did not clear stopped state");
            evidence.put(wireTool("target_stop_package", selector, false));
            Bundle result = new Bundle();
            result.putString("stream", "MCP PACKAGE PASS checks=" + checks + " root=" + root + " evidence=" + evidence);
            return result;
        } finally {
            if (ownsService) {
                context.startService(new Intent(context, McpService.class).setAction(McpService.STOP));
                waitState(McpService.State.STOPPED);
            }
            if (activity != null) instrumentation.runOnMainSync(activity::finish);
        }
    }

    private void foreground() throws Exception {
        Activity previous = activity;
        if (focused(previous)) return;
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(McpActivity.class.getName(), null, false);
        try {
            context.startActivity(new Intent(context, McpActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            activity = monitor.waitForActivityWithTimeout(1000);
            long deadline = SystemClock.elapsedRealtime() + 4000;
            while (activity == null && !focused(previous) && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50);
            if (activity == null && focused(previous)) activity = previous;
            check(activity != null, "Controller UI was not foregrounded");
            if (previous != null && previous != activity) instrumentation.runOnMainSync(previous::finish);
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private boolean focused(Activity candidate) {
        if (candidate == null) return false;
        AtomicBoolean focused = new AtomicBoolean();
        instrumentation.runOnMainSync(() -> focused.set(!candidate.isDestroyed()
                && !candidate.isFinishing()
                && candidate.getWindow().getDecorView().hasWindowFocus()));
        return focused.get();
    }

    private JSONObject awaitPackageProcess(String pkg, String previous, boolean worker) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        do {
            JSONArray processes = wireTool("target_package_status", new JSONObject().put("package", pkg), false)
                    .getJSONArray("processes");
            for (int i = 0; i < processes.length(); i++) {
                JSONObject process = processes.getJSONObject(i);
                if ((pkg + (worker ? ":worker" : "")).equals(process.getString("process"))
                        && !process.getString("instance").equals(previous)) return process;
            }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Fixture process did not register after launch");
    }

    private JSONObject wireTool(String tool, JSONObject arguments, boolean error) throws Exception {
        var listener = McpService.snapshot();
        HttpURLConnection connection =
                (HttpURLConnection) new URL("http://127.0.0.1:" + listener.port() + "/mcp").openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(15000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Authorization", "Bearer " + listener.token());
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "application/json, text/event-stream");
        connection.setRequestProperty("MCP-Protocol-Version", "2025-03-26");
        JSONObject request = new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "tools/call")
                .put("params", new JSONObject().put("name", tool).put("arguments", arguments));
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(request.toString().getBytes(StandardCharsets.UTF_8));
            }
            check(connection.getResponseCode() == 200, "MCP transport rejected " + tool);
            JSONObject envelope;
            try (InputStream input = connection.getInputStream()) {
                envelope = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            JSONObject result = envelope.getJSONObject("result");
            check(result.optBoolean("isError") == error, "MCP result for " + tool + ": " + result);
            return result.getJSONObject("structuredContent");
        } finally {
            connection.disconnect();
        }
    }

    public static Bundle cleanup(Instrumentation instrumentation, Bundle arguments) throws Exception {
        String run = arguments.getString("mcpRun", "");
        Context context = instrumentation.getTargetContext();
        ScriptLibrary.get(context).validateId(run);
        File receipt = new File(context.getCacheDir(), "mcp-" + run + ".json");
        int deleted = 0;
        if (receipt.exists()) {
            JSONObject data = new JSONObject(new String(Files.readAllBytes(receipt.toPath()), StandardCharsets.UTF_8));
            JSONArray ids = data.getJSONArray("documents");
            List<String> documents = new ArrayList<>(), uploads = new ArrayList<>();
            for (int i = 0; i < ids.length(); i++) documents.add(ids.getString(i));
            JSONArray owned = data.optJSONArray("uploads");
            if (owned != null) for (int i = 0; i < owned.length(); i++) uploads.add(owned.getString(i));
            restoreImportedSelection(context, data.optJSONObject("importSelection"));
            if (data.optBoolean("fixtures")) cleanupFixtures(context, documents, uploads);
            for (int i = 0; i < ids.length(); i++) {
                ScriptLibrary.get(context).delete(ids.getString(i));
                forgetDocument(context, ids.getString(i));
                deleted++;
            }
            Files.delete(receipt.toPath());
        }
        Files.deleteIfExists(new File(context.getCacheDir(), "mcp-" + run + ".command").toPath());
        Bundle result = new Bundle();
        result.putString("stream", "MCP CLEANUP deleted=" + deleted);
        return result;
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private Bundle execute(Bundle arguments) throws Exception {
        String run = arguments.getString("mcpRun", "");
        check(run.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "Invalid MCP fixture identity");
        File ready = new File(context.getCacheDir(), "mcp-" + run + ".json");
        File command = new File(context.getCacheDir(), "mcp-" + run + ".command");
        var initial = McpService.snapshot().state();
        check(initial == McpService.State.STOPPED || initial == McpService.State.FAILED, "MCP already enabled");
        var library = ScriptLibrary.get(context);
        try {
            fixtures = Boolean.parseBoolean(arguments.getString("mcpFixtures", "false"));
            if (fixtures) {
                importedSelection = new JSONObject();
                for (var item :
                        context.getSharedPreferences("ui-control", 0).getAll().entrySet())
                    if (item.getKey().startsWith("import.")) importedSelection.put(item.getKey(), item.getValue());
                existingUploads.addAll(Arrays.asList(service(context).listRemoteFiles()));
            }
            for (var language : ScriptCompiler.Language.values()) {
                var document = library.create(language);
                documents.add(document.id);
            }
            var document = library.load(documents.get(0));
            String source = "package scripts;\n// MCP fixture 🐱\npublic final class Main {}\n";
            library.save(document.id, "MCP HTTP fixture", document.entry, source);
            publish(ready, "preparing", source);
            Instrumentation.ActivityMonitor monitor =
                    instrumentation.addMonitor(McpActivity.class.getName(), null, false);
            try {
                context.startActivity(new Intent(context, McpActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                activity = monitor.waitForActivityWithTimeout(10_000);
                check(activity != null, "MCP activity did not open; allow the test app to launch on this device");
            } finally {
                instrumentation.removeMonitor(monitor);
            }
            int port;
            try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = occupied.getLocalPort();
                start(port);
                waitState(McpService.State.FAILED);
                check(McpService.snapshot().token().isEmpty(), "Failed startup published credentials");
                check(
                        McpService.snapshot().error().toLowerCase(Locale.ROOT).contains("bind"),
                        "Occupied port did not report a bind failure: "
                                + McpService.snapshot().error());
            }
            start(port);
            waitState(McpService.State.RUNNING);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
                socket.setSoTimeout(5000);
                socket.getOutputStream()
                        .write(("GET /mcp HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                String status = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                        .readLine();
                check(
                        status != null && status.startsWith("HTTP/1.1 401"),
                        "Local HTTP authentication failed: " + status);
            }
            String originalToken = McpService.snapshot().token();
            check(originalToken.length() >= 40, "Missing random access token");
            AtomicBoolean visible = new AtomicBoolean();
            long visibleDeadline = SystemClock.elapsedRealtime() + 5000;
            do {
                instrumentation.runOnMainSync(() -> {
                    var copy = ComposeUi.tag(activity, "mcp-copy");
                    visible.set(copy != null && copy.isEnabled());
                });
                if (!visible.get()) SystemClock.sleep(50);
            } while (!visible.get() && SystemClock.elapsedRealtime() < visibleDeadline);
            check(visible.get(), "Running service missing from UI; unlock the test device");
            publish(ready, "ready", source);
            long deadline = SystemClock.elapsedRealtime() + 900_000;
            boolean finished = false;
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!command.exists()) {
                    SystemClock.sleep(100);
                    continue;
                }
                String action = new String(Files.readAllBytes(command.toPath()), StandardCharsets.UTF_8).trim();
                Files.delete(command.toPath());
                if ("edit".equals(action)) {
                    source += "// revision changed\n";
                    library.save(document.id, "MCP HTTP fixture", document.entry, source);
                    publish(ready, "edited", source);
                } else if (action.startsWith("open-editor:")) {
                    editingId = action.substring(12);
                    check(documents.contains(editingId), "Editor must use an owned document");
                    var editorMonitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
                    try {
                        context.startActivity(new Intent(context, ScriptEditorActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                .putExtra("documentId", editingId));
                        editor = (ScriptEditorActivity) editorMonitor.waitForActivityWithTimeout(10_000);
                        check(editor != null, "Editor did not start");
                    } finally {
                        instrumentation.removeMonitor(editorMonitor);
                    }
                    localSource = library.load(editingId).source + "\n// unsaved UI change\n";
                    new UiNavigation(instrumentation).openEditor(editor);
                    instrumentation.runOnMainSync(() -> ComposeUi.replaceSource(editor, localSource));
                    new UiNavigation(instrumentation).settle();
                    publish(ready, "editor-open", source);
                } else if ("verify-editor".equals(action)) {
                    var remote = library.load(editingId);
                    instrumentation.runOnMainSync(() -> {
                        editor.changed();
                        check(
                                localSource.contentEquals(
                                        ComposeUi.editor(editor).getText()),
                                "Remote refresh overwrote UI buffer");
                        check(
                                button(editor.getWindow().getDecorView(), context.getString(R.string.save_source))
                                        .performClick(),
                                "Save click failed");
                    });
                    check(
                            remote.editRevision().equals(library.load(editingId).editRevision()),
                            "Stale UI save overwrote remote edit");
                    new UiNavigation(instrumentation).settle();
                    instrumentation.runOnMainSync(() -> {
                        // Match the external content, then explicitly reload its saved edit identity.
                        ComposeUi.replaceSource(editor, remote.source);
                    });
                    var navigation = new UiNavigation(instrumentation);
                    navigation.tap(editor, context.getString(R.string.back));
                    navigation.tap(editor, context.getString(R.string.ui_more));
                    navigation.tap(editor, context.getString(R.string.reload_saved_source));
                    navigation.openEditor(editor);
                    instrumentation.runOnMainSync(() -> ComposeUi.replaceSource(
                            editor, ComposeUi.editor(editor).getText() + "\n// saved UI change\n"));
                    new UiNavigation(instrumentation).settle();
                    instrumentation.runOnMainSync(() -> {
                        check(
                                button(editor.getWindow().getDecorView(), context.getString(R.string.save_source))
                                        .performClick(),
                                "Fresh save click failed");
                    });
                    check(
                            library.load(editingId).source.endsWith("// saved UI change\n"),
                            "Editor failed to recover after reload");
                    instrumentation.runOnMainSync(editor::finish);
                    editor = null;
                    publish(ready, "editor-verified", source);
                } else if (action.startsWith("track:")) {
                    String[] ids = action.substring(6).split(",");
                    check(ids.length <= 8, "Too many client fixture documents");
                    for (String id : ids) {
                        library.validateId(id);
                        check(
                                library.list().stream().noneMatch(item -> item.id.equals(id)),
                                "Fixture identity already exists");
                        documents.add(id);
                    }
                    publish(ready, "tracked", source);
                } else if ("verify-builds".equals(action)) {
                    int built = 0;
                    for (String id : documents) {
                        var current = library.load(id);
                        if (!current.compiled()) continue;
                        try (InputStream input = library.openCompiled(id)) {
                            var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
                            check(current.entry.equals(bundle.meta().entryPoint), "Compiled entry mismatch");
                            check(
                                    bundle.nativeLibraries().size() == (current.language.nativeCode() ? 1 : 0),
                                    "Native compiler output mismatch");
                            built++;
                        }
                    }
                    check(built == 4, "Four compiled languages were not published");
                    check(!CompilationManager.get(context).busy(), "Compiler released results before draining");
                    publish(ready, "verified-builds", source);
                } else if (action.startsWith("upload:")) {
                    String digest = action.substring(7);
                    check(digest.matches("[a-f0-9]{64}"), "Invalid fixture artifact identity");
                    check(
                            library.list().stream()
                                    .anyMatch(item -> documents.contains(item.id) && item.artifactHash.equals(digest)),
                            "Upload does not belong to a compiled fixture document");
                    String file = ArtifactFile.name(digest);
                    if (!existingUploads.contains(file) && !uploads.contains(file)) uploads.add(file);
                    publish(ready, "tracked-upload-" + digest, source);
                } else if ("restart".equals(action)) {
                    stop();
                    check(!listening(port), "Listener survived STOPPED");
                    start(port);
                    waitState(McpService.State.RUNNING);
                    check(!originalToken.equals(McpService.snapshot().token()), "Restart reused revoked token");
                    publish(ready, "restarted", source);
                } else if ("finish".equals(action)) {
                    finished = true;
                    break;
                } else throw new AssertionError("Unknown fixture command");
            }
            check(finished, "External MCP client timed out");
            stop();
            check(!listening(port), "Listener retained after stop");
            for (int i = 0; i < 3; i++) {
                start(port);
                context.startService(new Intent(context, McpService.class).setAction(McpService.STOP));
                waitState(McpService.State.STOPPED);
                check(!listening(port), "Startup/stop race left a listener");
            }
            Bundle result = new Bundle();
            result.putString("stream", "MCP PASS checks=" + checks);
            return result;
        } finally {
            if (ownsService) stop();
            var compiler = CompilationManager.get(context);
            var job = compiler.snapshot(null);
            if (job != null && !job.complete() && documents.contains(job.documentId())) {
                compiler.cancelJob(job.jobId());
                long deadline = SystemClock.elapsedRealtime() + 210_000;
                while (compiler.busy() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
                check(!compiler.busy(), "Fixture compiler did not exit");
            }
            restoreImportedSelection(context, importedSelection);
            if (fixtures) cleanupFixtures(context, documents, uploads);
            for (String id : documents) {
                library.delete(id);
                forgetDocument(context, id);
            }
            Files.deleteIfExists(ready.toPath());
            Files.deleteIfExists(command.toPath());
            if (editor != null) instrumentation.runOnMainSync(editor::finish);
            if (activity != null) instrumentation.runOnMainSync(() -> activity.finish());
        }
    }

    private void publish(File file, String phase, String source) throws Exception {
        var current = McpService.snapshot();
        JSONObject data = new JSONObject()
                .put("phase", phase)
                .put("port", current.port())
                .put("token", current.token())
                .put("documents", new JSONArray(documents))
                .put("uploads", new JSONArray(uploads))
                .put("fixtures", fixtures)
                .put("importSelection", importedSelection)
                .put("source", source);
        AtomicFile output = new AtomicFile(file);
        FileOutputStream stream = output.startWrite();
        try {
            stream.write(data.toString().getBytes(StandardCharsets.UTF_8));
            output.finishWrite(stream);
        } catch (Exception failure) {
            output.failWrite(stream);
            throw failure;
        }
    }

    private static ComposeUi.Node button(View view, String text) {
        return ComposeUi.button(view, text);
    }

    private static void restoreImportedSelection(Context context, JSONObject selection) throws Exception {
        if (selection == null) return;
        var preferences = context.getSharedPreferences("ui-control", 0);
        var edit = preferences.edit();
        for (String key : preferences.getAll().keySet()) if (key.startsWith("import.")) edit.remove(key);
        for (var keys = selection.keys(); keys.hasNext(); ) {
            String key = keys.next();
            if (key.equals("import.size")) edit.putInt(key, selection.getInt(key));
            else if (key.startsWith("import.")) edit.putString(key, selection.getString(key));
        }
        if (!edit.commit()) throw new IOException("Could not restore imported selection");
    }

    private static XposedService service(Context context) throws Exception {
        var control = ControlState.get(context);
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            var sdk = (XposedService) field.get(control);
            if (sdk != null && sdk.getApiVersion() >= 102) return sdk;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IllegalStateException("LSP fixture service unavailable");
    }

    private static void cleanupFixtures(Context context, List<String> documents, List<String> uploads)
            throws Exception {
        var sdk = service(context);
        var control = ControlState.get(context);
        String pkg = context.getPackageName() + ".secondary";
        for (String id : documents)
            if (ScriptLibrary.get(context).hasDeploymentRecord(id))
                control.disableStartup(pkg, pkg, ScriptLibrary.get(context).scriptId(id));
        for (Bundle target : control.inventory().<Bundle>getParcelableArrayList("targets"))
            if (pkg.equals(target.getString("package"))) control.terminateTarget(target.getString("instance"));
        Set<String> referenced = new HashSet<>();
        for (StartupProfile profile :
                StartupProfile.decode(control.startupProfiles().getString("profiles"))) referenced.add(profile.file);
        for (String file : uploads) {
            if (!ArtifactFile.isUpload(file) || referenced.contains(file))
                throw new IllegalStateException("Fixture upload remains referenced");
            if (Arrays.asList(sdk.listRemoteFiles()).contains(file) && !sdk.deleteRemoteFile(file))
                throw new IOException("Fixture upload cleanup failed");
        }
    }

    private static void forgetDocument(Context context, String id) {
        context.getSharedPreferences("deleted-deployments", 0).edit().remove(id).commit();
        context.getSharedPreferences("ui-control-" + id, 0).edit().clear().commit();
    }

    private void start(int port) throws Exception {
        ownsService = true;
        var previous = McpService.snapshot();
        instrumentation.runOnMainSync(() -> context.startForegroundService(new Intent(context, McpService.class)
                .setAction(McpService.START)
                .putExtra("port", port)));
        instrumentation.waitForIdleSync();
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (McpService.snapshot() == previous && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20);
        check(McpService.snapshot() != previous, "Start command was not accepted");
    }

    private void stop() throws Exception {
        var state = McpService.snapshot().state();
        if (state != McpService.State.STOPPED && state != McpService.State.FAILED) {
            context.startService(new Intent(context, McpService.class).setAction(McpService.STOP));
            waitState(McpService.State.STOPPED);
        }
    }

    private void waitState(McpService.State expected) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            var current = McpService.snapshot();
            if (current.state() == expected) {
                checks++;
                return;
            }
            if (expected != McpService.State.FAILED && current.state() == McpService.State.FAILED)
                throw new AssertionError("MCP startup failed: " + current.error());
            SystemClock.sleep(50);
        }
        throw new AssertionError(
                "Expected " + expected + ", got " + McpService.snapshot().state());
    }

    private boolean listening(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (IOException stopped) {
            return false;
        }
    }
}
