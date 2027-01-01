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
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.*;
public final class LifecycleScript implements DynamicScript {
    private Class<?> probe;
    private String session;
    private String id;
    private Object call(String method, String value) throws Exception {
        try { return probe.getMethod(method, String.class).invoke(null, value); }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
            throw error;
        }
    }
    public void onStart(ScriptContext context) throws Exception {
        probe = context.findClass("io.github.xiaotong6666.meowscope.testtarget.HookLifecycleProbe");
        session = context.sessionId(); id = context.scriptId();
        call("opened", session);
        context.onClose(() -> { call("closed", session); if (id.equals("cleanup-throws")) throw new IllegalStateException("cleanup fixture"); });
        context.onClose(() -> call("secondClosed", session));
        if (id.startsWith("system")) { installSystem(context); return; }
        Method target = probe.getMethod("value", String.class);
        ScriptHook superseded = context.hook(target, "value", chain -> "unexpected-old-callback");
        context.hook(target, "value", chain -> {
            call("entered", session);
            if (id.equals("throw-before")) throw new IllegalStateException("before proceed");
            probe.getField("savedChain").set(null, chain);
            Object result = id.equals("args") ? chain.proceed(new Object[]{"changed"}) : chain.proceed();
            if (id.equals("throw-after")) throw new IllegalStateException("after proceed");
            return "v" + context.generation() + "[" + result + "]";
        });
        superseded.close();
        if (context.generation() == 1) context.hook(probe.getMethod("extra", String.class), "extra", chain -> "extra-v1");
        if (id.equals("task")) context.execute(() -> { try { call("task", session); } catch (Exception error) { throw new RuntimeException(error); } });
        if (id.equals("fail-start") && context.generation() > 1) throw new IllegalStateException("start fixture");
        context.log("HELLO_HOOK_LIFECYCLE ready");
    }
    private void hit(String suffix) throws Exception { call("systemHit", session + ":" + suffix); }
    private void installSystem(ScriptContext context) throws Exception {
        call("systemStart", session + ":" + ((java.io.File) probe.getField("systemFile").get(null)).exists());
        context.hook(java.io.File.class.getMethod("exists"), "file", chain -> {
            Object receiver = chain.thisObject();
            if (receiver != probe.getField("systemFile").get(null) && receiver != probe.getField("missingFile").get(null)) return chain.proceed();
            hit("file");
            call("systemFileEntered", session);
            // A fresh Java call to this same Hook is bypassed; it must not recurse into this script.
            boolean nested = ((java.io.File) receiver).exists();
            context.log("SYSTEM_HOOK runtime log from File Hook");
            boolean original = (Boolean) chain.proceed();
            if (original != nested) throw new AssertionError("Recursive bypass did not reach original");
            return context.generation() == 1 ? !original : original;
        });
        context.hook(android.content.ContextWrapper.class.getMethod("getPackageName"), "context", chain -> {
            if (chain.thisObject() != probe.getField("primaryContext").get(null)) return chain.proceed();
            hit("context");
            Object receiver = probe.getField("alternateContext").get(null);
            return "g" + context.generation() + ":" + chain.proceedWith(receiver, new Object[0]);
        });
        context.hook(android.util.Log.class.getMethod("println", int.class, String.class, String.class), "log", chain -> {
            Object[] args = chain.arguments().toArray();
            // Runtime context.log uses another tag and must be bypassed by internal scope.
            if ("meowscope-HOOK_LIFECYCLE".equals(args[1])) { hit("runtime-log"); return chain.proceed(); }
            if (!"meowscope-SYSTEM_HOOK-user".equals(args[1])) return chain.proceed();
            hit("log");
            context.log("SYSTEM_HOOK nested runtime log");
            if (id.equals("system-invalid")) return "invalid primitive return";
            args[2] = "g" + context.generation() + ":" + args[2];
            Object result = chain.proceed(args);
            if (id.equals("system-throw")) throw new IllegalStateException("system after proceed");
            return result;
        });
        context.hook(java.net.URI.class.getMethod("getScheme"), "uri", chain -> {
            if (!"meowscopesystem-hook".equals(((java.net.URI) chain.thisObject()).getHost())) return chain.proceed();
            hit("uri"); return "g" + context.generation() + ":" + chain.proceed();
        });
        context.log("HELLO_SYSTEM_HOOK system ready");
    }
    public void onStop(ScriptContext context) throws Exception {
        call("stopped", session);
        if (id.startsWith("system")) ((java.io.File) probe.getField("systemFile").get(null)).exists();
        try { context.execute(() -> {}); throw new AssertionError("Producer accepted while stopping"); }
        catch (IllegalStateException expected) { }
        if (id.equals("stop-throws")) throw new IllegalStateException("stop fixture");
    }
}
