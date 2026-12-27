package io.github.xiaotong6666.meowscope.control;

import android.app.Activity;
import android.os.Bundle;
import android.widget.*;
import io.github.xiaotong6666.meowscope.editor.EditorViews;
import io.github.xiaotong6666.meowscope.protocol.ControlProtocol;
import java.util.ArrayList;
import java.util.concurrent.*;

/** Cursor is scoped to an immutable target startup instance; errors never consume it. */
public final class TargetLogsActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String instance;
    private long cursor;
    private TextView status, lines;
    private Button more;
    private boolean destroyed;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout page = EditorViews.page(this, "目标日志");
        instance = getIntent().getStringExtra("instance");
        try {
            ControlProtocol.token(instance);
        } catch (Exception invalid) {
            EditorViews.text(page, "请从目标控制页打开日志。");
            return;
        }
        status = EditorViews.text(page, getIntent().getStringExtra("process"));
        more = EditorViews.button(page, "读取下一页 / 刷新", this::read);
        lines = EditorViews.text(page, "");
        lines.setTextIsSelectable(true);
        if (saved != null) {
            cursor = saved.getLong("cursor");
            lines.setText(saved.getString("lines", ""));
        }
        read();
    }

    private void read() {
        more.setEnabled(false);
        Bundle query = new Bundle();
        query.putString("instance", instance);
        query.putLong("cursor", cursor);
        query.putInt("limit", 32);
        worker.execute(() -> {
            Bundle response;
            try {
                response = ControlState.get(getApplicationContext()).route("logs", query);
            } catch (Exception failure) {
                response = new Bundle();
                response.putString("code", "ERROR");
                response.putString("message", failure.getMessage());
            }
            Bundle result = response;
            runOnUiThread(() -> {
                if (destroyed) return;
                more.setEnabled(true);
                if (!"OK".equals(result.getString("code"))) {
                    status.setText("读取未完成：" + result.getString("code") + "\n" + result.getString("message", "")
                            + "\n游标未前进，可稍后重试。");
                    return;
                }
                StringBuilder text = new StringBuilder(lines.getText());
                if (result.getBoolean("gap")) text.append("\n[部分早期日志已被目标缓冲区淘汰]\n");
                ArrayList<Bundle> entries = result.getParcelableArrayList("lines");
                if (entries != null)
                    for (Bundle line : entries) {
                        text.append(line.getLong("sequence"))
                                .append("  ")
                                .append(line.getString("text"))
                                .append('\n');
                        cursor = line.getLong("sequence");
                    }
                if (text.length() > 48000) text.delete(0, text.length() - 48000).insert(0, "[页面仅保留最近 48K 字符]\n");
                lines.setText(text);
                status.setText(
                        "已读至 " + cursor + " · 目标保留 " + result.getLong("oldest") + "～" + result.getLong("latest"));
            });
        });
    }

    @Override
    public void onSaveInstanceState(Bundle state) {
        state.putLong("cursor", cursor);
        if (lines != null) state.putString("lines", lines.getText().toString());
        super.onSaveInstanceState(state);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        worker.shutdownNow();
        super.onDestroy();
    }
}
