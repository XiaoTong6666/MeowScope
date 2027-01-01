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

package probe;

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Isolated VM harness, not an emulation of the LSP script lifecycle. */
public final class ScriptExecutionProbe {
    public static void main(String[] args) throws Exception {
        List<String> messages = new ArrayList<>();
        List<AutoCloseable> resources = new ArrayList<>();
        ScriptContext context = (ScriptContext) Proxy.newProxyInstance(
                ScriptContext.class.getClassLoader(), new Class<?>[] {ScriptContext.class},
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "log":
                            messages.add((String) arguments[0]);
                            return null;
                        case "own":
                        case "onClose":
                            resources.add((AutoCloseable) arguments[0]);
                            return arguments[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        DynamicScript script = (DynamicScript) Class.forName("scripts.Main").getDeclaredConstructor().newInstance();
        script.onStart(context);
        script.onStop(context);
        if (resources.size() != 1) throw new AssertionError("Expected one owned close action");
        resources.get(0).close();
        List<String> expected = List.of("Kotlin:42:API" + android.os.Build.VERSION.SDK_INT, "stopped", "closed");
        if (!messages.equals(expected)) throw new AssertionError(messages.toString());
        messages.forEach(message -> System.out.println("SCRIPT_LOG=" + message));
        System.out.println("SCRIPT_EXECUTION=OK");
    }
}
