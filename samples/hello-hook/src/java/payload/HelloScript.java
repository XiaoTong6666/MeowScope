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

package payload;
import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
public final class HelloScript implements DynamicScript {
    public void onStart(ScriptContext context) throws Exception {
        String expected = "io.github.xiaotong6666.meowscope.testtarget";
        if (!expected.equals(context.target().packageName())) throw new IllegalStateException("Wrong target package");
        Class<?> probe = context.findClass(expected + ".RuntimeProbe");
        if (probe.getClassLoader() != context.target().classLoader()) throw new IllegalStateException("Wrong target ClassLoader");
        context.log("HELLO_RUNTIME package=" + context.target().packageName() + " loader=" + probe.getClassLoader());
        probe.getMethod("record", String.class, String.class).invoke(null, context.sessionId(), context.target().processName());
    }
}
