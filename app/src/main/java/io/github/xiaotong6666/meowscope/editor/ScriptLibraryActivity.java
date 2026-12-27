package io.github.xiaotong6666.meowscope.editor;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import io.github.xiaotong6666.meowscope.control.ControlActivity;

public final class ScriptLibraryActivity extends Activity {
    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
    }

    @Override
    public void onResume() {
        super.onResume();
        LinearLayout page = EditorViews.page(this, "meowscope · 脚本库");
        EditorViews.text(page, "在手机上编写 Java 脚本，编译后选择已授权的目标进程。\nJava 17 · Android API 35 · script-api 1");
        EditorViews.button(page, "新建 Java 脚本", () -> {
            try {
                open(ScriptLibrary.get(this).create().id);
            } catch (Exception failure) {
                android.widget.Toast.makeText(this, failure.getMessage(), android.widget.Toast.LENGTH_LONG)
                        .show();
            }
        });
        EditorViews.button(page, "连接、作用域与外部 .dexs", () -> startActivity(new Intent(this, ControlActivity.class)));
        try {
            var documents = ScriptLibrary.get(this).list();
            if (documents.isEmpty()) EditorViews.text(page, "还没有脚本，点击新建开始。");
            for (var doc : documents)
                EditorViews.button(
                        page,
                        doc.title + "\n" + (doc.compiled() ? "已编译" : "待编译") + " · " + doc.entry,
                        () -> open(doc.id));
        } catch (Exception failure) {
            EditorViews.text(page, "读取脚本库失败：" + failure.getMessage());
        }
    }

    private void open(String id) {
        startActivity(new Intent(this, ScriptEditorActivity.class).putExtra("documentId", id));
    }
}
