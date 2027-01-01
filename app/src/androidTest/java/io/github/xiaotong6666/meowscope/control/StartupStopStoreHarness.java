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
import android.os.Bundle;
import android.provider.Settings;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class StartupStopStoreHarness {
    static int run(Context context) throws Exception {
        File directory = new File(context.getCacheDir(), "stop-journal-test-" + UUID.randomUUID());
        if (!directory.mkdir()) throw new IOException("Cannot create isolated journal test directory");
        Context isolated = new ContextWrapper(context) {
            @Override
            public File getFilesDir() {
                return directory;
            }
        };
        File file = new File(directory, "startup-stops-v1.json");
        int checks = 0;
        try {
            Bundle target = new Bundle();
            target.putString("instance", UUID.randomUUID().toString());
            target.putString("package", "test.example");
            target.putString("process", "test.example:worker");
            target.putInt("pid", 1234);
            target.putInt("uid", 10123);
            StartupStopStore.Entry entry = new StartupStopStore.Entry(target, "script", -1);
            StartupStopStore store = new StartupStopStore(isolated);
            store.add(List.of(entry));
            store = new StartupStopStore(isolated);
            if (store.size() != 1 || !store.get(entry.key()).matches(target))
                throw new AssertionError("Lost journal after reopen");
            checks++;
            Bundle reused = new Bundle(target);
            reused.putString("instance", UUID.randomUUID().toString());
            if (store.get(entry.key()).matches(reused)) throw new AssertionError("PID reuse accepted");
            checks++;
            store.fence(entry.key(), entry.request, 7);
            store = new StartupStopStore(isolated);
            if (store.get(entry.key()).through != 7) throw new AssertionError("Fence did not survive restart");
            checks++;
            boolean refused = false;
            try {
                store.fence(entry.key(), entry.request, 8);
            } catch (IOException expected) {
                refused = true;
            }
            if (!refused || new StartupStopStore(isolated).get(entry.key()).through != 7)
                throw new AssertionError("Fence widened");
            checks++;
            StartupStopStore.Entry newer = new StartupStopStore.Entry(target, "script", -1);
            store.add(List.of(newer));
            store = new StartupStopStore(isolated);
            if (store.get(entry.key()).through != -1
                    || !store.get(entry.key()).request.equals(newer.request))
                throw new AssertionError("New disable lost to old fence");
            checks++;
            if (store.fence(entry.key(), entry.request, 7) || store.acknowledge(entry.key(), entry.request))
                throw new AssertionError("Old pump changed new intent");
            checks++;
            if (!store.fence(newer.key(), newer.request, 8)) throw new AssertionError("New disable could not fence g8");
            checks++;
            if (!store.acknowledge(newer.key(), newer.request))
                throw new AssertionError("Current acknowledgement rejected");
            checks++;
            if (new StartupStopStore(isolated).size() != 0)
                throw new AssertionError("Acknowledged stop survived reopen");
            checks++;
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write("corrupt journal".getBytes(StandardCharsets.UTF_8));
            }
            refused = false;
            try {
                new StartupStopStore(isolated);
            } catch (IOException expected) {
                refused = true;
            }
            if (!refused) throw new AssertionError("Corruption became an empty journal");
            checks++;
            int boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(("{\"version\":1,\"boot\":" + (boot + 1) + ",\"entries\":[]}")
                        .getBytes(StandardCharsets.UTF_8));
            }
            if (new StartupStopStore(isolated).size() != 0)
                throw new AssertionError("Another boot retained stop identities");
            checks++;
            return checks;
        } finally {
            File[] files = directory.listFiles();
            if (files != null) for (File child : files) child.delete();
            directory.delete();
        }
    }

    private StartupStopStoreHarness() {}
}
