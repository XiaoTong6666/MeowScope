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

import android.app.*;
import android.content.*;
import android.os.*;
import android.util.Base64;
import io.github.xiaotong6666.meowscope.R;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Owns one user-enabled listener. Shutdown is serialized after startup, before releasing ownership. */
public final class McpService extends Service {
    public static final int DEFAULT_PORT = 8765;
    public static final String START = "io.github.xiaotong6666.meowscope.mcp.START";
    public static final String STOP = "io.github.xiaotong6666.meowscope.mcp.STOP";
    private static final String CHANNEL = "mcp";
    private static final int NOTIFICATION = 1001;

    public enum State {
        STOPPED,
        STARTING,
        RUNNING,
        STOPPING,
        FAILED
    }

    public record Snapshot(State state, int port, String token, String error) {
        public String endpoint() {
            return "http://127.0.0.1:" + port + "/mcp";
        }
    }

    private static McpService owner;
    private static volatile Snapshot snapshot = new Snapshot(State.STOPPED, DEFAULT_PORT, "", "");

    public static Snapshot snapshot() {
        return snapshot;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile McpServer server;
    private volatile boolean closing;
    private boolean destroyed, drained;
    private String closeError = "";
    private int port = DEFAULT_PORT;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (closing) return START_NOT_STICKY;
        if (intent == null || !START.equals(intent.getAction())) {
            close("");
            return START_NOT_STICKY;
        }
        synchronized (McpService.class) {
            if (owner == this) return START_NOT_STICKY;
            if (owner != null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            owner = this;
            port = intent.getIntExtra("port", DEFAULT_PORT);
            if (port < 1024 || port > 65535) {
                close(getString(R.string.invalid_port));
                return START_NOT_STICKY;
            }
            snapshot = new Snapshot(State.STARTING, port, "", "");
        }
        try {
            var notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(
                    CHANNEL, getString(R.string.mcp_channel), NotificationManager.IMPORTANCE_LOW));
            PendingIntent open = PendingIntent.getActivity(
                    this,
                    0,
                    new Intent(this, McpActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent stop = PendingIntent.getService(
                    this,
                    1,
                    new Intent(this, McpService.class).setAction(STOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notification = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                    .setContentTitle(getString(R.string.mcp_notification_title))
                    .setContentText(getString(R.string.mcp_notification_text))
                    .setContentIntent(open)
                    .setOngoing(true)
                    .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stop).build())
                    .build();
            startForeground(NOTIFICATION, notification);
            byte[] secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            String token = Base64.encodeToString(secret, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            worker.execute(() -> {
                try {
                    server = new McpServer(getApplicationContext(), port, token, this::failed);
                    if (closing) server.revoke();
                    server.start();
                    synchronized (McpService.class) {
                        if (!closing && owner == this) snapshot = new Snapshot(State.RUNNING, port, token, "");
                    }
                } catch (Exception | LinkageError failure) {
                    failed(failure);
                }
            });
        } catch (RuntimeException failure) {
            close(describe(failure));
        }
        return START_NOT_STICKY;
    }

    private void failed(Throwable failure) {
        main.post(() -> {
            if (closing) return;
            android.util.Log.w("MeowScopeMCP", "HTTP service failed", failure);
            close(describe(failure));
        });
    }

    private static String describe(Throwable failure) {
        for (int i = 0; i < 16 && failure.getCause() != null && failure.getCause() != failure; i++)
            failure = failure.getCause();
        return failure.getClass().getSimpleName() + ": " + failure.getMessage();
    }

    private void close(String failure) {
        if (closing) return;
        closing = true;
        synchronized (McpService.class) {
            if (owner == this) snapshot = new Snapshot(State.STOPPING, port, "", failure);
        }
        McpServer current = server;
        if (current != null) current.revoke();
        worker.execute(() -> {
            String error = failure;
            try {
                if (server != null) server.close();
            } catch (Exception | LinkageError stopFailure) {
                String shutdown = describe(stopFailure);
                error = error.isEmpty() ? shutdown : error + "; shutdown: " + shutdown;
            }
            server = null;
            String finalError = error;
            main.post(() -> {
                closeError = finalError;
                drained = true;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                if (destroyed) release();
            });
        });
        worker.shutdown();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        close("");
        if (drained) release();
        super.onDestroy();
    }

    private void release() {
        // Publish STOPPED only after Android destroys this instance; an immediate start then gets a fresh worker.
        synchronized (McpService.class) {
            if (owner != this) return;
            snapshot = new Snapshot(closeError.isEmpty() ? State.STOPPED : State.FAILED, port, "", closeError);
            owner = null;
        }
    }
}
