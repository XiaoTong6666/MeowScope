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

import android.app.Service;
import android.content.Intent;
import android.os.*;

/** Test-only process endpoint. The non-exported binding is created by the authenticated fixture provider. */
public class ProcessProbeService extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        int controllerUid = intent.getIntExtra("controllerUid", -1);
        if (controllerUid < 0) throw new SecurityException("Missing controller identity");
        return new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel input, Parcel output, int flags) {
                if (Binder.getCallingUid() != controllerUid) throw new SecurityException("Controller only");
                if (code != FIRST_CALL_TRANSACTION) return false;
                input.enforceInterface("meowscope.process.fixture.v1");
                Bundle facts = PhaseProbe.snapshot();
                facts.putInt("pid", android.os.Process.myPid());
                facts.putInt("uid", android.os.Process.myUid());
                facts.putInt("ppid", android.system.Os.getppid());
                // Android may append the service component to an isolated process name.
                facts.putString("process", processName());
                facts.putInt("preloadPid", ProcessProbeIdentity.preloadPid);
                facts.putInt("preloadUid", ProcessProbeIdentity.preloadUid);
                facts.putLong("preloadStartTicks", ProcessProbeIdentity.preloadStartTicks);
                output.writeNoException();
                output.writeBundle(facts);
                return true;
            }
        };
    }

    private static String processName() {
        if (Build.VERSION.SDK_INT >= 28) return android.app.Application.getProcessName();
        try (java.io.FileInputStream input = new java.io.FileInputStream("/proc/self/cmdline")) {
            byte[] bytes = new byte[256];
            int count = input.read(bytes), end = 0;
            while (end < count && bytes[end] != 0) end++;
            return new String(bytes, 0, end, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Fixture process identity unavailable", failure);
        }
    }
}
