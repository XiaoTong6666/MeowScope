package io.github.xiaotong6666.meowscope.control;

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.*;
import android.system.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.editor.EditorViews;
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary;
import io.github.xiaotong6666.meowscope.protocol.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared DEPLOYMENT transport controls for private source documents and imported bundles. */
public final class ControlActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView output, artifactInfo;
    private EditText packageName, scriptName;
    private LinearLayout controls;
    private String scriptInput;
    private String documentId;
    private String reloadRequest;
    private ScriptLibrary.Document document;

    private android.content.SharedPreferences storage() {
        return getSharedPreferences(documentId == null ? "ui-control" : "ui-control-" + documentId, 0);
    }

    private Bundle importedArtifact, pending;
    private String importedName;
    private static final int OPEN_BUNDLE = 3103;
    private Spinner targetPicker;
    private Spinner deployMode, startupStage;
    private EditText startupProcess;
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
    private Button cancelImport;
    private static final Handler IMPORT_UI = new Handler(Looper.getMainLooper());
    // A non-cooperative remote query must not create one leaked thread/Activity per retry.
    private static final ThreadPoolExecutor IMPORTS = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(),
            runnable -> {
                Thread thread = new Thread(runnable, "meowscope-document-import");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private static final ThreadPoolExecutor IMPORT_CANCELLATIONS = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1),
            runnable -> {
                Thread thread = new Thread(runnable, "meowscope-document-cancel");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    private interface Work {
        String run() throws Exception;
    }

    private void action(LinearLayout layout, String name, Work work) {
        Button button = new Button(this);
        button.setText(name);
        layout.addView(button);
        button.setOnClickListener(v -> {
            actionBusy = true;
            uiEpoch++;
            packageInput = packageName.getText().toString().trim();
            scriptInput = document == null ? scriptName.getText().toString().trim() : document.scriptId();
            int position = targetPicker.getSelectedItemPosition();
            selection = position >= 0 && position < targets.size() ? new Bundle(targets.get(position)) : null;
            startupMode = deployMode.getSelectedItemPosition() != 0;
            terminateAfterDeploy = deployMode.getSelectedItemPosition() == 2;
            processInput = startupProcess.getText().toString().trim();
            stageInput = startupStage.getSelectedItemPosition() == 1
                    ? StartupProfile.Stage.PACKAGE_LOADED
                    : StartupProfile.Stage.PACKAGE_READY;
            // One UI operation at a time. The view snapshot belongs to this operation until its worker returns.
            layout.setEnabled(false);
            button.setEnabled(false);
            for (int i = 0; i < layout.getChildCount(); i++)
                layout.getChildAt(i).setEnabled(false);
            output.setText("处理中…");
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
                    output.setText(value);
                    actionBusy = false;
                    layout.setEnabled(true);
                    for (int i = 0; i < layout.getChildCount(); i++)
                        layout.getChildAt(i).setEnabled(true);
                    if (document != null) scriptName.setEnabled(false);
                    if (cancelImport != null)
                        cancelImport.setEnabled(importing != null && !importing.cancellation.canceled());
                });
            });
        });
    }

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (getActionBar() != null) getActionBar().hide();
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else
            getWindow()
                    .getDecorView()
                    .setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        documentId = getIntent().getStringExtra("documentId");
        if (documentId != null) {
            try {
                document = ScriptLibrary.get(this).load(documentId);
            } catch (Exception invalid) {
                Toast.makeText(this, "无法打开脚本：" + invalid.getMessage(), Toast.LENGTH_LONG)
                        .show();
                finish();
                return;
            }
        }
        var storage = storage();
        restoreState(storage);
        LinearLayout layout = new LinearLayout(this);
        controls = layout;
        layout.setOrientation(LinearLayout.VERTICAL);
        packageName = new EditText(this);
        packageName.setHint("目标包名");
        layout.addView(packageName);
        scriptName = new EditText(this);
        scriptName.setHint("脚本 ID");
        scriptName.setSingleLine(true);
        scriptName.setText(
                document == null ? storage.getString("selectedScriptId", "deployment") : document.scriptId());
        if (document != null) {
            scriptName.setEnabled(false);
            setTitle(document.title);
        }
        layout.addView(scriptName);
        output = new TextView(this);
        targetPicker = new Spinner(this);
        layout.addView(targetPicker);
        deployMode = new Spinner(this);
        deployMode.setAdapter(new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, new String[] {"立即生效", "下次启动生效", "发布并结束所选进程（下次启动加载）"
                }));
        layout.addView(deployMode);
        startupProcess = new EditText(this);
        startupProcess.setHint("启动进程名（留空使用包名，* 表示所有进程）");
        startupProcess.setSingleLine(true);
        layout.addView(startupProcess);
        startupStage = new Spinner(this);
        startupStage.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[] {
            "Application 创建前（默认）", "Factory 创建前（高级，API 29+）"
        }));
        layout.addView(startupStage);
        addTargetActions(layout);
        artifactInfo = new TextView(this);
        artifactInfo.setText(
                document != null
                        ? "源码脚本：" + document.title + "\n部署时将校验当前源码及编译产物。"
                        : importedArtifact == null ? "尚未选择外部 .dexs 脚本" : "所选脚本：" + importedName);
        layout.addView(artifactInfo);
        Button choose = new Button(this);
        choose.setText("选择预编译 .dexs 脚本");
        layout.addView(choose);
        if (document != null) choose.setVisibility(android.view.View.GONE);
        choose.setOnClickListener(v -> {
            try {
                startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("*/*"),
                        OPEN_BUNDLE);
            } catch (android.content.ActivityNotFoundException unavailable) {
                output.setText("系统文档选择器不可用，请启用后重试。");
            }
        });
        cancelImport = new Button(this);
        cancelImport.setText("取消文件导入");
        cancelImport.setEnabled(false);
        layout.addView(cancelImport);
        if (document != null) cancelImport.setVisibility(android.view.View.GONE);
        cancelImport.setOnClickListener(view -> {
            ImportJob job = importing;
            if (job == null) return;
            if (job.cancellation.cancel()) {
                output.setText("已请求取消文件导入，没有部署脚本；提供方未响应时，后台读取可能仍在收尾。");
                setImportControls(false);
            } else output.setText("文件读取已完成，正在保存选择；没有部署脚本。");
        });
        addScriptActions(layout);
        Button logPage = new Button(this);
        logPage.setText("打开目标日志页");
        layout.addView(logPage);
        Button observationPage = new Button(this);
        observationPage.setText("本次脚本观察时间线");
        layout.addView(observationPage);
        observationPage.setOnClickListener(v -> {
            if (latest == null) {
                output.setText("请先部署脚本或接管目标已有脚本。");
                return;
            }
            startActivity(new Intent(this, ObservationActivity.class).putExtras(new Bundle(latest)));
        });
        logPage.setOnClickListener(v -> {
            int position = targetPicker.getSelectedItemPosition();
            if (position < 0 || position >= targets.size()) {
                output.setText("请先刷新并选择已就绪目标");
                return;
            }
            Bundle target = targets.get(position);
            startActivity(new Intent(this, TargetLogsActivity.class)
                    .putExtra("instance", target.getString("instance"))
                    .putExtra("process", target.getString("process")));
        });
        layout.addView(output);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        EditorViews.applyInsets(scroll, 0);
        setContentView(scroll);
        scroll.requestApplyInsets();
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
            importedName = storage.getString("import.name", "已选择的 .dexs");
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

    private void addTargetActions(LinearLayout layout) {
        action(layout, "刷新连接与目标", () -> {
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
                targetPicker.setAdapter(
                        new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
            });
            return "LSP API " + info.getInt("api") + "\n已授权：" + info.getStringArrayList("scope") + "\n已就绪目标："
                    + list.size();
        });
        action(layout, "申请目标作用域", () -> {
            Bundle request = ControlState.get(this).requestScope(packageInput);
            if (request.getString("requestId") == null) return display(request);
            for (int i = 0; i < 100; i++) {
                Bundle result = ControlState.get(this).scopeResult(request.getString("requestId"));
                if (!"PENDING".equals(result.getString("code"))) return display(result);
                Thread.sleep(200);
            }
            return "授权请求仍待用户处理，请在 LSP 通知中确认；授权后需重启尚未注入的目标。";
        });
        action(layout, "移除目标作用域", () -> display(ControlState.get(this).removeScope(packageInput)));
        action(layout, "允许隔离子进程调试", () -> display(ControlState.get(this).enableDebugProcesses(packageInput, true)));
        action(layout, "关闭后续隔离子进程注入", () -> display(ControlState.get(this).enableDebugProcesses(packageInput, false)));
        action(layout, "Root syscall 观察", () -> {
            String pkg = packageInput;
            runOnUiThread(() -> {
                if (!destroyed) startActivity(new Intent(this, RootTraceActivity.class).putExtra("package", pkg));
            });
            return "已打开 syscall 采集准备页面。";
        });
    }

    private void addScriptActions(LinearLayout layout) {
        action(layout, "部署所选脚本", () -> {
            if (document != null) {
                if (pending != null) return "上次操作尚未确认，请先查询本次脚本状态。";
                Bundle compiled;
                try (InputStream input = ScriptLibrary.get(this).openCompiled(documentId)) {
                    compiled = ControlState.get(this).stage(input);
                }
                return deploySelected(compiled);
            }
            if (importedArtifact == null) return "请先选择预编译 .dexs 脚本。";
            return deploySelected(new Bundle(importedArtifact));
        });
        if (io.github.xiaotong6666.meowscope.BuildConfig.DEBUG && document == null)
            action(layout, "部署内置测试脚本", () -> {
                if (!"io.github.xiaotong6666.meowscope.testtarget"
                        .equals(selected().getString("package"))) return "内置示例仅适用于 meowscope 测试目标；其他目标请选择相应的 .dexs 脚本。";
                Bundle artifact;
                try (var in = getAssets().open("deployment-hook.dexs")) {
                    artifact = ControlState.get(this).stage(in);
                }
                return deploySelected(artifact);
            });
        action(layout, "停止本次脚本", () -> stopLatest(true));
        action(layout, "仅停止当前会话（保留启动配置）", () -> stopLatest(false));
        action(layout, "结束所选进程（保留启动配置）", () -> {
            String instance = selected().getString("instance");
            rememberProcessExit(instance);
            return display(ControlState.get(this).terminateTarget(instance));
        });
        action(layout, "查询上次进程退出结果", () -> {
            String instance = storage().getString("processExitInstance", null);
            return instance == null
                    ? "尚未请求结束进程。"
                    : display(ControlState.get(this).processExitResult(instance));
        });
        action(layout, "查询启动配置", () -> {
            Bundle configuration = ControlState.get(this).startupProfiles();
            if (!"OK".equals(configuration.getString("code"))) return "上次配置提交结果未确认，请重新发布或停用。";
            StringBuilder text = new StringBuilder();
            for (StartupProfile p : profiles())
                if (p.scriptId.equals(scriptInput))
                    text.append("已安排：")
                            .append(p.packageName)
                            .append(" / ")
                            .append(p.processName)
                            .append("，版本 ")
                            .append(p.generation)
                            .append("，配置 ")
                            .append(p.revision)
                            .append("，")
                            .append(p.stage)
                            .append('\n');
            return (text.length() == 0 ? "此脚本没有启动配置。" : text + "启动配置与当前会话分别确认；请用接管按钮查看在线版本。") + "\n待确认停止的目标实例："
                    + configuration.getInt("pendingStops");
        });
        action(layout, "停用启动配置并停止脚本", () -> disableMatchingStartup(true));
        action(layout, "接管目标已有脚本", () -> {
            Bundle query = selected();
            query.putString("scriptId", scriptInput);
            Bundle response = ControlState.get(this).route("current", query);
            if ("OK".equals(response.getString("code")) && response.getString("sessionId") != null)
                rememberLatest(response, response);
            return display(response);
        });
        action(layout, "查询本次脚本状态", () -> {
            if (pending != null) {
                Bundle query = new Bundle(pending);
                Bundle response = ControlState.get(this).route("result", query);
                acceptResponse(response, query);
                return display(response);
            }
            if (latest == null || latest.getString("sessionId") == null) return "没有本次部署的脚本";
            return display(ControlState.get(this).route("status", new Bundle(latest)));
        });
        action(layout, "放弃等待（不会停止脚本）", () -> {
            if (pending == null) return "没有未确认的请求。";
            clearPendingTracking();
            return "已清除本地等待，原请求是否执行仍未知；没有停止任何脚本。请确认目标状态后再操作。";
        });
        action(layout, "查看 Native 能力", () -> {
            Bundle response = ControlState.get(this).route("describe", selected());
            if (!"OK".equals(response.getString("code"))) return display(response);
            return "LSP Native API："
                    + (response.getInt("lspNativeApi") == 0 ? "按需加载，尚未初始化" : response.getInt("lspNativeApi"))
                    + "\n原生模块使用 LSP 的 C/C++ 接口；更换原生库需要重启目标。";
        });
        action(layout, "读取目标日志", () -> {
            Bundle query = selected();
            query.putInt("limit", 16);
            query.putLong("cursor", 0);
            Bundle response = ControlState.get(this).route("logs", query);
            if (!"OK".equals(response.getString("code"))) return display(response);
            StringBuilder lines = new StringBuilder();
            for (Bundle line : response.<Bundle>getParcelableArrayList("lines"))
                lines.append(line.getString("text")).append('\n');
            return lines.length() == 0 ? "暂无日志" : lines.toString();
        });
        action(layout, "Java 框架热重载（此目标全部脚本）", () -> {
            Bundle response = ControlState.get(this).reloadFramework(selected().getString("instance"), new Bundle());
            reloadRequest = response.getString("request");
            return display(response);
        });
        action(layout, "查询框架热重载结果", () -> {
            if (reloadRequest == null) return "本页尚未发起热重载请求。";
            Bundle response = ControlState.get(this).reloadFrameworkResult(reloadRequest);
            return display(response) + ("SUCCEEDED".equals(response.getString("code")) ? "\n请刷新目标并重新接管脚本。" : "");
        });
    }

    private String stopLatest(boolean disableFuture) throws Exception {
        String disabled = disableFuture ? disableMatchingStartup() : "仅停止当前会话；已有启动配置仍然有效。";
        Bundle session = latest;
        if (pending != null) {
            if (!"DEPLOY".equals(pending.getString("action"))) return "停止请求尚未确认，请先查询本次脚本状态。";
            if (pending.getString("sessionId") == null) return "部署尚未返回会话身份，请先查询；此时不能把旧会话当作本次部署停止。";
            session = new Bundle(pending);
        }
        if (session == null || session.getString("sessionId") == null) return disabled + "\n没有本次部署的脚本";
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
        if (pending != null) return "上次操作尚未确认，请先查询本次脚本状态；等待不表示未执行或已停止。";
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
        if (highWater == Long.MAX_VALUE) throw new IllegalStateException("脚本版本已达上限，请重启目标");
        long generation = highWater + 1;
        if (!prefs.edit()
                .putLong(key, generation)
                .putString("selectedScriptId", scriptInput)
                .commit()) throw new IllegalStateException("无法保存脚本版本");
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
                future = "下次启动版本已更新为 " + generation + "。\n当前实例：";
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
        if (pkg == null || pkg.isEmpty()) throw new IllegalStateException("请填写目标包名，或选择在线目标");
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
            if (!retry) return "没有启用的启动配置。";
            if (selection == null && (packageInput == null || packageInput.isEmpty())) return "没有启用的启动配置。";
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
        return text.length() == 0 ? "没有启用的启动配置。" : text.toString();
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
        if (!edit.commit()) throw new IllegalStateException("无法保存请求身份，尚未发送部署命令");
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
                throw new IllegalStateException("目标返回的待确认会话身份不匹配");
            token(response.getString("sessionId"));
            if ("OK".equals(code) && "ACTIVE".equals(response.getString("state"))) rememberLatest(response, command);
            else if (pending != null && pending.getString("sessionId") == null) {
                pending.putString("sessionId", response.getString("sessionId"));
                if (!storage()
                        .edit()
                        .putString("pending.sessionId", response.getString("sessionId"))
                        .commit()) throw new IllegalStateException("已取得待确认会话，但无法保存身份");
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
        if (!edit.commit()) throw new IllegalStateException("未能保存本地请求状态，请重新查询确认");
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != OPEN_BUNDLE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) {
            output.setText("请选择系统文档提供的脚本文件。");
            return;
        }
        if (importing != null) {
            output.setText("上次导入仍在收尾，请稍后重试；没有发送部署命令。");
            return;
        }
        ImportJob job = new ImportJob(getApplicationContext(), uri, this, ++uiEpoch);
        importing = job;
        setImportControls(true);
        output.setText("正在上传所选脚本，尚未部署…");
        try {
            IMPORTS.execute(job);
        } catch (RejectedExecutionException busy) {
            importing = null;
            setImportControls(false);
            output.setText("上一文档提供方仍未结束；请稍后重试或重启控制端。没有部署脚本。");
        }
    }

    private void setImportControls(boolean busy) {
        for (int i = 0; i < controls.getChildCount(); i++)
            controls.getChildAt(i).setEnabled(!busy);
        cancelImport.setEnabled(busy);
    }

    /** Cancellation remains independent of Activity and does not close an fd from under a native read. */
    static final class ImportCancellation {
        private static final int READING = 0, CANCELED = 1, SAVING = 2, DONE = 3;
        private final AtomicInteger phase = new AtomicInteger(READING);
        final CancellationSignal signal = new CancellationSignal();

        boolean cancel() {
            if (phase.get() == CANCELED) return true;
            if (!phase.compareAndSet(READING, CANCELED)) return false;
            try {
                IMPORT_CANCELLATIONS.execute(() -> {
                    try {
                        signal.cancel();
                    } catch (RuntimeException ignored) {
                    }
                });
            } catch (RejectedExecutionException busy) {
                // Local poll/read cancellation still applies. Remote provider cancellation is cooperative only.
            }
            return true;
        }

        void check() {
            if (phase.get() == CANCELED) throw new OperationCanceledException("Document import canceled");
        }

        void saving() {
            if (!phase.compareAndSet(READING, SAVING)) throw new OperationCanceledException("Document import canceled");
        }

        void done() {
            phase.compareAndSet(SAVING, DONE);
            phase.compareAndSet(READING, DONE);
        }

        boolean canceled() {
            return phase.get() == CANCELED;
        }
    }

    /** Owns the AFD on the reading thread. Nonblocking reads + finite poll cancel a still-open pipe. */
    static final class PollingDocumentInputStream extends InputStream {
        private final AssetFileDescriptor asset;
        private final FileDescriptor descriptor;
        private final boolean reopened;
        private final ImportCancellation cancellation;
        private long remaining;
        private boolean closed, eof;

        static PollingDocumentInputStream take(AssetFileDescriptor asset, ImportCancellation cancellation)
                throws IOException {
            try {
                return new PollingDocumentInputStream(asset, cancellation);
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    asset.close();
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        private PollingDocumentInputStream(AssetFileDescriptor asset, ImportCancellation cancellation)
                throws IOException {
            this.asset = asset;
            this.cancellation = cancellation;
            cancellation.check();
            remaining = asset.getDeclaredLength();
            if (remaining > MAX_UPLOAD) throw new IOException("Upload exceeds 8 MiB");
            FileDescriptor reading = asset.getFileDescriptor();
            boolean separate = false;
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    int flags = Os.fcntlInt(reading, OsConstants.F_GETFL, 0);
                    Os.fcntlInt(reading, OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
                } else {
                    // Public API 21 path. Reject descriptors (for example sockets) which cannot be reopened;
                    // never silently fall back to an uncancellable blocking read on older Android.
                    reading = Os.open(
                            "/proc/self/fd/" + asset.getParcelFileDescriptor().getFd(),
                            OsConstants.O_RDONLY | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC,
                            0);
                    separate = true;
                }
                try {
                    Os.lseek(reading, asset.getStartOffset(), OsConstants.SEEK_SET);
                } catch (ErrnoException notSeekable) {
                    if (asset.getStartOffset() != 0 || notSeekable.errno != OsConstants.ESPIPE) throw notSeekable;
                }
            } catch (ErrnoException failure) {
                if (separate)
                    try {
                        Os.close(reading);
                    } catch (ErrnoException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                throw new IOException("Cannot prepare nonblocking document descriptor", failure);
            }
            descriptor = reading;
            reopened = separate;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] bytes, int offset, int count) throws IOException {
            if (offset < 0 || count < 0 || offset > bytes.length - count) throw new IndexOutOfBoundsException();
            if (count == 0) return 0;
            if (eof) return -1;
            if (closed) throw new IOException("Document stream closed");
            cancellation.check();
            if (remaining == 0) return finish();
            StructPollfd poll = new StructPollfd();
            poll.fd = descriptor;
            poll.events = (short) (OsConstants.POLLIN | OsConstants.POLLHUP | OsConstants.POLLERR);
            while (true) {
                cancellation.check();
                try {
                    if (Os.poll(new StructPollfd[] {poll}, 100) == 0) continue;
                    if ((poll.revents & (OsConstants.POLLNVAL | OsConstants.POLLERR)) != 0)
                        throw new IOException("Document descriptor failed");
                    cancellation.check();
                    int length = remaining < 0 ? count : (int) Math.min(count, remaining);
                    int read = Os.read(descriptor, bytes, offset, length);
                    if (read == 0) return finish();
                    if (remaining > 0) remaining -= read;
                    return read;
                } catch (ErrnoException failure) {
                    if (failure.errno == OsConstants.EAGAIN || failure.errno == OsConstants.EINTR) continue;
                    throw new IOException("Document read failed", failure);
                }
            }
        }

        private int finish() throws IOException {
            eof = true;
            try {
                ParcelFileDescriptor descriptor = asset.getParcelFileDescriptor();
                if (descriptor.canDetectErrors()) descriptor.checkError();
                return -1;
            } finally {
                close();
            }
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            IOException failure = null;
            if (reopened) {
                try {
                    Os.close(descriptor);
                } catch (ErrnoException error) {
                    failure = new IOException("Cannot close document read descriptor", error);
                }
            }
            try {
                asset.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (failure != null) throw failure;
        }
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
                    throw new IllegalArgumentException("请选择 .dexs 脚本产物");
                if (name.length() > 200) throw new IllegalArgumentException("文件名过长");
                AssetFileDescriptor asset =
                        application.getContentResolver().openAssetFileDescriptor(uri, "r", cancellation.signal);
                if (asset == null) throw new IOException("无法读取所选文件");
                Bundle artifact;
                try (InputStream input = PollingDocumentInputStream.take(asset, cancellation)) {
                    artifact = ControlState.get(application).stage(input);
                }
                // Reading and every source descriptor have finished before durable selection publication.
                cancellation.saving();
                if (!application
                        .getSharedPreferences("ui-control", 0)
                        .edit()
                        .putString("import.file", artifact.getString("file"))
                        .putString("import.sha256", artifact.getString("sha256"))
                        .putInt("import.size", artifact.getInt("size"))
                        .putString("import.name", name)
                        .commit()) throw new IllegalStateException("无法保存上传产物");
                selected = artifact;
                selectedName = name;
                text = "已选择：" + name + "，" + artifact.getInt("size") + " 字节。请选择目标和脚本 ID，再点部署。";
            } catch (Exception failure) {
                text = cancellation.canceled()
                        ? "文件导入已取消，没有部署脚本。"
                        : "导入未完成：" + failure.getClass().getSimpleName();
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
                if (activity.uiEpoch == uiEpoch && !activity.actionBusy) activity.output.setText(message);
                activity.artifactInfo.setText(
                        activity.importedArtifact == null ? "尚未选择外部 .dexs 脚本" : "所选脚本：" + activity.importedName);
                if (!activity.actionBusy) activity.setImportControls(false);
            });
        }
    }

    private void rememberLatest(Bundle response, Bundle command) {
        if (!command.getString("instance").equals(response.getString("instance"))
                || !command.getString("scriptId").equals(response.getString("scriptId"))
                || command.getLong("generation") != response.getLong("generation"))
            throw new IllegalStateException("目标返回的会话身份不匹配");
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
                .commit()) throw new IllegalStateException("会话已更新，但无法保存；退出后可能需要重新确认状态");
    }

    private Bundle selected() {
        if (selection == null) throw new IllegalStateException("请先刷新并选择已就绪目标");
        return new Bundle(selection);
    }

    private String display(Bundle response) {
        String code = response.getString("code");
        if (response.getBoolean("startupArmed")) {
            Bundle exit = new Bundle(response);
            exit.remove("startupArmed");
            return "启动配置已发布，脚本版本 " + response.getLong("generation") + "，配置版本 " + response.getLong("revision") + "。\n"
                    + display(exit);
        }
        if ("PROCESS_EXITED".equals(code))
            return "已确认所选进程退出（PID " + response.getInt("pid") + "）。\n重新打开目标后加载启动配置；系统也可能自动拉起。其他进程需分别处理。";
        if ("EXIT_PENDING".equals(code) || "EXIT_UNCONFIRMED".equals(code)) return response.getString("message");
        if ("ARMED".equals(code))
            return "已安排下次启动，脚本版本 " + response.getLong("generation") + "，配置版本 " + response.getLong("revision")
                    + "。\n可用“结束所选进程”后重新打开目标，再刷新连接并接管已有脚本。";
        if ("APPROVED".equals(code)) return "作用域已授权；尚未注入的目标需要重启后刷新。";
        if ("DENIED".equals(code)) return "作用域申请未获批准。";
        if ("OK".equals(code)) {
            if (!response.containsKey("state")) return "操作已完成。";
            String text = "脚本状态：" + response.getString("state") + "，版本 " + response.getLong("generation")
                    + "\n本代清理完成：" + (response.getBoolean("complete") ? "是" : "否")
                    + "；待清理旧代：" + response.getInt("retiring");
            if (response.getLong("failureCount") > 0)
                text += "\n运行错误 " + response.getLong("failureCount") + " 次；最近阶段："
                        + response.getString("failurePhase", "") + "\n" + response.getString("message", "");
            return text;
        }
        if ("WAITING_FOR_TARGET".equals(code)) return "等待目标进程回应（可能处于后台冻结），尚未确认执行；目标恢复后请重新查询。";
        if ("REVOKE_PENDING".equals(code)) return "作用域已移除，正在等待目标确认停止；不能据此认为资源已释放。";
        if ("QUEUED".equals(code) || "RUNNING".equals(code)) return "目标仍在处理，尚未确认完成；请刷新状态。";
        return "操作未完成：" + code + "\n" + response.getString("message", "");
    }

    private void rememberProcessExit(String instance) {
        if (!storage().edit().putString("processExitInstance", instance).commit())
            throw new IllegalStateException("无法保存进程退出请求身份。");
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
    public void onDestroy() {
        destroyed = true;
        if (importing != null) importing.cancellation.cancel();
        worker.shutdownNow();
        super.onDestroy();
    }
}
