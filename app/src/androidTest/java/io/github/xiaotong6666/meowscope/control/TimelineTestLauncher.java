package io.github.xiaotong6666.meowscope.control;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Open the public launcher first, as a user would, so OEM background-start rules are respected. */
final class TimelineTestLauncher {
    static void refreshIfDisconnected(Instrumentation instrumentation, Activity activity, String status)
            throws Exception {
        if (!status.contains("TARGET_UNAVAILABLE") && !status.contains("WAITING_FOR_TARGET")) return;
        try {
            ControlState.get(instrumentation.getTargetContext()).pulse();
        } catch (IllegalStateException unavailable) {
            if (!"LSP service API 102 unavailable".equals(unavailable.getMessage())) throw unavailable;
        }
        var field = ObservationActivity.class.getDeclaredField("more");
        field.setAccessible(true);
        instrumentation.runOnMainSync(() -> {
            try {
                android.widget.Button refresh = (android.widget.Button) field.get(activity);
                if (refresh.isEnabled()) refresh.performClick();
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    @android.annotation.TargetApi(31)
    static Activity launch(Instrumentation instrumentation, Intent intent) throws Exception {
        String marker = "__KTH6_UI_" + UUID.randomUUID().toString().replace("-", "") + "__=";
        ParcelFileDescriptor[] pipes = instrumentation.getUiAutomation().executeShellCommandRw("sh");
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
            try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])) {
                output.write(
                        ("am start -W -n io.github.xiaotong6666.meowscope/.editor.ScriptLibraryActivity; meowscope_status=$?; echo "
                                        + marker + "$meowscope_status\nexit\n")
                                .getBytes(StandardCharsets.UTF_8));
            }
            if (!new String(input.readAllBytes(), StandardCharsets.UTF_8).trim().endsWith(marker + "0"))
                throw new AssertionError("Cannot bring controller launcher to foreground");
        }
        Instrumentation.ActivityMonitor monitor =
                instrumentation.addMonitor(ObservationActivity.class.getName(), null, false);
        try {
            instrumentation.getTargetContext().startActivity(intent);
            Activity activity = instrumentation.waitForMonitorWithTimeout(monitor, 15000);
            if (activity == null) throw new AssertionError("Timeline launch timed out");
            return activity;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private TimelineTestLauncher() {}
}
