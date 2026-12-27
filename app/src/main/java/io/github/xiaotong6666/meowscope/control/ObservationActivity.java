package io.github.xiaotong6666.meowscope.control;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.editor.EditorViews;
import io.github.xiaotong6666.meowscope.protocol.ControlProtocol;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Bounded timeline for one exact process/session. Export includes only the explicitly read events. */
public final class ObservationActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final ThreadPoolExecutor EXPORTS = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(),
            r -> new Thread(r, "meowscope-observation-export"),
            new ThreadPoolExecutor.AbortPolicy());
    private final ArrayDeque<String> loaded = new ArrayDeque<>();
    private Bundle identity;
    private long cursor;
    private TextView status, timeline;
    private Button more, export;
    private boolean destroyed;
    private static final int EXPORT = 6201;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout page = EditorViews.page(this, "脚本观察时间线");
        identity = new Bundle();
        try {
            for (String key : new String[] {"instance", "sessionId", "scriptId"})
                identity.putString(key, getIntent().getStringExtra(key));
            ControlProtocol.token(identity.getString("instance"));
            ControlProtocol.token(identity.getString("sessionId"));
            ControlProtocol.scriptId(identity.getString("scriptId"));
            identity.putLong("generation", getIntent().getLongExtra("generation", 0));
            if (identity.getLong("generation") < 1) throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            EditorViews.text(page, "请从脚本控制页接管会话后打开。");
            return;
        }
        status = EditorViews.text(page, "每次读取最多 16 条；页面保留最近 512 条已读取事件。");
        more = EditorViews.button(page, "读取下一页 / 刷新", this::read);
        export = EditorViews.button(page, "导出已读取事件", () -> {
            if (loaded.isEmpty()) {
                status.setText("尚未读取事件。");
                return;
            }
            try {
                startActivityForResult(
                        new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/x-ndjson")
                                .putExtra(
                                        Intent.EXTRA_TITLE, "meowscope-" + identity.getString("sessionId") + ".jsonl"),
                        EXPORT);
            } catch (ActivityNotFoundException missing) {
                status.setText("系统文件保存界面不可用。");
            }
        });
        timeline = EditorViews.text(page, "");
        timeline.setTextIsSelectable(true);
        read();
    }

    private void read() {
        more.setEnabled(false);
        Bundle query = new Bundle(identity);
        query.putLong("cursor", cursor);
        query.putInt("limit", 16);
        worker.execute(() -> {
            Bundle response;
            try {
                response = ControlState.get(getApplicationContext()).route("events", query);
            } catch (Exception failure) {
                response = ControlProtocol.reply("ERROR", failure.getClass().getName());
            }
            Bundle result = response;
            runOnUiThread(() -> {
                if (destroyed) return;
                more.setEnabled(true);
                if (!"OK".equals(result.getString("code"))) {
                    status.setText("读取未完成：" + result.getString("code") + "。游标未前进，可稍后重试。");
                    return;
                }
                try {
                    ArrayList<String> rows = result.getStringArrayList("events");
                    List<JSONObject> parsed = new ArrayList<>();
                    long next = cursor;
                    for (String row : rows) {
                        JSONObject event = new JSONObject(row);
                        if (!identity.getString("instance").equals(event.getString("instance"))
                                || !identity.getString("sessionId").equals(event.getString("session"))
                                || !identity.getString("scriptId").equals(event.getString("script"))
                                || identity.getLong("generation") != event.getLong("generation")
                                || event.getLong("sequence") <= next
                                || event.getLong("sequence") > result.getLong("latest"))
                            throw new IllegalArgumentException("Event identity/cursor mismatch");
                        next = event.getLong("sequence");
                        parsed.add(event);
                    }
                    StringBuilder text = new StringBuilder(timeline.getText());
                    if (result.getBoolean("gap")) text.append("\n[部分早期事件已被缓冲区淘汰]\n");
                    for (int i = 0; i < parsed.size(); i++) {
                        JSONObject event = parsed.get(i);
                        text.append(event.getLong("sequence"))
                                .append("  ")
                                .append(event.getString("kind"))
                                .append("  ")
                                .append(event.getString("label"))
                                .append("  TID ")
                                .append(event.getInt("tid"))
                                .append("  窗口 ")
                                .append(event.getLong("window"))
                                .append("  ")
                                .append(event.getLong("durationNanos") / 1000)
                                .append(" μs\n");
                        if (loaded.size() == 512) loaded.removeFirst();
                        loaded.addLast(rows.get(i));
                    }
                    cursor = next;
                    if (text.length() > 48000)
                        text.delete(0, text.length() - 48000).insert(0, "[仅显示最近 48K 字符]\n");
                    timeline.setText(text);
                    status.setText("已读至 " + cursor + " / " + result.getLong("latest") + "；淘汰 "
                            + result.getLong("dropped") + "；观察错误 "
                            + result.getLong("errors") + "。导出只包含已读取的 " + loaded.size() + " 条事件。");
                } catch (Throwable malformed) {
                    status.setText("事件数据校验失败，请重新读取。");
                }
            });
        });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EXPORT || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme()) || loaded.isEmpty()) {
            status.setText("没有可导出的事件，请重新读取。");
            return;
        }
        export.setEnabled(false);
        status.setText("正在写入已读取事件…");
        Context application = getApplicationContext();
        List<String> snapshot = new ArrayList<>(loaded);
        WeakReference<ObservationActivity> receiver = new WeakReference<>(this);
        try {
            EXPORTS.execute(new ExportJob(application, uri, snapshot, receiver));
        } catch (RejectedExecutionException busy) {
            export.setEnabled(true);
            status.setText("上次导出仍在写入，请稍后重试。");
        }
    }

    private static final class ExportJob implements Runnable {
        final Context application;
        final Uri uri;
        final List<String> rows;
        final WeakReference<ObservationActivity> receiver;

        ExportJob(Context app, Uri uri, List<String> rows, WeakReference<ObservationActivity> receiver) {
            application = app;
            this.uri = uri;
            this.rows = rows;
            this.receiver = receiver;
        }

        public void run() {
            String outcome;
            try (OutputStream output = application.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("No output stream");
                for (String row : rows) {
                    output.write(row.getBytes(StandardCharsets.UTF_8));
                    output.write('\n');
                }
                output.flush();
                outcome = "已导出 " + rows.size() + " 条已读取事件。";
            } catch (Exception failure) {
                outcome = "导出未完成：" + failure.getClass().getSimpleName();
            }
            String text = outcome;
            new Handler(Looper.getMainLooper()).post(() -> {
                ObservationActivity activity = receiver.get();
                if (activity == null || activity.destroyed) return;
                activity.export.setEnabled(true);
                activity.status.setText(text);
            });
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        worker.shutdownNow();
        super.onDestroy();
    }
}
