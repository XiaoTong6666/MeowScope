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

package io.github.xiaotong6666.meowscope.control;

import android.content.*;
import android.net.Uri;
import android.os.*;
import androidx.activity.ComponentActivity;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.protocol.ControlProtocol;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Bounded timeline for one exact process/session. Export includes only the explicitly read events. */
public final class ObservationActivity extends ComponentActivity {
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
    private final TimelineScreen screen = new TimelineScreen();
    private boolean destroyed;
    private static final int EXPORT = 6201;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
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
            screen.error(this, getString(R.string.timeline), getString(R.string.timeline_open_hint));
            return;
        }
        screen.setStatus(getString(R.string.timeline_limit));
        screen.attach(this, getString(R.string.timeline), this::read, () -> {
            if (loaded.isEmpty()) {
                screen.setStatus(getString(R.string.read_events_first));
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
                screen.setStatus(getString(R.string.save_picker_unavailable));
            }
        });
        read();
    }

    private void read() {
        screen.setBusy(true);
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
                screen.setBusy(false);
                if (!"OK".equals(result.getString("code"))) {
                    screen.setStatus(getString(R.string.events_read_failed, result.getString("code")));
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
                    StringBuilder text = new StringBuilder(screen.getLines());
                    if (result.getBoolean("gap"))
                        text.append('\n').append(getString(R.string.events_gap)).append('\n');
                    for (int i = 0; i < parsed.size(); i++) {
                        JSONObject event = parsed.get(i);
                        text.append(event.getLong("sequence"))
                                .append("  ")
                                .append(event.getString("kind"))
                                .append("  ")
                                .append(event.getString("label"))
                                .append("  TID ")
                                .append(event.getInt("tid"))
                                .append("  ")
                                .append(getString(R.string.event_window, event.getLong("window")))
                                .append("  ")
                                .append(event.getLong("durationNanos") / 1000)
                                .append(" μs\n");
                        if (loaded.size() == 512) loaded.removeFirst();
                        loaded.addLast(rows.get(i));
                    }
                    cursor = next;
                    if (text.length() > 48000)
                        text.delete(0, text.length() - 48000).insert(0, getString(R.string.events_limit) + "\n");
                    screen.setLines(text.toString());
                    screen.setStatus(getString(
                            R.string.events_progress,
                            cursor,
                            result.getLong("latest"),
                            result.getLong("dropped"),
                            result.getLong("errors"),
                            loaded.size()));
                } catch (Throwable malformed) {
                    screen.setStatus(getString(R.string.events_invalid));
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
            screen.setStatus(getString(R.string.nothing_to_export));
            return;
        }
        screen.setExporting(true);
        screen.setStatus(getString(R.string.export_writing));
        Context application = getApplicationContext();
        List<String> snapshot = new ArrayList<>(loaded);
        WeakReference<ObservationActivity> receiver = new WeakReference<>(this);
        try {
            EXPORTS.execute(new ExportJob(application, uri, snapshot, receiver));
        } catch (RejectedExecutionException busy) {
            screen.setExporting(false);
            screen.setStatus(getString(R.string.export_busy));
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
                outcome = application
                        .getResources()
                        .getQuantityString(R.plurals.events_exported, rows.size(), rows.size());
            } catch (Exception failure) {
                outcome = application.getString(
                        R.string.export_incomplete, failure.getClass().getSimpleName());
            }
            String text = outcome;
            new Handler(Looper.getMainLooper()).post(() -> {
                ObservationActivity activity = receiver.get();
                if (activity == null || activity.destroyed) return;
                activity.screen.setExporting(false);
                activity.screen.setStatus(text);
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
