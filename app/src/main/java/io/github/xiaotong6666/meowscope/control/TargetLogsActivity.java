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

import android.os.Bundle;
import androidx.activity.ComponentActivity;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.protocol.ControlProtocol;
import java.util.concurrent.*;

/** Cursor is scoped to an immutable target startup instance; errors never consume it. */
public final class TargetLogsActivity extends ComponentActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String instance;
    private long cursor;
    private final TimelineScreen screen = new TimelineScreen();
    private boolean destroyed;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        instance = getIntent().getStringExtra("instance");
        try {
            ControlProtocol.token(instance);
        } catch (Exception invalid) {
            screen.error(this, getString(R.string.target_logs), getString(R.string.logs_open_hint));
            return;
        }
        screen.setStatus(getIntent().getStringExtra("process"));
        if (saved != null) {
            cursor = saved.getLong("cursor");
            screen.setLines(saved.getString("lines", ""));
        }
        screen.attach(this, getString(R.string.target_logs), this::read, null);
        read();
    }

    private void read() {
        screen.setBusy(true);
        worker.execute(() -> {
            TargetLogPage page = TargetLogPage.read(getApplicationContext(), instance, cursor);
            runOnUiThread(() -> {
                if (destroyed) return;
                screen.setBusy(false);
                screen.setStatus(page.status());
                cursor = page.cursor();
                screen.setLines(page.append(this, screen.getLines()));
            });
        });
    }

    @Override
    public void onSaveInstanceState(Bundle state) {
        state.putLong("cursor", cursor);
        state.putString("lines", screen.getLines());
        super.onSaveInstanceState(state);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        worker.shutdownNow();
        super.onDestroy();
    }
}
