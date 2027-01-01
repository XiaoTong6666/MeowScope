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

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.bundle.BuildMessages;
import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import io.github.xiaotong6666.meowscope.editor.*;
import io.github.xiaotong6666.meowscope.ui.ComposeUi;
import io.github.xiaotong6666.meowscope.ui.UiNavigation;
import java.io.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import org.json.*;

/** Real widgets, APK compiler assets on ART, and an independent target with no SDK dependency. */
final class EditorWorkflowHarness {
    private static final String TARGET = MODULE + ".secondary";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ScriptLibrary library;
    private final CompilationManager compiler;
    private final ScriptCompiler.Language language;
    private Activity activity;
    private Bundle target;
    private int checks;

    private EditorWorkflowHarness(Instrumentation instrumentation, String phase) {
        language = phase.startsWith("editor-cpp-")
                ? ScriptCompiler.Language.CPP
                : phase.startsWith("editor-c-")
                        ? ScriptCompiler.Language.C
                        : phase.startsWith("editor-kotlin-")
                                ? ScriptCompiler.Language.KOTLIN
                                : ScriptCompiler.Language.JAVA;
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        library = ScriptLibrary.get(context);
        compiler = CompilationManager.get(context);
    }

    static Bundle run(Instrumentation instrumentation, String phase) throws Exception {
        return new EditorWorkflowHarness(instrumentation, phase).execute(phase);
    }

    private void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    private <T> T main(Callable<T> work) throws Exception {
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                value.set(work.call());
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError("UI operation failed", failure.get());
        return value.get();
    }

    private Activity launch(Class<? extends Activity> type, String id) throws Exception {
        var monitor = instrumentation.addMonitor(type.getName(), null, false);
        try {
            Intent intent =
                    new Intent(context, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            if (id != null) intent.putExtra("documentId", id);
            if (type == ScriptLibraryActivity.class || type == ControlActivity.class) {
                // Some OEMs block a background instrumentation UID from opening even its launcher.
                // Shell opens only existing exported entry points; private editor navigation stays in-app.
                if (id != null) library.validateId(id);
                String started = shell("am start -W -f 0x10008000 -n " + MODULE + "/" + type.getName()
                        + (id == null ? "" : " --es documentId " + id));
                if (!started.contains("Status: ok")) throw new AssertionError("Activity launch failed: " + started);
            } else {
                main(() -> {
                    activity.startActivity(intent);
                    return null;
                });
            }
            Activity result = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            if (result == null) throw new AssertionError("Activity did not start: " + type);
            activity = result;
            instrumentation.waitForIdleSync();
            return result;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private String shell(String command) throws Exception {
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.getUiAutomation().executeShellCommand(command))) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > 65536) throw new AssertionError("Oversized shell result");
                output.write(buffer, 0, count);
            }
            return output.toString(java.nio.charset.StandardCharsets.UTF_8.name());
        }
    }

    private List<ComposeUi.Node> views() {
        return ComposeUi.nodes(activity);
    }

    private ComposeUi.Node button(String name) {
        return ComposeUi.button(activity, name);
    }

    private ComposeUi.Node edit(String tag) {
        var node = ComposeUi.tag(activity, tag);
        if (node == null) throw new AssertionError("Missing editor " + tag);
        return node;
    }

    private UiNavigation navigation() {
        return new UiNavigation(instrumentation);
    }

    private void click(String name) throws Exception {
        navigation().prepare(activity, name);
        navigation().tap(activity, name);
    }

    private String visible() throws Exception {
        return main(() -> ComposeUi.text(activity));
    }

    private void controlClick(String name) throws Exception {
        click(name);
        long until = SystemClock.elapsedRealtime() + 22000;
        while (!main(() -> button(name).isEnabled()) && SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        check(main(() -> button(name).isEnabled()), "Control worker timeout: " + visible());
    }

    private void awaitStatus(String state) throws Exception {
        long until = SystemClock.elapsedRealtime() + 5000;
        String expected = context.getString(R.string.script_state, state);
        String text = visible();
        while (!text.contains(expected) && SystemClock.elapsedRealtime() < until) {
            controlClick(context.getString(R.string.check_script));
            text = visible();
            if (!text.contains(expected)) Thread.sleep(60);
        }
        check(text.contains(expected), "Expected " + state + ": " + text);
    }

    private void drain(String id) throws Exception {
        long until = SystemClock.elapsedRealtime() + 210000;
        while (compiler.busy() && SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        check(!compiler.busy(), "Compiler did not drain: " + compiler.message(id));
        instrumentation.waitForIdleSync();
    }

    private void compiled(String id) throws Exception {
        drain(id);
        var doc = library.load(id);
        check(doc.compiled(), "Compile failed: " + compiler.message(id) + " " + doc.diagnostics);
        try (InputStream input = library.openCompiled(id)) {
            var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
            check(bundle.meta().entryPoint.equals(doc.entry), "Entry mismatch");
            check(bundle.meta().classes >= 1 && bundle.meta().classes < 10, "SDK accidentally bundled");
            check(bundle.meta().version == 2, "Not DEXLab v2");
        }
    }

    private String source(int version) {
        if (language == ScriptCompiler.Language.KOTLIN) return """
                package scripts
                import io.github.xiaotong6666.meowscope.scriptapi.*
                data class Box(val value: String)
                class Main : DynamicScript {
                    override fun onStart(c: ScriptContext) {
                        val prefix = Box("phone-v%d").value
                        check(c.lsp().apiVersion >= 102)
                        check(KotlinVersion.CURRENT.toString() == "2.5.0")
                        check(Class.forName("kotlin.Unit", false, ScriptContext::class.java.classLoader) == Unit::class.java)
                        c.onClose { c.log("EDITOR_CLOSED_" + prefix) }
                        c.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(), "value") {
                            chain -> prefix + "{" + chain.proceed() + "}"
                        }
                        c.log("EDITOR_ENTRY_" + prefix)
                    }
                    override fun onStop(c: ScriptContext) { c.log("EDITOR_STOP") }
                }
                """.replace("%d", Integer.toString(version));

        return "package scripts;\nimport io.github.xiaotong6666.meowscope.scriptapi.*;\n"
                + "public final class Main implements DynamicScript {\n"
                + " public void onStart(ScriptContext c) throws Exception {\n"
                + "  var prefix = \"phone-v" + version + "\";\n"
                + "  c.onClose(() -> c.log(\"EDITOR_CLOSED_\" + prefix));\n"
                + "  c.hookUnique(MethodQuery.dex().usingStrings(\"MEOWSCOPE_DEPLOYMENT_TARGET\").build(), \"value\", chain -> prefix + \"{\" + chain.proceed() + \"}\");\n"
                + "  c.log(\"EDITOR_ENTRY_\" + prefix);\n }\n"
                + " public void onStop(ScriptContext c) { c.log(\"EDITOR_STOP\"); }\n}\n";
    }

    private void waitTarget() throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            try {
                ArrayList<Bundle> list = ControlState.get(context).inventory().getParcelableArrayList("targets");
                if (list != null)
                    for (Bundle value : list)
                        if (TARGET.equals(value.getString("package"))) {
                            target = value;
                            return;
                        }
            } catch (Exception ignored) {
                /* Wait for normal service delivery. */
            }
            Thread.sleep(80);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Secondary target unavailable");
    }

    private String value() {
        return context.getContentResolver()
                .call(Uri.parse("content://" + TARGET + ".observe"), "value", null, null)
                .getString("value");
    }

    private android.content.SharedPreferences sessions(String id) {
        return library.deploymentState(id);
    }

    private void removeDocument(String id) throws Exception {
        sessions(id).edit().clear().commit();
        library.delete(id);
        context.getSharedPreferences("deleted-deployments", 0).edit().remove(id).commit();
    }

    private android.content.SharedPreferences libraryProof() {
        return context.getSharedPreferences("script-library-acceptance", 0);
    }

    private void openDeletedDeployment(String id, String title) throws Exception {
        launch(ScriptLibraryActivity.class, null);
        navigation().tap(activity, context.getString(R.string.tab_run));
        navigation().tap(activity, context.getString(R.string.deployment_history));
        var monitor = instrumentation.addMonitor(ControlActivity.class.getName(), null, false);
        try {
            navigation().awaitTag(activity, "deployment-record:" + id);
            main(() -> {
                var record = ComposeUi.tag(activity, "deployment-record:" + id);
                check(record != null && record.isEnabled(), "Deleted deployment is not reachable from the library");
                check(record.performClick(), "Deleted deployment navigation failed");
                return null;
            });
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null && !activity.isFinishing(), "Deleted deployment controls closed");
            instrumentation.waitForIdleSync();
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        check(id.equals(activity.getIntent().getStringExtra("documentId")), "Wrong deleted document identity");
        check(title.contentEquals(activity.getTitle()), "Deleted document title lost");
        check(
                visible().contains(context.getString(R.string.deployment_record, title)),
                "Missing deleted-source guidance");
        main(() -> {
            var identity = edit("script-id");
            check(
                    !identity.isEditable() && library.scriptId(id).equals(identity.getText()),
                    "Deleted deployment can switch to another script");
            for (var button : views())
                if (button.getClickable())
                    check(
                            !button.getText().equals(context.getString(R.string.deploy_selected))
                                    && !button.getText().equals(context.getString(R.string.choose_bundle)),
                            "Deleted document offers artifact deployment");
            return null;
        });
        controlClick(context.getString(R.string.check_exit));
        check(main(() -> !edit("script-id").isEditable()), "Completing a query unlocked the script identity");
    }

    private void deleteAndOpenControls(ScriptLibrary.Document document) throws Exception {
        libraryPage();
        deleteFromLibrary(document.id);
        answerDelete(document, context.getString(R.string.delete_local_files));
        check(!new File(context.getFilesDir(), "scripts-v1/" + document.id).exists(), "Source was retained");
        openDeletedDeployment(document.id, document.title);
        selectTarget();
    }

    private void libraryPage() throws Exception {
        launch(ScriptLibraryActivity.class, null);
        navigation().tap(activity, context.getString(R.string.tab_configuration));
    }

    private void deleteFromLibrary(String id) throws Exception {
        shell("am task focus " + activity.getTaskId());
        if (activity instanceof ScriptLibraryActivity) {
            var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
            try {
                navigation().tag(activity, "open-document:" + id);
                activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
                check(activity != null, "Project details did not open");
            } finally {
                instrumentation.removeMonitor(monitor);
            }
        }
        navigation().tap(activity, context.getString(R.string.ui_more));
        navigation().tag(activity, "delete-document:" + id);
    }

    private static boolean containsText(android.view.accessibility.AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        if (node.getText() != null && node.getText().toString().contains(text)) return true;
        for (int i = 0; i < node.getChildCount(); i++) if (containsText(node.getChild(i), text)) return true;
        return false;
    }

    private android.view.accessibility.AccessibilityNodeInfo deletionDialog(ScriptLibrary.Document document)
            throws Exception {
        var automation = instrumentation.getUiAutomation();
        var info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
        long deadline = SystemClock.elapsedRealtime() + 7000;
        do {
            List<android.view.accessibility.AccessibilityNodeInfo> roots = new ArrayList<>();
            roots.add(automation.getRootInActiveWindow());
            for (var window : automation.getWindows()) {
                roots.add(window.getRoot());
            }
            for (var root : roots) {
                if (root != null
                        && MODULE.equals(root.getPackageName())
                        && containsText(root, context.getString(R.string.delete_script_title))
                        && containsText(root, document.title)) return root;
            }
            Thread.sleep(40);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError(
                "Named deletion confirmation not shown; windowFocus=" + main(activity::hasWindowFocus));
    }

    private void answerDelete(ScriptLibrary.Document document, String answer) throws Exception {
        deletionDialog(document);
        navigation().tap(activity, answer);
        long until = SystemClock.elapsedRealtime() + 5000;
        while (visible().contains(context.getString(R.string.delete_script_title))
                && SystemClock.elapsedRealtime() < until) navigation().settle();
        navigation().settle();
    }

    private void libraryManagement() throws Exception {
        if (context.getSystemService(KeyguardManager.class).isKeyguardLocked())
            throw new IllegalStateException("Unlock the device before testing script library controls");
        var proof = libraryProof();
        if (proof.contains("id")) {
            removeDocument(proof.getString("id", ""));
            proof.edit().clear().commit();
        }
        Set<String> baseline = new HashSet<>();
        for (var document : library.list()) baseline.add(document.id);
        List<String> created = new ArrayList<>();
        try {
            for (var language : ScriptCompiler.Language.values()) {
                var document = library.create(language);
                created.add(document.id);
                document = library.save(
                        document.id, "Delete acceptance " + language.label, document.entry, document.source);
                if (language == ScriptCompiler.Language.JAVA) {
                    try (InputStream input = context.getAssets().open("lsp-native.dexs")) {
                        var fixture = new DexsBundleReader()
                                .read(input, DexsBundleReader.LOCAL_FIXTURE)
                                .nativeLibraries()
                                .get(0);
                        document = library.addNativeLibrary(document.id, fixture.name, fixture.bytes());
                    }
                    compiler.compile(document);
                    compiled(document.id);
                }
                libraryPage();
                deleteFromLibrary(document.id);
                answerDelete(document, context.getString(R.string.cancel));
                check(library.load(document.id).revision.equals(document.revision), "Cancel deleted or changed source");
                deleteFromLibrary(document.id);
                answerDelete(document, context.getString(R.string.delete));
                check(
                        !new File(context.getFilesDir(), "scripts-v1/" + document.id).exists(),
                        "Deleted document retained source, artifact or attachments");
                String id = document.id;
                libraryPage();
                check(
                        main(() -> ComposeUi.tag(activity, "open-document:" + id) == null),
                        "Deleted row remained visible");
                var late = ScriptCompiler.Result.deserialize(
                        "{\"success\":false,\"canceled\":false,\"problems\":[]}", context.getCacheDir());
                try {
                    library.publish(document.id, document.revision, late);
                    throw new AssertionError("Late compiler result recreated a deleted document");
                } catch (FileNotFoundException expected) {
                    check(
                            !new File(context.getFilesDir(), "scripts-v1/" + document.id).exists(),
                            "Late compiler result restored deleted storage");
                }
            }

            var compiling = library.create(ScriptCompiler.Language.KOTLIN);
            created.add(compiling.id);
            libraryPage();
            launch(ScriptEditorActivity.class, compiling.id);
            checkDraftRecreation();
            navigation().tap(activity, context.getString(R.string.back));
            compiler.compile(compiling);
            deleteFromLibrary(compiling.id);
            check(
                    containsText(deletionDialog(compiling), context.getString(R.string.delete_cancels_compile)),
                    "Compile cancellation missing from confirmation");
            answerDelete(compiling, context.getString(R.string.delete));
            drain(compiling.id);
            check(
                    compiler.message(compiling.id).contains(context.getString(R.string.compile_canceled)),
                    "Deleting did not cancel compilation");
            check(
                    !new File(context.getFilesDir(), "scripts-v1/" + compiling.id).exists(),
                    "Compiler recreated deleted source");
            check(activity.isFinishing() || activity.isDestroyed(), "Deleted editor stayed open");

            var unconfirmed = library.create();
            created.add(unconfirmed.id);
            library.rememberDeployment(unconfirmed.id);
            check(sessions(unconfirmed.id).getAll().isEmpty(), "First deployment already has a remote identity");
            libraryPage();
            deleteFromLibrary(unconfirmed.id);
            answerDelete(unconfirmed, context.getString(R.string.delete_local_files));
            check(
                    library.deletedDeployments().containsKey(unconfirmed.id),
                    "In-flight first deployment lost its entry");
            try {
                library.rememberDeployment(unconfirmed.id);
                throw new AssertionError("A deleted document admitted another deployment");
            } catch (FileNotFoundException expected) {
                check(
                        !new File(context.getFilesDir(), "scripts-v1/" + unconfirmed.id).exists(),
                        "Late deployment preparation recreated source");
            }

            var deployed = library.create();
            created.add(deployed.id);
            sessions(deployed.id)
                    .edit()
                    .putString("selectedScriptId", deployed.scriptId())
                    .putString("latest.scriptId", deployed.scriptId())
                    .putString("latest.sessionId", UUID.randomUUID().toString())
                    .putString("latest.instance", UUID.randomUUID().toString())
                    .putLong("latest.generation", 3)
                    .commit();
            libraryPage();
            deleteFromLibrary(deployed.id);
            check(
                    containsText(deletionDialog(deployed), context.getString(R.string.delete_keeps_deployment)),
                    "Local deletion implied remote stop");
            var monitor = instrumentation.addMonitor(ControlActivity.class.getName(), null, false);
            try {
                answerDelete(deployed, context.getString(R.string.manage_deployments));
                activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
                check(
                        activity != null
                                && deployed.id.equals(activity.getIntent().getStringExtra("documentId")),
                        "Deletion did not open the matching deployment controls");
            } finally {
                instrumentation.removeMonitor(monitor);
            }
            check(library.load(deployed.id).revision.equals(deployed.revision), "Managing deployment deleted source");
            libraryPage();
            deleteFromLibrary(deployed.id);
            answerDelete(deployed, context.getString(R.string.delete_local_files));
            check(
                    sessions(deployed.id).getString("selectedScriptId", "").equals(deployed.scriptId()),
                    "Local deletion discarded deployment tracking");
            Set<String> remaining = new HashSet<>();
            for (var document : library.list()) remaining.add(document.id);
            check(remaining.equals(baseline), "Deletion affected unrelated documents or retained a script slot");
            openDeletedDeployment(deployed.id, deployed.title);
            check(
                    proof.edit()
                            .putString("id", deployed.id)
                            .putString("title", deployed.title)
                            .putInt("pid", android.os.Process.myPid())
                            .commit(),
                    "Could not persist deletion recovery proof");
            created.remove(deployed.id);
        } finally {
            for (String id : created) compiler.cancel(id);
            if (!created.isEmpty()) drain(created.get(created.size() - 1));
            for (String id : created) {
                removeDocument(id);
            }
        }
    }

    private void libraryReconnect() throws Exception {
        var proof = libraryProof();
        String id = proof.getString("id", "");
        try {
            check(proof.getInt("pid", 0) != android.os.Process.myPid(), "Controller was not restarted after deletion");
            check(!new File(context.getFilesDir(), "scripts-v1/" + id).exists(), "Restart recreated deleted source");
            openDeletedDeployment(id, proof.getString("title", ""));
            Bundle restored = main(() -> new Deployment(activity, id).latest);
            check(restored != null && restored.getLong("generation") == 3, "Deleted deployment generation lost");
            for (String key : new String[] {"scriptId", "sessionId", "instance"})
                check(
                        sessions(id).getString("latest." + key, "").equals(restored.getString(key)),
                        "Restart lost the exact deployed " + key);
            navigation().prepare(activity, context.getString(R.string.stop_script));
            check(
                    main(() -> button(context.getString(R.string.stop_script)).isEnabled()
                            && button(context.getString(R.string.check_script)).isEnabled()),
                    "Deleted session management is disabled");
            navigation().prepare(activity, context.getString(R.string.disable_startup));
            check(
                    main(() ->
                            button(context.getString(R.string.disable_startup)).isEnabled()),
                    "Deleted startup management is disabled");
        } finally {
            removeDocument(id);
            proof.edit().clear().commit();
        }
    }

    private void controls(String id) throws Exception {
        launch(ControlActivity.class, id);
        selectTarget();
    }

    private void selectTarget() throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            controlClick(context.getString(R.string.refresh_targets));
            if (main(() -> ComposeUi.tag(activity, "target-picker") != null)) {
                navigation().tag(activity, "target-picker");
                String label = main(() -> views().stream()
                        .filter(ComposeUi.Node::getClickable)
                        .flatMap(node -> node.getLabels().stream())
                        .filter(text -> text.startsWith(TARGET + " /"))
                        .findFirst()
                        .orElse(null));
                if (label != null) {
                    navigation().tap(activity, label);
                    return;
                }
                navigation().tap(activity, context.getString(R.string.back));
            }
            Thread.sleep(80);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Secondary not in target picker: " + visible());
    }

    private void deploy(String id, int version) throws Exception {
        controls(id);
        controlClick(context.getString(R.string.deploy_selected));
        long until = SystemClock.elapsedRealtime() + 15000;
        while (sessions(id).contains("pending.requestId") && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(80);
            controlClick(context.getString(R.string.check_script));
        }
        check(!sessions(id).contains("pending.requestId"), "Deployment unconfirmed: " + visible());
        check(
                value().equals("phone-v" + version + "{MEOWSCOPE_DEPLOYMENT_TARGETx}"),
                "Wrong target value / stacked hooks: " + value());
        check(sessions(id).getLong("latest.generation", 0) == version, "Wrong generation");
        check(
                library.load(id).scriptId().equals(sessions(id).getString("latest.scriptId", "")),
                "Wrong document script identity");
    }

    private android.content.SharedPreferences proof() {
        return context.getSharedPreferences(
                language == ScriptCompiler.Language.JAVA ? "editor-acceptance" : "editor-kotlin-acceptance", 0);
    }

    private void seed() throws Exception {
        var prior = proof();
        if (prior.contains("id")) {
            removeDocument(prior.getString("id", ""));
            prior.edit().clear().commit();
        }
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Baseline");
        launch(ScriptLibraryActivity.class, null);
        navigation().tag(activity, "new-script");
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try {
            click(context.getString(R.string.create_script, language.label));
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null, "New script editor did not open");
            instrumentation.waitForIdleSync();
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        String id = activity.getIntent().getStringExtra("documentId");
        click(context.getString(R.string.ui_properties));
        main(() -> {
            edit("title").setText("EDITOR device acceptance");
            return null;
        });
        click(context.getString(R.string.save_source));
        navigation().openEditor(activity);
        main(() -> {
            ComposeUi.replaceSource(activity, source(1));
            return null;
        });
        click(context.getString(R.string.save_source));
        check(library.load(id).source.equals(source(1)), "Widget save lost source");
        check(library.load(id).language == language, "Wrong persisted source language");
        launch(ScriptEditorActivity.class, id);
        navigation().openEditor(activity);
        check(main(() -> ComposeUi.editor(activity).getText().toString().equals(source(1))), "Reopen lost source");
        compileInEditor();
        compiled(id);
        deploy(id, 1);
        check(
                proof().edit()
                        .putString("id", id)
                        .putString("session", sessions(id).getString("latest.sessionId", ""))
                        .putString("instance", target.getString("instance"))
                        .putString("revision", library.load(id).revision)
                        .commit(),
                "Persist acceptance identity");
    }

    private void compileInEditor() throws Exception {
        navigation().tap(activity, context.getString(R.string.ui_tools));
        navigation().tap(activity, context.getString(R.string.ui_compile));
    }

    private void lifecycle() throws Exception {
        var doc = library.create(language);
        try {
            synchronized (compiler) {
                compiler.compile(doc);
                check(compiler.cancel(doc.id), "Cancel rejected before publication");
                check(compiler.busy(), "Cancellation released active slot early");
                try {
                    compiler.compile(doc);
                    throw new AssertionError("Second worker admitted");
                } catch (IllegalStateException expected) {
                    checks++;
                }
            }
            drain(doc.id);
            check(!library.load(doc.id).compiled(), "Canceled job published");
            synchronized (library) {
                compiler.compile(doc);
                library.save(doc.id, doc.title, doc.entry, doc.source + "\n// changed during compilation\n");
            }
            drain(doc.id);
            check(!library.load(doc.id).compiled(), "Stale compilation published");
            check(
                    compiler.message(doc.id).contains(context.getString(R.string.compile_superseded)),
                    "Stale compile not explained: " + compiler.message(doc.id));
            // Activity recreation preserves unsaved text while a compile remains application-owned.
            launch(ScriptEditorActivity.class, doc.id);
            checkDraftRecreation();
        } finally {
            library.delete(doc.id);
        }
    }

    private void checkDraftRecreation() throws Exception {
        navigation().openEditor(activity);
        main(() -> {
            ComposeUi.replaceSource(activity, ComposeUi.editor(activity).getText() + "// unsaved rotation\n");
            ComposeUi.editor(activity).setSelection(1, 0);
            return null;
        });
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try {
            main(() -> {
                activity.recreate();
                return null;
            });
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null, "Editor recreation failed");
            navigation().settle();
            check(main(() -> ComposeUi.editor(activity).getCursor().getLeftLine() == 1), "Cursor lost on recreation");
            check(
                    main(() -> ComposeUi.editor(activity).getText().toString().endsWith("// unsaved rotation\n")),
                    "Unsaved draft lost on recreation");
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private void reconnect() throws Exception {
        var proof = proof();
        String id = proof.getString("id", "");
        check(target.getString("instance").equals(proof.getString("instance", "")), "Target restarted with controller");
        check(
                sessions(id).getString("latest.sessionId", "").equals(proof.getString("session", "")),
                "Lost precise session");
        check(library.load(id).revision.equals(proof.getString("revision", "")), "Lost source identity");
        check(value().equals("phone-v1{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Controller exit stopped target hook");
        controls(id);
        awaitStatus("ACTIVE");
        launch(ScriptEditorActivity.class, id);
        navigation().openEditor(activity);
        main(() -> {
            ComposeUi.replaceSource(
                    activity,
                    language == ScriptCompiler.Language.JAVA
                            ? "package scripts;\npublic class Main {\n void broken() { int x = ; }\n}\n"
                            : "package scripts\nclass Main {\n val broken: Int = \"wrong\"\n}\n");
            return null;
        });
        compileInEditor();
        drain(id);
        var failed = library.load(id);
        check(!failed.compiled(), "Failed source retains deployable binary");
        JSONArray problems = new JSONArray(failed.diagnostics);
        boolean located = false;
        for (int i = 0; i < problems.length(); i++)
            if (problems.getJSONObject(i).optInt("line") == 3
                    && problems.getJSONObject(i).optInt("column") > 0) located = true;
        check(located, "Syntax error lacks line/column: " + failed.diagnostics);
        long diagnosticsBy = SystemClock.elapsedRealtime() + 5000;
        while (!visible().contains(language.name() + " ERROR · 3:") && SystemClock.elapsedRealtime() < diagnosticsBy)
            Thread.sleep(40);
        main(() -> {
            for (var view : views())
                if (view.getClickable() && view.getText().contains(language.name() + " ERROR · 3:")) {
                    view.performClick();
                    return null;
                }
            throw new AssertionError("No clickable diagnostic");
        });
        navigation().settle();
        main(() -> {
            check(
                    ComposeUi.editor(activity).getCursor().getLeft()
                            >= ComposeUi.editor(activity)
                                    .getText()
                                    .toString()
                                    .indexOf(
                                            "\n",
                                            ComposeUi.editor(activity)
                                                            .getText()
                                                            .toString()
                                                            .indexOf("\n")
                                                    + 1),
                    "Diagnostic did not locate source");
            return null;
        });
        controls(id);
        controlClick(context.getString(R.string.deploy_selected));
        check(visible().contains(context.getString(R.string.compile_first)), "Stale artifact not refused");
        check(value().equals("phone-v1{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Compile failure changed running hook");
        launch(ScriptEditorActivity.class, id);
        navigation().openEditor(activity);
        main(() -> {
            ComposeUi.replaceSource(activity, source(2));
            return null;
        });
        compileInEditor();
        compiled(id);
        deploy(id, 2);
        check(
                !sessions(id).getString("latest.sessionId", "").equals(proof.getString("session", "")),
                "Update reused old session");
        var other = library.create(language);
        try {
            controls(other.id);
            controlClick(context.getString(R.string.stop_script));
            check(
                    visible().contains(context.getString(R.string.no_current_script)),
                    "Other document borrowed active session");
            check(value().equals("phone-v2{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Other document stopped first");
        } finally {
            library.delete(other.id);
        }
        deleteAndOpenControls(library.load(id));
        controlClick(context.getString(R.string.stop_script));
        awaitStatus("STOPPED");
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Stop did not restore original");
        var monitor = instrumentation.addMonitor(TargetLogsActivity.class.getName(), null, false);
        try {
            click(context.getString(R.string.open_logs));
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null, "Logs page did not open");
            for (int page = 0; page < 8; page++) {
                long until = SystemClock.elapsedRealtime() + 5000;
                while (!main(() -> button(context.getString(R.string.read_next)).isEnabled())
                        && SystemClock.elapsedRealtime() < until) Thread.sleep(40);
                String text = visible();
                if (text.contains("EDITOR_ENTRY_phone-v1")
                        && text.contains("EDITOR_ENTRY_phone-v2")
                        && text.contains("EDITOR_CLOSED_phone-v2")
                        && text.contains("EDITOR_STOP")) break;
                controlClick(context.getString(R.string.read_next));
            }
            String text = visible();
            check(
                    text.contains("EDITOR_ENTRY_phone-v1") && text.contains("EDITOR_ENTRY_phone-v2"),
                    "Missing entry/update logs");
            check(text.contains("EDITOR_CLOSED_phone-v2") && text.contains("EDITOR_STOP"), "Missing stop/close logs");
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        lifecycle();
        removeDocument(id);
        proof.edit().clear().commit();
    }

    private void selectNative(Uri uri) throws Exception {
        var filter = new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("*/*");
        var result = new Instrumentation.ActivityResult(Activity.RESULT_OK, new Intent().setData(uri));
        var monitor = instrumentation.addMonitor(filter, result, true);
        try {
            click(context.getString(R.string.add_library));
            check(monitor.getHits() == 1, "Native picker did not open");
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        instrumentation.waitForIdleSync();
    }

    private void nativeImport(String path, String expected) throws Exception {
        selectNative(Uri.parse("content://" + MODULE + ".test.native-document/" + path));
        long until = SystemClock.elapsedRealtime() + 15000;
        while (!visible().contains(expected) && SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        check(visible().contains(expected), "Native import not acknowledged: " + visible());
        check(
                main(() -> button(context.getString(R.string.add_library)).isEnabled()),
                "Native import did not release UI");
    }

    private void nativeEntry(String abi) throws Exception {
        String tag = "native-entry:" + abi + "/libmeowscope_lsp_fixture.so";
        boolean checked = main(() -> ComposeUi.tag(activity, tag).isChecked());
        navigation().tag(activity, tag);
        check(main(() -> ComposeUi.tag(activity, tag).isChecked()) != checked, "Native entry toggle not handled");
    }

    private void deploymentMode(int position) throws Exception {
        navigation().prepare(activity, context.getString(R.string.deploy_selected));
        navigation()
                .select(
                        activity,
                        "deployment-mode",
                        context.getResources().getStringArray(R.array.deployment_modes)[position]);
    }

    private String nativeSource() {
        if (language == ScriptCompiler.Language.KOTLIN) return """
                package payload
                import io.github.xiaotong6666.meowscope.scriptapi.*
                class NativeScript : DynamicScript {
                    companion object {
                        init { System.loadLibrary("meowscope_lsp_fixture") }
                        @JvmStatic external fun nativeReady(): Int
                    }
                    override fun onStart(c: ScriptContext) {
                        check(nativeReady() == 2)
                        c.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(), "value") {
                            chain -> "native-2{" + chain.proceed() + "}"
                        }
                        c.hook(c.findClass("io.github.xiaotong6666.meowscope.secondary.PhaseProbe")
                            .getDeclaredMethod("phase", String::class.java), "phase") { "native-editor" }
                        c.log("NATIVE_EDITOR_READY")
                    }
                }
                """;
        return """
                package payload;
                import io.github.xiaotong6666.meowscope.scriptapi.*;
                public class NativeScript implements DynamicScript {
                    static { System.loadLibrary("meowscope_lsp_fixture"); }
                    private static native int nativeReady();
                    public void onStart(ScriptContext c) throws Exception {
                        if (nativeReady() != 2) throw new IllegalStateException("Native API/JNI not ready");
                        c.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(), "value",
                                chain -> "native-2{" + chain.proceed() + "}");
                        c.hook(c.findClass("io.github.xiaotong6666.meowscope.secondary.PhaseProbe")
                                .getDeclaredMethod("phase", String.class), "phase", chain -> "native-editor");
                        c.log("NATIVE_EDITOR_READY");
                    }
                }
                """;
    }

    private void restartNativeDeployment() throws Exception {
        String instance = target.getString("instance");
        deploymentMode(2);
        controlClick(context.getString(R.string.deploy_selected));
        long exitedBy = SystemClock.elapsedRealtime() + 10000;
        while (!visible().contains(UiNavigation.prefix(context, R.string.process_exited))
                && SystemClock.elapsedRealtime() < exitedBy) {
            Thread.sleep(60);
            controlClick(context.getString(R.string.check_exit));
        }
        check(
                visible().contains(UiNavigation.prefix(context, R.string.process_exited)),
                "Native restart not confirmed: " + visible());
        shell("am start -W -n " + TARGET + "/.SecondaryActivity");
        waitTarget();
        if (Build.VERSION.SDK_INT >= 36) shell("am unfreeze --sticky " + target.getInt("pid"));
        check(!instance.equals(target.getString("instance")), "Native update reused process");
    }

    private void adoptStartup(String id) throws Exception {
        controls(id);
        long adoptedBy = SystemClock.elapsedRealtime() + 10000;
        do {
            controlClick(context.getString(R.string.take_over));
            if (target.getString("instance").equals(sessions(id).getString("latest.instance", ""))) break;
            Thread.sleep(60);
        } while (SystemClock.elapsedRealtime() < adoptedBy);
        check(
                target.getString("instance").equals(sessions(id).getString("latest.instance", "")),
                "Startup session not adopted");
    }

    private String compiledNativeSource() {
        return """
                #include <lsp_native_api.h>
                #include <jni.h>
                #include <android/log.h>
                #ifdef __cplusplus
                #include <stdexcept>
                #include <string>
                #include <vector>
                static bool cpp_runtime_ok() {
                    try {
                        std::vector<std::string> values(2, "native-source");
                        throw std::runtime_error(values.at(1));
                    } catch (const std::exception &error) {
                        return std::string(error.what()) == "native-source";
                    }
                }
                extern "C" {
                #endif
                __attribute__((noinline,visibility("default"))) int editor_probe_add(int value) {
                    volatile int result = value + 7;
                    return result;
                }
                static int (*original)(int);
                static int replacement(int value) { return original(value) + 100; }
                __attribute__((visibility("default")))
                NativeOnModuleLoaded native_init(const NativeAPIEntries *api) {
                    if (!api || api->version != 2) return 0;
                #ifdef __cplusplus
                    if (!cpp_runtime_ok()) return 0;
                #endif
                    void *backup = 0;
                    int result = api->hook_func((void *)editor_probe_add, (void *)replacement, &backup);
                    original = (int (*)(int))backup;
                    int (*volatile invoke)(int) = editor_probe_add;
                    if (result == 0 && original && invoke(5) == 112)
                        __android_log_print(ANDROID_LOG_INFO, "MeowScopeNativeCompiler", "NATIVE_SOURCE_HOOK_OK");
                    return 0;
                }
                JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
                    JNIEnv *env = 0;
                #ifdef __cplusplus
                    if (vm->GetEnv((void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
                    jclass type = env->FindClass("java/lang/System");
                    if (!type) { env->ExceptionClear(); return JNI_ERR; }
                    jmethodID mark = env->GetStaticMethodID(type, "setProperty",
                            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
                    if (!mark) { env->ExceptionClear(); return JNI_ERR; }
                    jstring label = env->NewStringUTF("meowscope.fixture.nativeSource");
                    jstring value = env->NewStringUTF("true");
                    jobject previous = env->CallStaticObjectMethod(type, mark, label, value);
                    if (env->ExceptionCheck()) { env->ExceptionClear(); return JNI_ERR; }
                    env->DeleteLocalRef(previous);
                    env->DeleteLocalRef(value);
                    env->DeleteLocalRef(label);
                    env->DeleteLocalRef(type);
                    if (env->ExceptionCheck()) return JNI_ERR;
                #else
                    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
                    jclass type = (*env)->FindClass(env, "java/lang/System");
                    if (!type) { (*env)->ExceptionClear(env); return JNI_ERR; }
                    jmethodID mark = (*env)->GetStaticMethodID(env, type, "setProperty",
                            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
                    if (!mark) { (*env)->ExceptionClear(env); return JNI_ERR; }
                    jstring label = (*env)->NewStringUTF(env, "meowscope.fixture.nativeSource");
                    jstring value = (*env)->NewStringUTF(env, "true");
                    jobject previous = (*env)->CallStaticObjectMethod(env, type, mark, label, value);
                    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return JNI_ERR; }
                    (*env)->DeleteLocalRef(env, previous);
                    (*env)->DeleteLocalRef(env, value);
                    (*env)->DeleteLocalRef(env, label);
                    (*env)->DeleteLocalRef(env, type);
                    if ((*env)->ExceptionCheck(env)) return JNI_ERR;
                #endif
                    return JNI_VERSION_1_6;
                }
                #ifdef __cplusplus
                }
                #endif
                """;
    }

    private void nativeSourceEditor() throws Exception {
        launch(ScriptLibraryActivity.class, null);
        check(!visible().contains("DartPlant"), "DartPlant remains a top-level entry");
        navigation().tap(activity, context.getString(R.string.tab_configuration));
        check(
                visible().contains(context.getString(R.string.prebuilt_dartplant)),
                "Missing secondary native import entry");
        navigation().tap(activity, context.getString(R.string.new_script));
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try {
            click(context.getString(R.string.create_module, language.label));
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null, "Native source editor did not open");
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        String id = activity.getIntent().getStringExtra("documentId");
        var document = library.load(id);
        try {
            check(document.language == language, "Wrong native source language");
            navigation().openEditor(activity);
            main(() -> {
                ComposeUi.replaceSource(activity, compiledNativeSource());
                return null;
            });
            compileInEditor();
            compiled(id);
            try (InputStream input = library.openCompiled(id)) {
                var libraries = new DexsBundleReader()
                        .read(input, DexsBundleReader.LOCAL_FIXTURE)
                        .nativeLibraries();
                check(libraries.size() == 1 && libraries.get(0).entry, "Compiled source is not a native entry");
                check(libraries.get(0).abi.equals(Build.SUPPORTED_ABIS[0]), "Wrong compiled native ABI");
            }
            controls(id);
            deploymentMode(0);
            controlClick(context.getString(R.string.deploy_selected));
            awaitStatus("ACTIVE");
            nativeSourceLoaded(false);
            independentNativeSource(document.entry);
            controls(id);
            restartNativeDeployment();
            nativeSourceLoaded(true);
            adoptStartup(id);
            deleteAndOpenControls(library.load(id));
            controlClick(context.getString(R.string.check_startup));
            check(
                    visible().contains(UiNavigation.prefix(context, R.string.startup_scheduled)),
                    "Deleting native source disabled its startup profile");
            controlClick(context.getString(R.string.stop_script));
            awaitStatus("STOPPED");
            controlClick(context.getString(R.string.check_startup));
            check(
                    visible().contains(context.getString(R.string.startup_missing)),
                    "Deleted native deployment could not disable startup");
        } finally {
            compiler.cancel(id);
            drain(id);
            ControlState.get(context).disableStartup(TARGET, TARGET, document.scriptId());
            removeDocument(id);
        }
    }

    private void independentNativeSource(String entry) throws Exception {
        var document = library.create(language);
        try {
            check(!entry.equals(document.entry), "Native documents share a generated loader identity");
            compiler.compile(document);
            compiled(document.id);
            String instance = target.getString("instance");
            controls(document.id);
            deploymentMode(0);
            controlClick(context.getString(R.string.deploy_selected));
            awaitStatus("ACTIVE");
            check(instance.equals(target.getString("instance")), "Second native document required a process restart");
            controlClick(context.getString(R.string.stop_script));
            awaitStatus("STOPPED");
        } finally {
            compiler.cancel(document.id);
            drain(document.id);
            removeDocument(document.id);
        }
    }

    private void nativeSourceLoaded(boolean early) throws Exception {
        Bundle phases =
                context.getContentResolver().call(Uri.parse("content://" + TARGET + ".observe"), "phases", null, null);
        check(phases.getBoolean("nativeSourceLoaded"), "Compiled JNI_OnLoad did not execute");
        check(phases.getBoolean("nativeSourceBeforeApplication") == early, "Wrong native loading stage: " + phases);
        String logs = shell("logcat -d --pid=" + target.getInt("pid") + " -s MeowScopeNativeCompiler:I *:S");
        check(logs.contains("NATIVE_SOURCE_HOOK_OK"), "Compiled C/C++ hook did not execute through LSP");
    }

    private void nativeEditor() throws Exception {
        String abi = System.getProperty("os.arch").equals("aarch64") ? "arm64-v8a" : "x86_64";
        String otherAbi = abi.equals("arm64-v8a") ? "x86_64" : "arm64-v8a";
        String name = "libmeowscope_lsp_fixture.so";
        var document = library.create(language);
        String id = document.id;
        Uri idleUri = Uri.parse("content://" + MODULE + ".test.idle-document/native");
        Throwable originalFailure = null;
        boolean idlePending = false;
        try {
            library.save(id, "Native editor acceptance", "payload.NativeScript", nativeSource());
            launch(ScriptLibraryActivity.class, null);
            launch(ScriptEditorActivity.class, id);
            nativeImport("invalid/libbroken.so", UiNavigation.prefix(context, R.string.native_import_failed));
            check(library.load(id).nativeLibraries.isEmpty(), "Invalid ELF was stored");
            nativeImport(abi + "/" + name, context.getString(R.string.library_added, name));
            check(library.load(id).nativeLibraries.size() == 1, "Native attachment not persisted");
            String revision = library.load(id).revision;
            nativeImport(otherAbi + "/" + name, context.getString(R.string.library_added, name));
            check(library.load(id).nativeLibraries.size() == 2, "Second ABI not persisted");
            check(!revision.equals(library.load(id).revision), "Adding an ABI did not change revision");
            nativeEntry(abi);
            check(library.load(id).nativeLibraries.stream().noneMatch(file -> file.entry), "Entry flags differ by ABI");
            click(context.getString(R.string.save_compile));
            drain(id);
            check(!library.load(id).compiled(), "Bundle without native entry compiled");
            check(
                    compiler.message(id).contains(BuildMessages.message("native_entry_required")),
                    "Missing entry not explained: " + compiler.message(id));
            nativeEntry(abi);
            click(context.getString(R.string.remove_library, name, otherAbi));
            check(library.load(id).nativeLibraries.size() == 1, "ABI removal failed");
            click(context.getString(R.string.save_compile));
            compiled(id);
            try (InputStream input = library.openCompiled(id)) {
                var libraries = new DexsBundleReader()
                        .read(input, DexsBundleReader.LOCAL_FIXTURE)
                        .nativeLibraries();
                check(
                        libraries.size() == 1
                                && libraries.get(0).entry
                                && libraries.get(0).abi.equals(abi),
                        "Wrong packed native ABI/entry");
            }
            String artifact = library.load(id).artifactHash;
            nativeImport("invalid/libbroken.so", UiNavigation.prefix(context, R.string.native_import_failed));
            check(
                    library.load(id).compiled() && artifact.equals(library.load(id).artifactHash),
                    "Failed import changed artifact");
            nativeImport(abi + "/" + name, context.getString(R.string.library_added, name));
            check(library.load(id).compiled(), "Identical native import invalidated artifact");
            idlePending = true;
            selectNative(idleUri);
            long openedBy = SystemClock.elapsedRealtime() + 5000;
            while (!context.getContentResolver()
                            .call(idleUri, "status", null, null)
                            .getBoolean("opened")
                    && SystemClock.elapsedRealtime() < openedBy) Thread.sleep(40);
            check(
                    context.getContentResolver()
                            .call(idleUri, "status", null, null)
                            .getBoolean("opened"),
                    "Idle native reader not opened");
            click(context.getString(R.string.cancel_native_import));
            long canceledBy = SystemClock.elapsedRealtime() + 5000;
            while (!visible().contains(context.getString(R.string.native_import_canceled))
                    && SystemClock.elapsedRealtime() < canceledBy) Thread.sleep(40);
            check(
                    visible().contains(context.getString(R.string.native_import_canceled)),
                    "Native cancellation stuck: " + visible());
            check(
                    context.getContentResolver()
                            .call(idleUri, "status", null, null)
                            .getBoolean("readerClosed"),
                    "Native import reader leaked");
            context.getContentResolver().call(idleUri, "release", null, null);
            idlePending = false;
            check(artifact.equals(library.load(id).artifactHash), "Canceled import changed artifact");
            synchronized (library) {
                compiler.compile(library.load(id));
                library.nativeEntry(id, name, false);
            }
            drain(id);
            check(
                    !library.load(id).compiled()
                            && compiler.message(id).contains(context.getString(R.string.compile_superseded)),
                    "Stale native configuration was published: " + compiler.message(id));
            library.nativeEntry(id, name, true);
            launch(ScriptEditorActivity.class, id);
            click(context.getString(R.string.save_compile));
            compiled(id);
            controls(id);
            navigation().prepare(activity, context.getString(R.string.deploy_selected));
            check(
                    main(() -> ComposeUi.tag(activity, "deployment-mode")
                            .getText()
                            .contains(context.getResources().getStringArray(R.array.deployment_modes)[1])),
                    "Native document did not default to startup deployment");
            deploymentMode(0);
            controlClick(context.getString(R.string.deploy_selected));
            awaitStatus("ACTIVE");
            check(value().equals("native-2{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Native/JNI live deployment failed");
            restartNativeDeployment();
            check(value().equals("native-2{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Startup native/JNI activation failed");
            Bundle phases = context.getContentResolver()
                    .call(Uri.parse("content://" + TARGET + ".observe"), "phases", null, null);
            check(
                    phases.getStringArrayList("events").contains("application-constructor=native-editor"),
                    "Native startup was too late: " + phases);
            adoptStartup(id);
            controlClick(context.getString(R.string.stop_script));
            awaitStatus("STOPPED");
            check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Native script stop did not clean managed hooks");
        } catch (Exception | Error failure) {
            originalFailure = failure;
            throw failure;
        } finally {
            try {
                try {
                    if (idlePending) context.getContentResolver().call(idleUri, "release", null, null);
                } finally {
                    compiler.cancel(id);
                    drain(id);
                    ControlState.get(context).disableStartup(TARGET, TARGET, document.scriptId());
                    removeDocument(id);
                }
            } catch (Exception | Error cleanup) {
                if (originalFailure == null) throw cleanup;
                originalFailure.addSuppressed(cleanup);
            }
        }
    }

    private Bundle execute(String phase) throws Exception {
        String action = phase.replace("editor-kotlin-", "editor-")
                .replace("editor-cpp-", "editor-")
                .replace("editor-c-", "editor-");
        long start = SystemClock.elapsedRealtime();
        try {
            if (action.equals("editor-scope-info") || action.equals("editor-scope-remove")) {
                var state = ControlState.get(context);
                Bundle info = null;
                while (info == null && SystemClock.elapsedRealtime() - start < 15000) {
                    try {
                        info = state.info();
                    } catch (IllegalStateException unavailable) {
                        Thread.sleep(100);
                    }
                }
                check(info != null && info.getInt("api") >= 102, "LSP service unavailable");
                if (action.equals("editor-scope-remove")) {
                    Set<String> expected = new HashSet<>(info.getStringArrayList("scope"));
                    expected.remove(TARGET);
                    Bundle removed;
                    long deadline = SystemClock.elapsedRealtime() + 5000;
                    do {
                        removed = state.removeScope(TARGET);
                        if (!"REVOKE_PENDING".equals(removed.getString("code"))) break;
                        Thread.sleep(50);
                    } while (SystemClock.elapsedRealtime() < deadline);
                    check("OK".equals(removed.getString("code")), "Fixture scope removal unconfirmed: " + removed);
                    info = state.info();
                    check(expected.equals(new HashSet<>(info.getStringArrayList("scope"))), "Unrelated scopes changed");
                }
                JSONObject snapshot = new JSONObject()
                        .put("api", info.getInt("api"))
                        .put("framework", info.getString("message"))
                        .put("scope", new JSONArray(info.getStringArrayList("scope")));
                Bundle result = new Bundle();
                result.putString("stream", "EDITOR SCOPE " + snapshot + "\n");
                return result;
            }
            if (action.equals("editor-library")) {
                libraryManagement();
            } else if (action.equals("editor-library-reconnect")) {
                libraryReconnect();
            } else if (action.equals("editor-compiler")) {
                var doc = library.create(language);
                try {
                    compiler.compile(doc);
                    compiled(doc.id);
                } finally {
                    library.delete(doc.id);
                }
            } else {
                waitTarget();
                // This acceptance keeps only its own fixture responsive while editing/compiling.
                // The deterministic freezer/oneway tests remain in DEPLOYMENT.
                if (Build.VERSION.SDK_INT >= 36) shell("am unfreeze --sticky " + target.getInt("pid"));
                if (action.equals("editor-seed")) seed();
                else if (action.equals("editor-reconnect")) reconnect();
                else if (action.equals("editor-native")) nativeEditor();
                else if (action.equals("editor-source")) nativeSourceEditor();
                else throw new IllegalArgumentException(phase);
            }
            Bundle result = new Bundle();
            result.putString(
                    "stream",
                    "EDITOR PASS phase=" + phase + " checks=" + checks + " elapsedMs="
                            + (SystemClock.elapsedRealtime() - start) + "\n");
            return result;
        } finally {
            if (activity != null)
                main(() -> {
                    activity.finish();
                    return null;
                });
        }
    }
}
