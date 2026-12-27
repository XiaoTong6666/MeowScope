package io.github.xiaotong6666.meowscope.editor;

import android.app.*;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.control.ControlActivity;
import org.json.*;

public final class ScriptEditorActivity extends Activity implements CompilationManager.Listener {
    private String documentId;
    private ScriptLibrary.Document saved;
    private EditText title, entry, source;
    private TextView status;
    private LinearLayout diagnostics;
    private Button compile, cancel, deploy;
    private CompilationManager manager;
    private boolean ready;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(
                            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::requestBack);
        LinearLayout page = EditorViews.page(this, "Java 脚本");
        try {
            documentId = getIntent().getStringExtra("documentId");
            saved = ScriptLibrary.get(this).load(documentId);
            manager = CompilationManager.get(this);
            title = input(page, "脚本名称", "title", 80);
            entry = input(page, "入口完整类名", "entry", 200);
            source = input(page, "Java 源码", "source", 128 * 1024);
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
                            source.getText().toString());
            refresh();
            return true;
        } catch (Exception failure) {
            status.setText("保存失败：" + failure.getMessage());
            return false;
        }
    }

    private void refresh() {
        if (!ready) return;
        boolean changed = dirty();
        compile.setEnabled(!manager.busy());
        cancel.setEnabled(manager.owns(documentId));
        // Stop/status remain reachable before compilation, but stale binaries cannot be deployed there.
        deploy.setEnabled(!changed);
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
            saved = ScriptLibrary.get(this).load(documentId);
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
