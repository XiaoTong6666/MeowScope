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

package io.github.xiaotong6666.meowscope.testtarget;

import java.util.concurrent.Callable;

public final class DeploymentProbe {
    public static volatile boolean delayFailure;
    public static volatile java.util.concurrent.CountDownLatch
            startEntered = new java.util.concurrent.CountDownLatch(1),
            startRelease = new java.util.concurrent.CountDownLatch(1);
    public static volatile Callable<Boolean> unauthorized;
    public static volatile Callable<android.os.Bundle> endpointState;

    public static String value(String input) {
        return "MEOWSCOPE_DEPLOYMENT_TARGET".concat(input);
    }
}
