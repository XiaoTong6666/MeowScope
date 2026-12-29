package io.github.xiaotong6666.meowscope.mcp;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.text.InputType;
import android.widget.*;
import io.github.xiaotong6666.meowscope.editor.EditorViews;
import org.json.JSONObject;

public final class McpActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private EditText port;
    private TextView status;
    private Button start, stop, copy, copyToken;
    private McpService.Snapshot displayed;
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            update();
            main.postDelayed(this, 500);
        }
    };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        var page = EditorViews.page(this, "HTTP MCP");
        EditorViews.text(page, "让本机或网络中的 HTTP MCP Agent 编辑脚本库、编译源码和读取诊断。连接需要访问令牌。");
        EditorViews.text(page, "还可部署、观察和控制 LSP 作用域内的目标 App。Agent 可请求动态作用域，授权由框架确认。");
        EditorViews.text(page, "端口");
        port = new EditText(this);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setText(Integer.toString(McpService.snapshot().port()));
        port.setTag("mcp-port");
        page.addView(port);
        status = EditorViews.text(page, "");
        status.setTextIsSelectable(true);
        status.setTag("mcp-status");
        start = EditorViews.button(page, "开启 MCP", this::start);
        start.setTag("mcp-start");
        stop = EditorViews.button(
                page, "停止 MCP", () -> startService(new Intent(this, McpService.class).setAction(McpService.STOP)));
        stop.setTag("mcp-stop");
        copy = EditorViews.button(page, "复制 MCP 连接配置", this::copy);
        copy.setTag("mcp-copy");
        copyToken = EditorViews.button(page, "复制访问令牌", () -> {
            var current = McpService.snapshot();
            if (current.state() == McpService.State.RUNNING) copyText(current.token(), "已复制访问令牌");
        });
        copyToken.setTag("mcp-copy-token");
        EditorViews.text(page, "监听 0.0.0.0。其他设备连接时，将配置中的 127.0.0.1 替换为手机 IP。\n配置包含访问令牌；停止后令牌失效，重新开启会生成新令牌。");
        update();
    }

    private void start() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else startListener();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 1) startListener();
    }

    private void startListener() {
        try {
            int selected = Integer.parseInt(port.getText().toString());
            if (selected < 1024 || selected > 65535) throw new IllegalArgumentException("端口必须在 1024–65535 之间");
            startForegroundService(new Intent(this, McpService.class)
                    .setAction(McpService.START)
                    .putExtra("port", selected));
        } catch (RuntimeException failure) {
            Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void update() {
        var current = McpService.snapshot();
        if (current == displayed) return;
        displayed = current;
        boolean idle = current.state() == McpService.State.STOPPED || current.state() == McpService.State.FAILED;
        port.setEnabled(idle);
        start.setEnabled(idle);
        stop.setEnabled(current.state() == McpService.State.STARTING || current.state() == McpService.State.RUNNING);
        copy.setEnabled(current.state() == McpService.State.RUNNING);
        copyToken.setEnabled(current.state() == McpService.State.RUNNING);
        String label = switch (current.state()) {
            case STOPPED -> "未开启";
            case STARTING -> "正在开启…";
            case RUNNING -> "运行中";
            case STOPPING -> "正在关闭连接…";
            case FAILED -> "服务失败：" + current.error();
        };
        status.setText(label + "\n监听 0.0.0.0:" + current.port() + "\n本机 " + current.endpoint()
                + "\nStreamable HTTP · Authorization: Bearer");
    }

    private void copy() {
        var current = McpService.snapshot();
        if (current.state() != McpService.State.RUNNING) return;
        try {
            var server = new JSONObject()
                    .put("type", "http")
                    .put("url", current.endpoint())
                    .put("headers", new JSONObject().put("Authorization", "Bearer " + current.token()));
            String config = new JSONObject()
                    .put("mcpServers", new JSONObject().put("meowscope", server))
                    .toString(2);
            copyText(config, "已复制连接配置");
        } catch (Exception failure) {
            Toast.makeText(this, "复制失败：" + failure.getMessage(), Toast.LENGTH_LONG)
                    .show();
        }
    }

    private void copyText(String text, String message) {
        ClipData clip = ClipData.newPlainText("MeowScope MCP", text);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onResume() {
        super.onResume();
        main.post(refresh);
    }

    @Override
    public void onPause() {
        main.removeCallbacks(refresh);
        super.onPause();
    }
}
