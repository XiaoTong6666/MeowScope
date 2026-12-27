package io.github.xiaotong6666.meowscope.control;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.widget.*;
import io.github.xiaotong6666.meowscope.editor.EditorViews;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Root trace preparation and bounded timeline, reached from the same target deployment page. */
public final class RootTraceActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<String> loaded = new ArrayDeque<>();
    private final List<Button> buttons = new ArrayList<>();
    private TextView status, timeline;
    private EditText numbers, label;
    private String pkg, collector;
    private long cursor;
    private boolean destroyed;
    private Button export;
    private boolean exporting;
    private static final ThreadPoolExecutor EXPORTS = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(),
            runnable -> new Thread(runnable, "meowscope-trace-export"),
            new ThreadPoolExecutor.AbortPolicy());
    private static final int EXPORT = 6202;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        pkg = getIntent().getStringExtra("package");
        LinearLayout page = EditorViews.page(this, "Root syscall 观察");
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) {
            EditorViews.text(page, "请先选择目标包。");
            return;
        }
        EditorViews.text(page, "目标：" + pkg + "\n每次采集最多 60 秒。等待 READY 后再触发业务或启动新进程；关闭页面仍会采集到租约结束。");
        numbers = new EditText(this);
        numbers.setSingleLine(true);
        numbers.setHint("syscall 编号，英文逗号分隔");
        numbers.setText(
                Build.SUPPORTED_64_BIT_ABIS.length > 0 && Build.SUPPORTED_64_BIT_ABIS[0].startsWith("arm64")
                        ? "113,129,172"
                        : "39,62,228");
        page.addView(numbers);
        status = EditorViews.text(page, "默认观察 clock_gettime、kill、getpid。用户态 vDSO 调用不会产生内核事件。");
        buttons.add(EditorViews.button(page, "准备采集（申请 root）", () -> {
            String selected = numbers.getText().toString().trim();
            work(() -> {
                Bundle options = new Bundle();
                options.putString("package", pkg);
                options.putString("numbers", selected);
                options.putInt("seconds", 60);
                return ControlState.get(getApplicationContext()).startRootTrace(options);
            });
        }));
        buttons.add(EditorViews.button(page, "刷新状态 / 读取下一页", () -> read("read")));
        label = new EditText(this);
        label.setSingleLine(true);
        label.setHint("窗口标记，如 initialize-begin");
        page.addView(label);
        buttons.add(EditorViews.button(page, "记录窗口标记", () -> read("mark")));
        buttons.add(EditorViews.button(page, "停止并清理采集器", () -> read("stop")));
        buttons.add(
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
                                        .putExtra(Intent.EXTRA_TITLE, "meowscope-syscall-" + collector + ".jsonl"),
                                EXPORT);
                    } catch (ActivityNotFoundException missing) {
                        status.setText("系统文件保存界面不可用。");
                    }
                }));
        timeline = EditorViews.text(page, "");
        timeline.setTextIsSelectable(true);
        read("read");
    }

    private void read(String operation) {
        Bundle query = new Bundle();
        if (collector != null) query.putString("collector", collector);
        query.putLong("cursor", cursor);
        query.putInt("limit", 32);
        query.putString("label", label.getText().toString());
        work(() -> ControlState.get(getApplicationContext()).rootTrace(operation, query));
    }

    private void work(Callable<Bundle> operation) {
        for (Button button : buttons) button.setEnabled(false);
        worker.execute(() -> {
            Bundle response;
            try {
                response = operation.call();
            } catch (Exception failure) {
                response = io.github.xiaotong6666.meowscope.protocol.ControlProtocol.reply("ERROR", failure.toString());
            }
            Bundle result = response;
            runOnUiThread(() -> {
                if (destroyed) return;
                for (Button button : buttons) button.setEnabled(button != export || !exporting);
                try {
                    render(result);
                } catch (Exception malformed) {
                    status.setText("采集响应校验失败：" + malformed.getMessage());
                }
            });
        });
    }

    private void render(Bundle response) throws Exception {
        if (!"OK".equals(response.getString("code"))) {
            status.setText(response.getString("message"));
            return;
        }
        if ("RECOVERED".equals(response.getString("state"))) {
            status.setText(response.getString("message"));
            return;
        }
        if (!pkg.equals(response.getString("package"))) {
            status.setText("当前采集器属于其他目标包，请在对应页面停止。");
            return;
        }
        String current = response.getString("collector");
        if (!Objects.equals(current, collector)) {
            collector = current;
            cursor = 0;
            loaded.clear();
            timeline.setText("");
        }
        StringBuilder text = new StringBuilder(timeline.getText());
        for (String line : response.getStringArrayList("events")) {
            JSONObject row = new JSONObject(line);
            if (!collector.equals(row.getString("collector")) || row.getLong("sequence") <= cursor)
                throw new IllegalArgumentException("Event cursor/identity mismatch");
            cursor = row.getLong("sequence");
            if (loaded.size() == 512) loaded.removeFirst();
            loaded.addLast(line);
            text.append(cursor).append(" ").append(row.getString("type"));
            if ("EVENT".equals(row.getString("type")))
                text.append(" PID/TID ")
                        .append(row.getInt("pid"))
                        .append("/")
                        .append(row.getInt("tid"))
                        .append(" nr=")
                        .append(row.getInt("number"))
                        .append(" result=")
                        .append(row.opt("rawResult"))
                        .append(" ")
                        .append(row.getString("pairing"));
            if (row.has("coverage"))
                text.append(" ")
                        .append("BIRTH_BUFFERED".equals(row.getString("coverage")) ? "主线程创建时的记录已关联" : "接管前覆盖不完整");
            if (row.has("label")) text.append(" ").append(row.getString("label"));
            text.append('\n');
        }
        if (text.length() > 48000) text.delete(0, text.length() - 48000);
        timeline.setText(text);
        String stopped = "";
        if (response.containsKey("stopped")) {
            JSONObject report = new JSONObject(response.getString("stopped"));
            stopped = "\n内核丢失 " + report.optLong("kernelLost") + "；输出丢弃 " + report.optLong("outputDropped")
                    + "；未发送字节 " + report.optLong("outputUnsentBytes")
                    + (report.optBoolean("drainIncomplete") ? "；尾部排空不完整" : "")
                    + "；未配对 " + (report.optLong("unmatched") + report.optLong("pending"))
                    + "；清理" + (report.optBoolean("removed") ? "完成" : "未确认");
        }
        status.setText(response.getString("state") + "：" + response.getString("message") + "\n已读 " + cursor + "/"
                + response.getLong("latest") + "；控制端淘汰 " + response.getLong("dropped")
                + (response.getBoolean("gap") ? "；存在读取缺口" : "")
                + stopped);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EXPORT || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) return;
        List<String> snapshot = new ArrayList<>(loaded);
        Context app = getApplicationContext();
        WeakReference<RootTraceActivity> receiver = new WeakReference<>(this);
        exporting = true;
        export.setEnabled(false);
        try {
            EXPORTS.execute(() -> {
                String reportText;
                try (OutputStream output = app.getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("Cannot open export document");
                    for (String row : snapshot) output.write((row + "\n").getBytes(StandardCharsets.UTF_8));
                    reportText = "已导出 " + snapshot.size() + " 条已读取事件。";
                } catch (Exception failure) {
                    reportText = "导出失败：" + failure.getClass().getSimpleName();
                }
                String message = reportText;
                new Handler(Looper.getMainLooper()).post(() -> {
                    RootTraceActivity activity = receiver.get();
                    if (activity == null || activity.destroyed) return;
                    activity.exporting = false;
                    activity.export.setEnabled(true);
                    activity.status.setText(message);
                });
            });
        } catch (RejectedExecutionException busy) {
            exporting = false;
            export.setEnabled(true);
            status.setText("上次导出仍在写入，请稍后重试。");
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        worker.shutdown();
        super.onDestroy();
    }
}
