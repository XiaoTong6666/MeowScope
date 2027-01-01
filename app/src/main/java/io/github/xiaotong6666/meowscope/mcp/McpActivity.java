/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package io.github.xiaotong6666.meowscope.mcp;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.widget.*;
import androidx.activity.ComponentActivity;
import io.github.xiaotong6666.meowscope.R;
import org.json.JSONObject;

public final class McpActivity extends ComponentActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final McpScreen screen = new McpScreen();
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
        screen.setPort(
                state == null
                        ? Integer.toString(McpService.snapshot().port())
                        : state.getString(
                                "port", Integer.toString(McpService.snapshot().port())));
        screen.attach(this);
        update();
    }

    void start() {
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
            int selected = Integer.parseInt(screen.getPort());
            if (selected < 1024 || selected > 65535)
                throw new IllegalArgumentException(getString(R.string.invalid_port));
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
        screen.setSnapshot(current);
    }

    void stop() {
        startService(new Intent(this, McpService.class).setAction(McpService.STOP));
    }

    void copyToken() {
        var current = McpService.snapshot();
        if (current.state() == McpService.State.RUNNING) copyText(current.token(), getString(R.string.token_copied));
    }

    void copy() {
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
            copyText(config, getString(R.string.config_copied));
        } catch (Exception failure) {
            Toast.makeText(this, getString(R.string.copy_failed, failure.getMessage()), Toast.LENGTH_LONG)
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
    public void onSaveInstanceState(Bundle state) {
        state.putString("port", screen.getPort());
        super.onSaveInstanceState(state);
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
