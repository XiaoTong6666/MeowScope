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

package io.github.xiaotong6666.meowscope.secondary;

import android.app.ZygotePreload;
import android.content.pm.ApplicationInfo;

/** No workers or IPC are started in the parent. Children expose these inherited preload facts. */
@android.annotation.TargetApi(29)
public final class ProcessProbePreload implements ZygotePreload {
    @Override
    public void doPreload(ApplicationInfo info) {
        ProcessProbeIdentity.preloadPid = android.os.Process.myPid();
        ProcessProbeIdentity.preloadUid = android.os.Process.myUid();
        try (java.io.BufferedReader input = new java.io.BufferedReader(new java.io.FileReader("/proc/self/stat"))) {
            String stat = input.readLine();
            ProcessProbeIdentity.preloadStartTicks =
                    Long.parseLong(stat.substring(stat.lastIndexOf(") ") + 2).split(" ")[19]);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Parent fixture birth identity unavailable", failure);
        }
    }
}
