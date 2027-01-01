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

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import io.github.xiaotong6666.meowscope.ui.ComposeUi;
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
        instrumentation.runOnMainSync(() -> {
            var refresh = ComposeUi.tag(activity, "timeline-read");
            if (refresh != null && refresh.isEnabled()) refresh.performClick();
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
