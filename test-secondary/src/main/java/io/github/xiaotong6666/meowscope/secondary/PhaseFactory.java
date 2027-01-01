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

import android.app.AppComponentFactory;
import android.content.pm.ApplicationInfo;

@android.annotation.TargetApi(28)
public final class PhaseFactory extends AppComponentFactory {
    public PhaseFactory() {
        PhaseProbe.mark("factory-constructor");
    }

    @Override
    @android.annotation.TargetApi(29)
    public ClassLoader instantiateClassLoader(ClassLoader loader, ApplicationInfo info) {
        PhaseProbe.mark("factory-loader");
        return super.instantiateClassLoader(loader, info);
    }
}
