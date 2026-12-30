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
