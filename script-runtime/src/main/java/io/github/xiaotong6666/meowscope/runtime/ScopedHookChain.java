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

import io.github.xiaotong6666.meowscope.scriptapi.HookChain;
import java.lang.reflect.Executable;
import java.util.List;

final class ScopedHookChain implements HookChain {
    private final HookChain delegate;
    private final Thread thread = Thread.currentThread();
    private boolean live = true;
    private boolean proceeded;

    ScopedHookChain(HookChain delegate) {
        this.delegate = delegate;
    }

    void finish() {
        live = false;
    }

    private void check() {
        if (Thread.currentThread() != thread || !live)
            throw new IllegalStateException("Hook chain is outside its call/thread");
    }

    private void proceeding() {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            check();
            if (proceeded) throw new IllegalStateException("Chain already proceeded");
            proceeded = true;
        }
    }

    public Executable executable() {
        check();
        return delegate.executable();
    }

    public Object thisObject() {
        check();
        return delegate.thisObject();
    }

    public List<Object> arguments() {
        check();
        return delegate.arguments();
    }

    public Object proceed() throws Throwable {
        proceeding();
        return delegate.proceed();
    }

    public Object proceed(Object[] arguments) throws Throwable {
        proceeding();
        return delegate.proceed(arguments);
    }

    public Object proceedWith(Object receiver, Object[] arguments) throws Throwable {
        proceeding();
        return delegate.proceedWith(receiver, arguments);
    }
}
