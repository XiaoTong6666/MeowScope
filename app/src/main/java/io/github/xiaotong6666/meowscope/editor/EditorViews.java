package io.github.xiaotong6666.meowscope.editor;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.widget.*;

/** Small shared layout helper for the controller pages. */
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
}
