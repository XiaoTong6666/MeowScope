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
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Root trace preparation and bounded timeline, reached from the same target deployment page. */
public final class RootTraceActivity extends ComponentActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayDeque<String> loaded = new ArrayDeque<>();
    private String pkg, collector;
    private long cursor;
    private final TimelineScreen screen = new TimelineScreen();
    private boolean destroyed;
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
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) {
            screen.error(this, getString(R.string.root_trace), getString(R.string.select_package_first));
            return;
        }
        screen.setNumbers(
                Build.SUPPORTED_64_BIT_ABIS.length > 0 && Build.SUPPORTED_64_BIT_ABIS[0].startsWith("arm64")
                        ? "113,129,172"
                        : "39,62,228");
        screen.setStatus(getString(R.string.syscall_defaults));
        screen.attachTrace(
                this,
                pkg,
                () -> {
                    String selected = screen.getNumbers().trim();
                    work(() -> {
                        Bundle options = new Bundle();
                        options.putString("package", pkg);
                        options.putString("numbers", selected);
                        options.putInt("seconds", 60);
                        return ControlState.get(getApplicationContext()).startRootTrace(options);
                    });
                },
                () -> read("read"),
                () -> read("mark"),
                () -> read("stop"),
                () -> {
                    if (loaded.isEmpty()) {
                        screen.setStatus(getString(R.string.read_events_first));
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
                        screen.setStatus(getString(R.string.save_picker_unavailable));
                    }
                });
        read("read");
    }

    private void read(String operation) {
        Bundle query = new Bundle();
        if (collector != null) query.putString("collector", collector);
        query.putLong("cursor", cursor);
        query.putInt("limit", 32);
        query.putString("label", screen.getLabel());
        work(() -> ControlState.get(getApplicationContext()).rootTrace(operation, query));
    }

    private void work(Callable<Bundle> operation) {
        screen.setBusy(true);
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
                screen.setBusy(false);
                try {
                    render(result);
                } catch (Exception malformed) {
                    screen.setStatus(getString(R.string.invalid_capture_response, malformed.getMessage()));
                }
            });
        });
    }

    private void render(Bundle response) throws Exception {
        if (!"OK".equals(response.getString("code"))) {
            screen.setStatus(response.getString("message"));
            return;
        }
        if ("RECOVERED".equals(response.getString("state"))) {
            screen.setStatus(response.getString("message"));
            return;
        }
        if (!pkg.equals(response.getString("package"))) {
            screen.setStatus(getString(R.string.collector_other_target));
            return;
        }
        String current = response.getString("collector");
        if (!Objects.equals(current, collector)) {
            collector = current;
            cursor = 0;
            loaded.clear();
            screen.setLines("");
        }
        StringBuilder text = new StringBuilder(screen.getLines());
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
                        .append(
                                "BIRTH_BUFFERED".equals(row.getString("coverage"))
                                        ? getString(R.string.capture_birth)
                                        : getString(R.string.capture_partial));
            if (row.has("label")) text.append(" ").append(row.getString("label"));
            text.append('\n');
        }
        if (text.length() > 48000) text.delete(0, text.length() - 48000);
        screen.setLines(text.toString());
        String stopped = "";
        if (response.containsKey("stopped")) {
            JSONObject report = new JSONObject(response.getString("stopped"));
            stopped = "\n"
                    + getString(
                            R.string.capture_report,
                            report.optLong("kernelLost"),
                            report.optLong("outputDropped"),
                            report.optLong("outputUnsentBytes"),
                            report.optBoolean("drainIncomplete") ? getString(R.string.drain_incomplete) : "",
                            report.optLong("unmatched") + report.optLong("pending"),
                            getString(
                                    report.optBoolean("removed")
                                            ? R.string.cleanup_complete
                                            : R.string.cleanup_unconfirmed));
        }
        screen.setStatus(getString(
                        R.string.capture_status,
                        response.getString("state"),
                        response.getString("message"),
                        cursor,
                        response.getLong("latest"),
                        response.getLong("dropped"))
                + (response.getBoolean("gap") ? getString(R.string.capture_gap) : "")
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
        screen.setExporting(true);
        try {
            EXPORTS.execute(() -> {
                String reportText;
                try (OutputStream output = app.getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("Cannot open export document");
                    for (String row : snapshot) output.write((row + "\n").getBytes(StandardCharsets.UTF_8));
                    reportText = app.getResources()
                            .getQuantityString(R.plurals.events_exported, snapshot.size(), snapshot.size());
                } catch (Exception failure) {
                    reportText = app.getString(
                            R.string.export_failed, failure.getClass().getSimpleName());
                }
                String message = reportText;
                new Handler(Looper.getMainLooper()).post(() -> {
                    RootTraceActivity activity = receiver.get();
                    if (activity == null || activity.destroyed) return;
                    activity.screen.setExporting(false);
                    activity.screen.setStatus(message);
                });
            });
        } catch (RejectedExecutionException busy) {
            screen.setExporting(false);
            screen.setStatus(getString(R.string.export_busy));
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        worker.shutdown();
        super.onDestroy();
    }
}
