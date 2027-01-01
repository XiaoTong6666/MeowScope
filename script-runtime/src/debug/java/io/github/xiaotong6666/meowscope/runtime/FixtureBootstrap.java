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

package io.github.xiaotong6666.meowscope.runtime;

import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptTarget;
import java.io.InputStream;
import java.util.function.Consumer;

/** RUNTIME only: trusted, immutable fixture supplied inside the installed APK. No deployment IPC. */
public final class FixtureBootstrap {
    public static ScriptSession start(InputStream fixture, ScriptTarget target, Consumer<String> logger)
            throws Exception {
        try (RuntimeScope.Internal runtimeScope = RuntimeScope.internal()) {
            DexsBundleReader.Bundle bundle = new DexsBundleReader().read(fixture, DexsBundleReader.LOCAL_FIXTURE);
            if (!"onStart".equals(bundle.meta().method))
                throw new IllegalArgumentException("Unsupported script method");
            ScriptSession session = new ScriptSession("hello-runtime", 1, 1, target, logger);
            session.start(bundle.meta().entryPoint, bundle.buffers());
            return session;
        }
    }

    private FixtureBootstrap() {}
}
