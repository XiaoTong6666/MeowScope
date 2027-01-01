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

import android.os.Bundle;

/** Root tracing oracle: one wrapper, one direct instruction, and two direct clock syscalls. */
public final class SyscallProbe {
    static {
        System.loadLibrary("meowscope_syscall_fixture");
    }

    private static native long[] sample();

    private static native long burstNative();

    private static Bundle early;

    public static void early() {
        early = run();
    }

    public static Bundle burst() {
        Bundle result = new Bundle();
        result.putLong("calls", burstNative());
        return result;
    }

    public static Bundle run() {
        Bundle result = new Bundle();
        result.putInt("pid", android.os.Process.myPid());
        result.putInt("uid", android.os.Process.myUid());
        result.putInt("tid", android.os.Process.myTid());
        result.putLong("before", System.nanoTime());
        result.putLongArray("values", sample());
        result.putLong("after", System.nanoTime());
        if (early != null) result.putBundle("early", early);
        return result;
    }
}
