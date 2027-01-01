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

import io.github.xiaotong6666.meowscope.scriptapi.HookCallback;
import java.lang.reflect.Executable;

/** Managed Java hooks plus access to the original public LSP interface. */
public interface HookBackend {
    default io.github.libxposed.api.XposedInterface lsp() {
        throw new UnsupportedOperationException("LSP API is unavailable");
    }

    interface Handle {
        Handle replace(HookCallback callback);

        void unhook();
    }

    Handle install(Executable executable, String qualifiedId, HookCallback callback);

    default String observationRejectionReason(Executable executable) {
        return null;
    }

    HookBackend UNAVAILABLE = (executable, id, callback) -> {
        throw new IllegalStateException("No LSP Hook backend");
    };
}
