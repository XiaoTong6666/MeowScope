package io.github.xiaotong6666.meowscope.editor;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import io.github.xiaotong6666.meowscope.control.ControlActivity;
import io.github.xiaotong6666.meowscope.editor.DocumentImport.ImportCancellation;
import io.github.xiaotong6666.meowscope.editor.DocumentImport.PollingDocumentInputStream;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class ScriptEditorActivity extends Activity implements CompilationManager.Listener {
    private String documentId;
    private ScriptLibrary.Document saved;
    private String editRevision;
    private EditText title, entry, source;
    private TextView status;
    private LinearLayout diagnostics;
    private Button compile, cancel, deploy;
    private Button addNative, cancelNative;
    private LinearLayout nativeLibraries;
    private TextView nativeStatus;
    private List<ScriptLibrary.NativeAttachment> renderedLibraries;
    private NativeImport importing;
    private static final int OPEN_NATIVE = 3104;
    private static final Handler IMPORT_UI = new Handler(Looper.getMainLooper());
    private CompilationManager manager;
    private boolean ready;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(
                            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::requestBack);
        LinearLayout page = EditorViews.page(this, "脚本编辑");
        try {
            documentId = getIntent().getStringExtra("documentId");
            saved = ScriptLibrary.get(this).load(documentId);
            editRevision = state == null ? saved.editRevision() : state.getString("editRevision", saved.editRevision());
            setTitle(saved.language.label + (saved.language.nativeCode() ? " 原生模块" : " 脚本"));
            manager = CompilationManager.get(this);
            title = input(page, "脚本名称", "title", 80);
            entry = input(page, saved.language.nativeCode() ? "加载入口（自动生成）" : "入口完整类名", "entry", 200);
            if (saved.language.nativeCode()) {
                entry.setEnabled(false);
                EditorViews.text(
                        page,
                        "单文件 C17 / C++17，支持 NDK 标准头文件和 lsp_native_api.h。\n"
                                + "导出 native_init，编译为当前设备 ABI 的 .so 并自动打包。需要提前加载时选择下次启动生效。");
            }
            source = input(page, saved.language.label + " 源码", "source", 128 * 1024);
            source.setSingleLine(false);
            source.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            source.setTypeface(Typeface.MONOSPACE);
            source.setTextSize(14);
            source.setMinLines(14);
            source.setHorizontallyScrolling(true);
            source.setGravity(android.view.Gravity.TOP);
            title.setText(state == null ? saved.title : state.getString("title", saved.title));
            entry.setText(state == null ? saved.entry : state.getString("entry", saved.entry));
            source.setText(state == null ? saved.source : state.getString("source", saved.source));
            status = EditorViews.text(page, "");
            EditorViews.button(page, "保存源码", () -> save());
            EditorViews.button(page, "重新读取已保存源码", () -> {
                if (dirty())
                    new AlertDialog.Builder(this)
                            .setMessage("放弃当前未保存的修改，读取脚本库中的最新源码？")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("重新读取", (dialog, which) -> reload())
                            .show();
                else reload();
            });
            compile = EditorViews.button(page, "保存并编译", () -> {
                if (save())
                    try {
                        manager.compile(saved);
                        refresh();
                    } catch (Exception failure) {
                        status.setText(failure.getMessage());
                    }
            });
            cancel = EditorViews.button(page, "取消编译", () -> {
                manager.cancel(documentId);
                refresh();
            });
            deploy = EditorViews.button(page, "选择目标、部署与停止", () -> {
                if (save()) startActivity(new Intent(this, ControlActivity.class).putExtra("documentId", documentId));
            });
            EditorViews.button(page, "删除脚本", () -> {
                if (importing != null) {
                    Toast.makeText(this, "请先取消原生库导入或等待导入完成。", Toast.LENGTH_LONG).show();
                    return;
                }
                EditorViews.confirmDelete(this, saved, this::finish);
            });
            EditorViews.text(page, "原生库附件");
            if (saved.language.nativeCode()) EditorViews.text(page, "当前源码会自动编译为 LSP 入口库；下方用于添加额外的预编译库。");
            EditorViews.text(
                    page,
                    "添加已编译的 .so，自动识别 arm64-v8a / x86_64。同 ABI 同名库会替换，编译时与脚本一起打包。\n"
                            + "勾选导出 native_init 的 LSP 入口库；依赖库不勾选。原生加载需要 Android 10+ 和 LSP Native API v2。");
            addNative = EditorViews.button(page, "添加原生库 (.so)", () -> {
                if (!save()) return;
                try {
                    startActivityForResult(
                            new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("*/*"),
                            OPEN_NATIVE);
                } catch (ActivityNotFoundException unavailable) {
                    nativeStatus.setText("系统文档选择器不可用，请启用后重试。");
                }
            });
            cancelNative = EditorViews.button(page, "取消原生库导入", () -> {
                NativeImport job = importing;
                if (job != null && job.cancellation.cancel()) nativeStatus.setText("正在取消原生库导入…");
            });
            nativeStatus = EditorViews.text(page, "");
            nativeLibraries = new LinearLayout(this);
            nativeLibraries.setOrientation(LinearLayout.VERTICAL);
            page.addView(nativeLibraries);
            EditorViews.button(
                    page,
                    "预编译库与 DartPlant 用法",
                    () -> new AlertDialog.Builder(this)
                            .setTitle("原始 LSP Native API")
                            .setMessage("1. 在电脑上编译原生模块；DartPlant 使用带 LSP native_init 适配器的构建。\n"
                                    + "2. 添加主库和同 ABI 的依赖库，勾选入口库。\n"
                                    + "3. 在脚本入口类加载库，按库提供的 JNI 声明调用。加载代码可从下方每个库的按钮复制。\n"
                                    + "4. 保存并编译，再选择目标部署。需要早加载时选择“下次启动生效”。更新原生库后选择“发布并结束所选进程”，重新打开目标。\n\n"
                                    + "C/C++ 文档也能添加依赖库，并复制 dlopen 加载代码。需要 Java/JNI 绑定的库可使用 Kotlin 加载脚本。\n"
                                    + "DartPlant 的 VM 适配和 JNI 声明需要与库本身匹配。停止脚本不等于卸载原生库。")
                            .setPositiveButton("知道了", null)
                            .show());
            EditorViews.text(page, "编译诊断（点击定位源码）");
            diagnostics = new LinearLayout(this);
            diagnostics.setOrientation(LinearLayout.VERTICAL);
            page.addView(diagnostics);
            TextWatcher changes = new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    refresh();
                }

                public void afterTextChanged(Editable text) {}
            };
            title.addTextChangedListener(changes);
            entry.addTextChangedListener(changes);
            source.addTextChangedListener(changes);
            ready = true;
            refresh();
            if (getIntent().getBooleanExtra("nativeLibraries", false))
                addNative.post(() -> addNative.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, addNative.getWidth(), addNative.getHeight()), true));
        } catch (Exception failure) {
            EditorViews.text(page, "无法打开脚本：" + failure.getMessage());
        }
    }

    private EditText input(LinearLayout page, String hint, String tag, int max) {
        EditorViews.text(page, hint);
        EditText input = new EditText(this);
        input.setTag(tag);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(max)});
        page.addView(input);
        return input;
    }

    private boolean dirty() {
        return !title.getText().toString().equals(saved.title)
                || !entry.getText().toString().equals(saved.entry)
                || !source.getText().toString().equals(saved.source);
    }

    private boolean save() {
        try {
            saved = ScriptLibrary.get(this)
                    .save(
                            documentId,
                            title.getText().toString(),
                            entry.getText().toString().trim(),
                            source.getText().toString(),
                            editRevision);
            editRevision = saved.editRevision();
            refresh();
            return true;
        } catch (Exception failure) {
            status.setText("保存失败：" + failure.getMessage());
            return false;
        }
    }

    private void reload() {
        try {
            saved = ScriptLibrary.get(this).load(documentId);
            editRevision = saved.editRevision();
            title.setText(saved.title);
            entry.setText(saved.entry);
            source.setText(saved.source);
            refresh();
        } catch (Exception failure) {
            status.setText("读取失败：" + failure.getMessage());
        }
    }

    private void refresh() {
        if (!ready) return;
        boolean changed = dirty();
        compile.setEnabled(!manager.busy() && importing == null);
        cancel.setEnabled(manager.owns(documentId));
        // Stop/status remain reachable before compilation, but stale binaries cannot be deployed there.
        deploy.setEnabled(!changed && importing == null);
        addNative.setEnabled(importing == null);
        cancelNative.setEnabled(importing != null);
        renderNativeLibraries();
        String progress = manager.message(documentId);
        status.setText((changed ? "有未保存的修改。" : saved.compiled() ? "当前源码已编译。" : "源码已保存，尚无匹配的编译产物。")
                + (progress.isEmpty() ? "" : "\n" + progress));
        diagnostics.removeAllViews();
        if (changed) {
            EditorViews.text(diagnostics, "保存并编译后显示当前源码的诊断。");
            return;
        }
        try {
            JSONArray items = new JSONArray(saved.diagnostics);
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                int line = item.optInt("line", -1), column = item.optInt("column", -1);
                TextView row = EditorViews.text(
                        diagnostics,
                        item.getString("stage") + " " + item.getString("severity")
                                + (line > 0 ? " · " + line + ":" + column : "") + "\n" + item.getString("message")
                                + "\n");
                row.setOnClickListener(v -> locate(line, column));
            }
        } catch (JSONException failure) {
            EditorViews.text(diagnostics, "诊断记录无法读取，请重新编译。");
        }
    }

    private void renderNativeLibraries() {
        if (renderedLibraries != saved.nativeLibraries) {
            nativeLibraries.removeAllViews();
            renderedLibraries = saved.nativeLibraries;
            if (renderedLibraries.isEmpty()) EditorViews.text(nativeLibraries, "尚未添加原生库。");
            for (ScriptLibrary.NativeAttachment library : renderedLibraries) {
                EditorViews.text(nativeLibraries, library.name + " · " + library.abi + " · " + library.size + " 字节");
                CheckBox entry = new CheckBox(this);
                entry.setText("LSP 原生入口 · " + library.name);
                entry.setTag("native-entry:" + library.abi + "/" + library.name);
                entry.setChecked(library.entry);
                nativeLibraries.addView(entry);
                entry.setOnCheckedChangeListener((button, checked) -> {
                    try {
                        saved = ScriptLibrary.get(this).nativeEntry(documentId, library.name, checked, editRevision);
                        editRevision = saved.editRevision();
                        nativeStatus.setText("入口配置已保存，请重新编译。");
                    } catch (Exception failure) {
                        renderedLibraries = null;
                        nativeStatus.setText("入口配置未完成：" + failure.getMessage());
                    }
                    refresh();
                });
                EditorViews.button(nativeLibraries, "复制加载代码 · " + library.name, () -> {
                    String code;
                    try {
                        code = saved.nativeLoadingCode(library.name);
                    } catch (Exception invalid) {
                        nativeStatus.setText("加载代码生成失败：" + invalid.getMessage());
                        return;
                    }
                    getSystemService(android.content.ClipboardManager.class)
                            .setPrimaryClip(ClipData.newPlainText("Native load", code));
                    nativeStatus.setText(
                            saved.language.nativeCode() ? "加载代码已复制，请按库的原生接口使用并管理句柄。" : "加载代码已复制，请放入脚本入口类；JNI 声明须与库匹配。");
                });
                EditorViews.button(nativeLibraries, "移除 " + library.name + " (" + library.abi + ")", () -> {
                    try {
                        saved = ScriptLibrary.get(this)
                                .removeNativeLibrary(documentId, library.abi, library.name, editRevision);
                        editRevision = saved.editRevision();
                        nativeStatus.setText("原生库已移除，请重新编译。");
                    } catch (Exception failure) {
                        nativeStatus.setText("移除未完成：" + failure.getMessage());
                    }
                    refresh();
                });
            }
        }
        for (int i = 0; i < nativeLibraries.getChildCount(); i++)
            nativeLibraries.getChildAt(i).setEnabled(importing == null);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != OPEN_NATIVE || result != RESULT_OK || data == null || data.getData() == null) return;
        if (importing != null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) {
            nativeStatus.setText("请选择系统文档提供的 .so 文件。");
            return;
        }
        NativeImport job = new NativeImport(getApplicationContext(), documentId, editRevision, uri, this);
        importing = job;
        nativeStatus.setText("正在读取并校验原生库…");
        refresh();
        try {
            DocumentImport.execute(job);
        } catch (RejectedExecutionException busy) {
            importing = null;
            nativeStatus.setText("上一文档提供方仍未结束，请稍后重试或重启控制端。");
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
                NativeLibraryFile.path("arm64-v8a", name);
                cancellation.check();
                var asset = resolver.openAssetFileDescriptor(uri, "r", cancellation.signal);
                if (asset == null) throw new IOException("无法读取所选文件");
                byte[] bytes;
                try (InputStream input = PollingDocumentInputStream.take(asset, cancellation)) {
                    bytes = ScriptLibrary.readBounded(input, ScriptCompiler.MAX_OUTPUT_BYTES);
                }
                cancellation.saving();
                ScriptLibrary.get(application).addNativeLibrary(id, name, bytes, editRevision);
                message = "已添加 " + name + "，请确认入口库并重新编译。";
            } catch (Exception failure) {
                message = cancellation.canceled() ? "原生库导入已取消。" : "原生库导入失败：" + failure.getMessage();
            } finally {
                cancellation.done();
            }
            String text = message;
            IMPORT_UI.post(() -> {
                ScriptEditorActivity activity = owner.get();
                if (activity == null || activity.isDestroyed() || activity.importing != this) return;
                activity.importing = null;
                activity.changed();
                activity.nativeStatus.setText(text);
            });
        }
    }

    @Override
    public void onDestroy() {
        if (importing != null) importing.cancellation.cancel();
        super.onDestroy();
    }

    private void locate(int line, int column) {
        if (line < 1) return;
        String text = source.getText().toString();
        int offset = 0;
        for (int i = 1; i < line; i++) {
            int next = text.indexOf('\n', offset);
            if (next < 0) break;
            offset = next + 1;
        }
        int end = text.indexOf('\n', offset);
        if (end < 0) end = text.length();
        source.requestFocus();
        source.setSelection(Math.min(end, offset + Math.max(0, column - 1)));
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
                title.setText(saved.title);
                entry.setText(saved.entry);
                source.setText(saved.source);
            }
            refresh();
        } catch (Exception failure) {
            status.setText("读取编译状态失败：" + failure.getMessage());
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
        if (manager != null) manager.unlisten(this);
        super.onStop();
    }

    @Override
    public void onSaveInstanceState(Bundle state) {
        if (ready) {
            state.putString("title", title.getText().toString());
            state.putString("entry", entry.getText().toString());
            state.putString("source", source.getText().toString());
            state.putString("editRevision", editRevision);
        }
        super.onSaveInstanceState(state);
    }

    @Override
    @android.annotation.SuppressLint("GestureBackNavigation")
    public void onBackPressed() {
        requestBack();
    }

    private void requestBack() {
        if (!ready || !dirty()) {
            finish();
            return;
        }
        new AlertDialog.Builder(this)
                .setMessage("源码尚未保存")
                .setPositiveButton("保存并返回", (dialog, which) -> {
                    if (save()) finish();
                })
                .setNegativeButton("放弃修改", (dialog, which) -> finish())
                .setNeutralButton("继续编辑", null)
                .show();
    }
}
