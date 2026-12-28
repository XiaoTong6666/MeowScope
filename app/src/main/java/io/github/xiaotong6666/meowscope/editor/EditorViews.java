package io.github.xiaotong6666.meowscope.editor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.view.View;
import android.widget.*;
import io.github.xiaotong6666.meowscope.control.ControlActivity;

/** Shared views and document actions for the controller pages. */
public final class EditorViews {
    private EditorViews() {}

    public static LinearLayout page(Activity activity, String title) {
        activity.setTitle(title);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(column);
        int padding = (int) (16 * activity.getResources().getDisplayMetrics().density);
        applyInsets(scroll, padding);
        activity.setContentView(scroll);
        scroll.requestApplyInsets();
        return column;
    }

    public static void applyInsets(View target, int padding) {
        target.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                view.setPadding(padding + bars.left, bars.top, padding + bars.right, padding + bars.bottom);
            } else
                view.setPadding(
                        padding + insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        padding + insets.getSystemWindowInsetRight(),
                        padding + insets.getSystemWindowInsetBottom());
            return insets;
        });
    }

    public static Button button(LinearLayout column, String label, Runnable action) {
        Button button = new Button(column.getContext());
        button.setText(label);
        column.addView(button);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    public static TextView text(LinearLayout column, String text) {
        TextView view = new TextView(column.getContext());
        view.setText(text);
        column.addView(view);
        return view;
    }

    public static void confirmDelete(Activity activity, ScriptLibrary.Document document, Runnable deleted) {
        boolean deployed = ScriptLibrary.get(activity).hasDeploymentRecord(document.id);
        String message = "删除「" + document.title + "」的本地源码、编译产物和原生库附件？此操作无法撤销。";
        if (CompilationManager.get(activity).owns(document.id)) message += "\n\n正在进行的编译也会取消。";
        if (deployed) message += "\n\n删除本地文件不会停止已部署的脚本或停用启动配置。删除后仍可从脚本库的“已删除源码的部署记录”进入管理，也可现在处理。";
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle("删除脚本？")
                .setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton(deployed ? "删除本地文件" : "删除", (confirmation, which) -> {
                    try {
                        var compiler = CompilationManager.get(activity);
                        synchronized (compiler) {
                            // Compiler input lives in a separate workspace; cancel fences its later publication.
                            if (compiler.owns(document.id) && !compiler.cancel(document.id))
                                throw new IllegalStateException("编译结果正在保存，请稍后再删除。");
                            ScriptLibrary.get(activity).delete(document.id);
                        }
                        Toast.makeText(activity, "已删除「" + document.title + "」", Toast.LENGTH_SHORT)
                                .show();
                        deleted.run();
                    } catch (Exception failure) {
                        Toast.makeText(activity, "删除未完成：" + failure.getMessage(), Toast.LENGTH_LONG)
                                .show();
                    }
                });
        if (deployed)
            dialog.setNeutralButton(
                    "管理部署",
                    (confirmation, which) -> activity.startActivity(
                            new Intent(activity, ControlActivity.class).putExtra("documentId", document.id)));
        dialog.show();
    }
}
