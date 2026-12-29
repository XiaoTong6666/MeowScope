package io.github.xiaotong6666.meowscope.control;

import android.os.Bundle;
import androidx.activity.ComponentActivity;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.protocol.ControlProtocol;
import java.util.ArrayList;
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
                screen.setBusy(false);
                if (!"OK".equals(result.getString("code"))) {
                    screen.setStatus(getString(
                            R.string.logs_read_failed, result.getString("code"), result.getString("message", "")));
                    return;
                }
                StringBuilder text = new StringBuilder(screen.getLines());
                if (result.getBoolean("gap"))
                    text.append('\n').append(getString(R.string.logs_gap)).append('\n');
                ArrayList<Bundle> entries = result.getParcelableArrayList("lines");
                if (entries != null)
                    for (Bundle line : entries) {
                        text.append(line.getLong("sequence"))
                                .append("  ")
                                .append(line.getString("text"))
                                .append('\n');
                        cursor = line.getLong("sequence");
                    }
                if (text.length() > 48000)
                    text.delete(0, text.length() - 48000).insert(0, getString(R.string.logs_limit) + "\n");
                screen.setLines(text.toString());
                screen.setStatus(
                        getString(R.string.logs_progress, cursor, result.getLong("oldest"), result.getLong("latest")));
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
