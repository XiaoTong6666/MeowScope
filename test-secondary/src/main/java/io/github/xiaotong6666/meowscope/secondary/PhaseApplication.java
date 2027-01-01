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

import android.app.Application;
import android.content.Context;

public final class PhaseApplication extends Application {
    public PhaseApplication() {
        PhaseProbe.mark("application-constructor");
        SyscallProbe.early();
        System.loadLibrary("meowscope_startup_fixture");
        PhaseProbe.jni();
    }

    @Override
    protected void attachBaseContext(Context context) {
        PhaseProbe.mark("attach");
        super.attachBaseContext(context);
    }

    @Override
    public void onCreate() {
        PhaseProbe.mark("application-create");
        super.onCreate();
    }
}
