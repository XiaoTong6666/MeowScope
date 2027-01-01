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
import io.github.xiaotong6666.meowscope.scriptapi.*;
public final class Main implements DynamicScript {
    private Class<?> probe;
    private void event(String name) {
        try { probe.getMethod(name).invoke(null); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    private void hold(String kind) {
        try { probe.getMethod("hold", String.class).invoke(null, kind); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    public void onStart(ScriptContext c) throws Exception {
        probe = c.findClass("io.github.xiaotong6666.meowscope.secondary.StabilityProbe");
        probe.getMethod("register", ClassLoader.class).invoke(null, getClass().getClassLoader());
        c.onClose(() -> event("closed"));
        boolean hold = c.generation() == 1 && (Boolean)probe.getMethod("armed").invoke(null);
        if (hold) {
            c.execute(() -> hold("task"));
            c.execute(() -> event("queued"));
        }
        c.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(), "value", chain -> {
            String argument = (String)chain.arguments().get(0);
            if (argument.equals("throw")) throw new ScriptFailure();
            if (hold && argument.equals("hold")) hold("callback");
            return "g" + c.generation() + "[" + chain.proceed() + "]";
        });
        if (c.generation() == 9) throw new ScriptFailure();
    }
    public void onStop(ScriptContext c) { event("stopped"); }
    public static final class ScriptFailure extends RuntimeException {
        public String getMessage() { throw new AssertionError("Unsafe script diagnostics"); }
        public String toString() { throw new AssertionError("Unsafe script diagnostics"); }
    }
}
