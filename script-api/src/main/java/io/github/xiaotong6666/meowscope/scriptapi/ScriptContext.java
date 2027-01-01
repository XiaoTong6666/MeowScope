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

package io.github.xiaotong6666.meowscope.scriptapi;

public interface ScriptContext {
    int SDK_VERSION = 1;

    /** The actual public LSP interface. Direct handles and native resources remain caller-owned. */
    default io.github.libxposed.api.XposedInterface lsp() {
        throw new UnsupportedOperationException("LSP API is unavailable");
    }

    /** True only while an optional XposedModuleInterface callback receives an earlier startup snapshot. */
    default boolean lspLifecycleReplay() {
        return false;
    }

    String sessionId();

    String scriptId();

    long generation();

    ScriptTarget target();

    Class<?> findClass(String name) throws ClassNotFoundException;

    ScriptHook hook(java.lang.reflect.Executable executable, String id, HookCallback callback);

    MethodSearchResult findMethods(MethodQuery query) throws LookupException;

    ScriptHook hookUnique(MethodQuery query, String id, HookCallback callback) throws LookupException;

    void unhook(String id);

    default ObservationTrace observations() {
        throw new UnsupportedOperationException("Method observations are unavailable in this runtime");
    }

    /** Callback runs on the session executor after publication; never block on a future startup phase. */
    default ResourceSubscription whenReady(ResourceRequest request, java.util.function.Consumer<Object> callback) {
        throw new UnsupportedOperationException("Resource readiness is unavailable in this runtime");
    }

    <T extends AutoCloseable> T own(T resource);

    default void onClose(AutoCloseable action) {
        own(action);
    }
    /** Bounded session executor. Pending tasks are discarded and running tasks interrupted on stop. */
    void execute(Runnable task);

    void log(String message);
}
