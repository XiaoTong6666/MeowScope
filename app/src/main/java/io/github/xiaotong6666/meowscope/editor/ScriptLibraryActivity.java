package io.github.xiaotong6666.meowscope.editor;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import io.github.xiaotong6666.meowscope.control.ControlActivity;
import io.github.xiaotong6666.meowscope.mcp.McpActivity;

public final class ScriptLibraryActivity extends Activity {
    @Override
    public void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        boolean nativePage = getIntent().getBooleanExtra("nativeModules", false);
        LinearLayout page = EditorViews.page(this, nativePage ? "C/C++ 原生模块" : "meowscope · 脚本库");
        EditorViews.text(
                page,
                nativePage
                        ? "直接编写 C 或 C++，在手机上编译并部署到已授权进程。\nClang 21 · C17 / C++17 · LSP Native API"
                        : "在手机上编写 Java 或 Kotlin 脚本，或进入 C/C++ 原生模块。\nJava 17 · Kotlin 2.5 · Android API 35");
        for (ScriptCompiler.Language language : ScriptCompiler.Language.values())
            if (language.nativeCode() == nativePage)
                EditorViews.button(
                        page, "新建 " + language.label + (nativePage ? " 模块" : " 脚本"), () -> create(language, false));
        if (!nativePage)
            EditorViews.button(
                    page,
                    "C/C++ 原生模块",
                    () -> startActivity(new Intent(this, ScriptLibraryActivity.class).putExtra("nativeModules", true)));
        else
            EditorViews.button(
                    page,
                    "预编译 .so / DartPlant",
                    () -> new android.app.AlertDialog.Builder(this)
                            .setTitle("原生模块与脚本一起部署")
                            .setMessage("在 Java/Kotlin 编辑器中添加已编译的 .so、选择 LSP 原生入口，然后保存并编译。\n"
                                    + "DartPlant 复用相同入口，使用它自己的 LSP 适配库和 JNI 声明。\n"
                                    + "已有完整 .dexs 可以直接导入；原生库更新使用发布配置并结束目标进程，下次启动加载。")
                            .setPositiveButton(
                                    "新建 Kotlin 加载脚本", (dialog, which) -> create(ScriptCompiler.Language.KOTLIN, true))
                            .setNeutralButton(
                                    "导入 .dexs",
                                    (dialog, which) -> startActivity(new Intent(this, ControlActivity.class)))
                            .setNegativeButton("关闭", null)
                            .show());
        EditorViews.button(page, "连接、作用域与外部 .dexs（含原生库）", () -> startActivity(new Intent(this, ControlActivity.class)));
        if (!nativePage) EditorViews.button(page, "HTTP MCP", () -> startActivity(new Intent(this, McpActivity.class)));
        try {
            var documents = ScriptLibrary.get(this).list();
            if (documents.stream().noneMatch(doc -> doc.language.nativeCode() == nativePage))
                EditorViews.text(page, nativePage ? "还没有原生模块，点击新建开始。" : "还没有脚本，点击新建开始。");
            for (var doc : documents)
                if (doc.language.nativeCode() == nativePage) {
                    LinearLayout row = new LinearLayout(this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    page.addView(row);
                    Button open = EditorViews.button(
                            row,
                            doc.title + "\n" + doc.language.label + " · " + (doc.compiled() ? "已编译" : "待编译"),
                            () -> open(doc.id));
                    open.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                    Button delete =
                            EditorViews.button(row, "删除", () -> EditorViews.confirmDelete(this, doc, this::render));
                    delete.setTag("delete-document:" + doc.id);
                    delete.setContentDescription("删除脚本「" + doc.title + "」");
                }
            var records = ScriptLibrary.get(this).deletedDeployments();
            if (!records.isEmpty()) {
                EditorViews.text(page, "已删除源码的部署记录");
                EditorViews.text(page, "记录包含 Java、Kotlin 和原生模块；进入后可查询、停止或停用启动配置。保留记录不表示脚本仍在运行。");
                for (var record : records.entrySet())
                    EditorViews.button(
                                    page,
                                    record.getValue() + "\n管理部署 · 本地源码已删除",
                                    () -> startActivity(new Intent(this, ControlActivity.class)
                                            .putExtra("documentId", record.getKey())))
                            .setTag("deployment-record:" + record.getKey());
            }
        } catch (Exception failure) {
            EditorViews.text(page, "读取脚本库失败：" + failure.getMessage());
        }
    }

    private void create(ScriptCompiler.Language language, boolean attachments) {
        try {
            String id = ScriptLibrary.get(this).create(language).id;
            startActivity(new Intent(this, ScriptEditorActivity.class)
                    .putExtra("documentId", id)
                    .putExtra("nativeLibraries", attachments));
        } catch (Exception failure) {
            android.widget.Toast.makeText(this, failure.getMessage(), android.widget.Toast.LENGTH_LONG)
                    .show();
        }
    }

    private void open(String id) {
        startActivity(new Intent(this, ScriptEditorActivity.class).putExtra("documentId", id));
    }
}
