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

package scripts;

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;

public final class Main implements DynamicScript {
    @Override
    public void onStart(ScriptContext context) throws Exception {
        if (!context.target().packageName().equals("io.github.xiaotong6666.meowscope.secondary")) {
            throw new IllegalArgumentException("Secondary fixture only");
        }
        var method = context.findClass("io.github.xiaotong6666.meowscope.secondary.Probe")
                .getDeclaredMethod("value", String.class);
        context.hook(method, "mcp-value", chain -> "mcp-java{" + chain.proceed() + "}");
        context.observations().observe(method, "mcp-observer");
        context.log("MCP_JAVA_STARTED");
    }

    @Override
    public void onStop(ScriptContext context) {
        context.log("MCP_JAVA_STOPPED");
    }
}
