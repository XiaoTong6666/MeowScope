package io.github.xiaotong6666.meowscope.control;

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.editor.*;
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
    private Activity activity;
    private Bundle target;
    private int checks;

    private EditorWorkflowHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        library = ScriptLibrary.get(context);
        compiler = CompilationManager.get(context);
    }

    static Bundle run(Instrumentation instrumentation, String phase) throws Exception {
        return new EditorWorkflowHarness(instrumentation).execute(phase);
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
                if (id != null) ScriptLibrary.validateId(id);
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

    private List<View> views() {
        List<View> result = new ArrayList<>();
        collect(activity.getWindow().getDecorView(), result);
        return result;
    }

    private void collect(View view, List<View> result) {
        result.add(view);
        if (view instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
                collect(((ViewGroup) view).getChildAt(i), result);
    }

    private Button button(String name) {
        for (View view : views())
            if (view instanceof Button && name.contentEquals(((Button) view).getText())) return (Button) view;
        throw new AssertionError("Missing button: " + name);
    }

    private EditText edit(String tag) {
        for (View view : views()) if (view instanceof EditText && tag.equals(view.getTag())) return (EditText) view;
        throw new AssertionError("Missing editor: " + tag);
    }

    private void click(String name) throws Exception {
        main(() -> {
            Button button = button(name);
            check(button.isEnabled(), "Disabled: " + name);
            check(button.performClick(), "Unhandled click");
            return null;
        });
    }

    private String visible() throws Exception {
        return main(() -> {
            StringBuilder value = new StringBuilder();
            for (View view : views())
                if (view instanceof TextView)
                    value.append(((TextView) view).getText()).append('\n');
            return value.toString();
        });
    }

    private void controlClick(String name) throws Exception {
        click(name);
        long until = SystemClock.elapsedRealtime() + 22000;
        while (!main(() -> button(name).isEnabled()) && SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        check(main(() -> button(name).isEnabled()), "Control worker timeout: " + visible());
    }

    private void drain(String id) throws Exception {
        long until = SystemClock.elapsedRealtime() + 75000;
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
        return context.getSharedPreferences("ui-control-" + id, 0);
    }

    private void controls(String id) throws Exception {
        launch(ControlActivity.class, id);
        controlClick("刷新连接与目标");
        main(() -> {
            for (View view : views())
                if (view instanceof Spinner) {
                    Spinner picker = (Spinner) view;
                    for (int i = 0; i < picker.getCount(); i++)
                        if (picker.getItemAtPosition(i).toString().startsWith(TARGET + " /")) {
                            picker.setSelection(i);
                            return null;
                        }
                }
            throw new AssertionError("Secondary not in target picker");
        });
    }

    private void deploy(String id, int version) throws Exception {
        controls(id);
        controlClick("部署所选脚本");
        long until = SystemClock.elapsedRealtime() + 15000;
        while (sessions(id).contains("pending.requestId") && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(80);
            controlClick("查询本次脚本状态");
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

    private void seed() throws Exception {
        var prior = context.getSharedPreferences("editor-acceptance", 0);
        if (prior.contains("id")) {
            library.delete(prior.getString("id", ""));
            prior.edit().clear().commit();
        }
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Baseline");
        launch(ScriptLibraryActivity.class, null);
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try {
            click("新建 Java 脚本");
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null, "New script editor did not open");
            instrumentation.waitForIdleSync();
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        String id = activity.getIntent().getStringExtra("documentId");
        main(() -> {
            edit("title").setText("EDITOR device acceptance");
            edit("source").setText(source(1));
            return null;
        });
        click("保存源码");
        check(library.load(id).source.equals(source(1)), "Widget save lost source");
        launch(ScriptEditorActivity.class, id);
        check(main(() -> edit("source").getText().toString().equals(source(1))), "Reopen lost source");
        click("保存并编译");
        compiled(id);
        deploy(id, 1);
        check(
                context.getSharedPreferences("editor-acceptance", 0)
                        .edit()
                        .putString("id", id)
                        .putString("session", sessions(id).getString("latest.sessionId", ""))
                        .putString("instance", target.getString("instance"))
                        .putString("revision", library.load(id).revision)
                        .commit(),
                "Persist acceptance identity");
    }

    private void lifecycle() throws Exception {
        var doc = library.create();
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
            check(compiler.message(doc.id).contains("源码已变化"), "Stale compile not explained");
            // Activity recreation preserves unsaved text while a compile remains application-owned.
            launch(ScriptEditorActivity.class, doc.id);
            main(() -> {
                edit("source").append("// unsaved rotation\n");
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
                instrumentation.waitForIdleSync();
                check(
                        main(() -> edit("source").getText().toString().endsWith("// unsaved rotation\n")),
                        "Unsaved draft lost on recreation");
            } finally {
                instrumentation.removeMonitor(monitor);
            }
        } finally {
            library.delete(doc.id);
        }
    }

    private void reconnect() throws Exception {
        var proof = context.getSharedPreferences("editor-acceptance", 0);
        String id = proof.getString("id", "");
        check(target.getString("instance").equals(proof.getString("instance", "")), "Target restarted with controller");
        check(
                sessions(id).getString("latest.sessionId", "").equals(proof.getString("session", "")),
                "Lost precise session");
        check(library.load(id).revision.equals(proof.getString("revision", "")), "Lost source identity");
        check(value().equals("phone-v1{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Controller exit stopped target hook");
        controls(id);
        controlClick("查询本次脚本状态");
        check(visible().contains("ACTIVE"), "Reconnected status not active");
        launch(ScriptEditorActivity.class, id);
        main(() -> {
            edit("source").setText("package scripts;\npublic class Main {\n void broken() { int x = ; }\n}\n");
            return null;
        });
        click("保存并编译");
        drain(id);
        var failed = library.load(id);
        check(!failed.compiled(), "Failed source retains deployable binary");
        JSONArray problems = new JSONArray(failed.diagnostics);
        boolean located = false;
        for (int i = 0; i < problems.length(); i++)
            if (problems.getJSONObject(i).optInt("line") == 3
                    && problems.getJSONObject(i).optInt("column") > 0) located = true;
        check(located, "Syntax error lacks line/column: " + failed.diagnostics);
        main(() -> {
            for (View view : views())
                if (view instanceof TextView
                        && ((TextView) view).getText().toString().contains("JAVA ERROR · 3:")) {
                    view.performClick();
                    check(
                            edit("source").getSelectionStart() >= "package scripts;\npublic class Main {\n".length(),
                            "Diagnostic did not locate source");
                    return null;
                }
            throw new AssertionError("No clickable diagnostic");
        });
        controls(id);
        controlClick("部署所选脚本");
        check(visible().contains("尚未编译成功"), "Stale artifact not refused");
        check(value().equals("phone-v1{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Compile failure changed running hook");
        launch(ScriptEditorActivity.class, id);
        main(() -> {
            edit("source").setText(source(2));
            return null;
        });
        click("保存并编译");
        compiled(id);
        deploy(id, 2);
        check(
                !sessions(id).getString("latest.sessionId", "").equals(proof.getString("session", "")),
                "Update reused old session");
        var other = library.create();
        try {
            controls(other.id);
            controlClick("停止本次脚本");
            check(visible().contains("没有本次部署"), "Other document borrowed active session");
            check(value().equals("phone-v2{MEOWSCOPE_DEPLOYMENT_TARGETx}"), "Other document stopped first");
        } finally {
            library.delete(other.id);
        }
        controls(id);
        controlClick("停止本次脚本");
        long stoppedBy = SystemClock.elapsedRealtime() + 5000;
        while (!visible().contains("STOPPED") && SystemClock.elapsedRealtime() < stoppedBy) {
            Thread.sleep(60);
            controlClick("查询本次脚本状态");
        }
        check(visible().contains("STOPPED"), "Stop unconfirmed: " + visible());
        check(value().equals("MEOWSCOPE_DEPLOYMENT_TARGETx"), "Stop did not restore original");
        var monitor = instrumentation.addMonitor(TargetLogsActivity.class.getName(), null, false);
        try {
            click("打开目标日志页");
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 7000);
            check(activity != null, "Logs page did not open");
            for (int page = 0; page < 8; page++) {
                long until = SystemClock.elapsedRealtime() + 5000;
                while (!main(() -> button("读取下一页 / 刷新").isEnabled()) && SystemClock.elapsedRealtime() < until)
                    Thread.sleep(40);
                String text = visible();
                if (text.contains("EDITOR_ENTRY_phone-v1")
                        && text.contains("EDITOR_ENTRY_phone-v2")
                        && text.contains("EDITOR_CLOSED_phone-v2")
                        && text.contains("EDITOR_STOP")) break;
                controlClick("读取下一页 / 刷新");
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
        library.delete(id);
        sessions(id).edit().clear().commit();
        proof.edit().clear().commit();
    }

    private Bundle execute(String phase) throws Exception {
        long start = SystemClock.elapsedRealtime();
        try {
            if (phase.equals("editor-scope-info") || phase.equals("editor-scope-remove")) {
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
                if (phase.equals("editor-scope-remove")) {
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
            if (phase.equals("editor-compiler")) {
                var doc = library.create();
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
                if (phase.equals("editor-seed")) seed();
                else if (phase.equals("editor-reconnect")) reconnect();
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
