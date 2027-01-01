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

import android.os.ParcelFileDescriptor;
import android.util.Log;
import io.github.libxposed.api.XposedInterface;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;

/**
 * Executable assertions adapted from libxposed/example ModuleMain.java and ModuleMainKt.kt.
 * Upstream: b94ee7e5f53d7039d38446b61605d6fa2a393c8f, Apache-2.0.
 * See third_party/notices/lsp-api-checks/README.md for the changes and license.
 */
final class JavaApiChecks {
    private static final String PROBE = "io.github.xiaotong6666.meowscope.testtarget.LspApiProbe";
    private int checks;

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError("LSP API: " + message);
        checks++;
    }

    static void verify(ScriptContext context) throws Exception {
        new JavaApiChecks().run(context);
    }

    private void run(ScriptContext context) throws Exception {
        XposedInterface lsp = context.lsp();
        check(lsp == context.lsp(), "API object identity");
        check(lsp.getApiVersion() >= 102, "API version");
        check(!lsp.getFrameworkName().isEmpty(), "framework name");
        check(!lsp.getFrameworkVersion().isEmpty(), "framework version");
        check(lsp.getFrameworkVersionCode() > 0, "framework version code");
        long properties = lsp.getFrameworkProperties();
        check((properties & XposedInterface.PROP_CAP_REMOTE) != 0, "remote capability");
        check(lsp.getModuleApplicationInfo().packageName.equals("io.github.xiaotong6666.meowscope"), "module identity");
        check(lsp.getRemotePreferences("native").getAll() != null, "remote preferences");
        String file = context.scriptId() + ".txt";
        check(Arrays.asList(lsp.listRemoteFiles()).contains(file), "remote file listing");
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(lsp.openRemoteFile(file))) {
            check(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .equals("MEOWSCOPE_LSP_API_PROOF\n"), "remote file bytes");
        }
        lsp.log(Log.INFO, "meowscope-api-check", "official API example checks");
        lsp.log(Log.INFO, "meowscope-api-check", "Throwable overload", new Exception("fixture marker"));
        check(true, "both log overloads returned");

        boolean early = !context.findClass(PROBE).getField("applicationConstructed").getBoolean(null);
        Class<?> parent = context.findClass(PROBE + "$Parent");
        Class<?> child = context.findClass(PROBE + "$Child");
        var ctor = parent.getConstructor(String.class);
        var method = parent.getMethod("method", String.class, Object.class);
        Object a = ctor.newInstance("A"), b = ctor.newInstance("B");
        Object sub = child.getConstructor(String.class).newInstance("C");
        check("base:A:x:y".equals(method.invoke(a, "x", "y")), "baseline method");

        int[] callbacks = {0};
        XposedInterface.Hooker hooker = chain -> {
            callbacks[0]++;
            check(chain.getExecutable().equals(method), "chain executable");
            check(chain.getThisObject() == a, "chain receiver");
            check(chain.getArgs().size() == 2 && chain.getArg(0).equals(chain.getArgs().get(0)), "chain arguments");
            return switch ((String) chain.getArg(0)) {
                case "same" -> chain.proceed();
                case "args" -> chain.proceed(new Object[] {"new", "arg"});
                case "receiver" -> chain.proceedWith(b);
                case "both" -> chain.proceedWith(b, new Object[] {"new", "arg"});
                default -> chain.proceed() + "|" + chain.proceed(new Object[] {"new", "arg"})
                        + "|" + chain.proceedWith(b) + "|" + chain.proceedWith(b, new Object[] {"new", "arg"});
            };
        };
        var handle = lsp.hook(method).setPriority(50).setId("official-chain")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT).intercept(hooker::intercept);
        try {
            check("official-chain".equals(handle.getId()) && method.equals(handle.getExecutable()), "handle metadata");
            check("base:A:same:tag".equals(method.invoke(a, "same", "tag")), "proceed");
            check("base:A:new:arg".equals(method.invoke(a, "args", "tag")), "proceed(args)");
            check("base:B:receiver:tag".equals(method.invoke(a, "receiver", "tag")), "proceedWith(receiver)");
            check("base:B:new:arg".equals(method.invoke(a, "both", "tag")), "proceedWith(receiver,args)");
            int beforeA = parent.getField("calls").getInt(a), beforeB = parent.getField("calls").getInt(b);
            check(("base:A:multi:tag|base:A:new:arg|base:B:multi:tag|base:B:new:arg")
                    .equals(method.invoke(a, "multi", "tag")), "official repeated-proceed example");
            check(parent.getField("calls").getInt(a) == beforeA + 2
                    && parent.getField("calls").getInt(b) == beforeB + 2, "repeated-proceed call counts");
            check(callbacks[0] == 5, "one hook entry per reflection call");
            handle = handle.replaceHook(chain -> "replaced:" + chain.proceed());
            check("replaced:base:A:x:y".equals(method.invoke(a, "x", "y")), "replaceHook");
        } finally { handle.unhook(); }
        check("base:A:x:y".equals(method.invoke(a, "x", "y")), "unhook restores method");

        var low = lsp.hook(method).setPriority(-50).setId("official-low").intercept(chain -> chain.proceed() + ":low");
        var high = lsp.hook(method).setPriority(100).setId("official-high").intercept(chain -> chain.proceed() + ":high");
        try {
            var invoker = lsp.getInvoker(method);
            check("base:A:x:y".equals(invoker.setType(XposedInterface.Invoker.Type.ORIGIN).invoke(a, "x", "y")), "ORIGIN");
            check("base:A:x:y:low:high".equals(invoker.setType(XposedInterface.Invoker.Type.Chain.FULL).invoke(a, "x", "y")), "FULL");
            check("base:A:x:y:low".equals(invoker.setType(new XposedInterface.Invoker.Type.Chain(-50)).invoke(a, "x", "y")), "partial chain");
            check("base:C:x:y".equals(invoker.setType(XposedInterface.Invoker.Type.ORIGIN).invokeSpecial(sub, "x", "y")), "nonvirtual ORIGIN");
            check("base:C:x:y:low:high".equals(invoker.setType(XposedInterface.Invoker.Type.Chain.FULL).invokeSpecial(sub, "x", "y")), "nonvirtual FULL");
        } finally { high.unhook(); low.unhook(); }
        boolean deoptimized = lsp.deoptimize(method);
        check("base:A:x:y".equals(method.invoke(a, "x", "y")), "deoptimize preserves method result");

        var constructor = lsp.getInvoker(ctor);
        Object original = constructor.setType(XposedInterface.Invoker.Type.ORIGIN).newInstance("original");
        check("original".equals(parent.getField("label").get(original)), "constructor ORIGIN");
        var constructorHook = lsp.hook(ctor).setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(chain -> chain.proceed(new Object[] {"hooked"}));
        try {
            Object hooked = constructor.setType(XposedInterface.Invoker.Type.Chain.FULL).newInstance("ignored");
            check("hooked".equals(parent.getField("label").get(hooked)), "constructor FULL");
            Object special = constructor.newInstanceSpecial(child, "ignored");
            check(child.isInstance(special) && "hooked".equals(parent.getField("label").get(special)), "newInstanceSpecial FULL");
            check(child.getField("childInitialized").getInt(special) == 0, "subclass constructor was not called");
        } finally { constructorHook.unhook(); }
        Object special = constructor.setType(XposedInterface.Invoker.Type.ORIGIN).newInstanceSpecial(child, "special");
        check("special".equals(parent.getField("label").get(special)), "newInstanceSpecial ORIGIN");
        check(constructor.invoke(original, "reset") == null && "reset".equals(parent.getField("label").get(original)), "constructor invoke");
        check(constructor.invokeSpecial(special, "reset-special") == null
                && "reset-special".equals(parent.getField("label").get(special)), "constructor invokeSpecial");

        RuntimeException marker = new RuntimeException("official constructor example");
        constructorHook = lsp.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(chain -> { throw marker; });
        try {
            boolean propagated = false;
            try { lsp.getInvoker(ctor).newInstance("throws"); }
            catch (InvocationTargetException failure) { propagated = failure.getCause() == marker; }
            check(propagated, "PASSTHROUGH preserves original throwable identity");
        } finally { constructorHook.unhook(); }
        handle = lsp.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> { throw marker; });
        try { check("base:A:x:y".equals(method.invoke(a, "x", "y")), "PROTECTIVE restores original call"); }
        finally { handle.unhook(); }

        Class<?> initializer = context.findClass(PROBE + "$Initializer");
        int[] initialized = {0, 0};
        handle = lsp.hookClassInitializer(initializer).intercept(chain -> {
            initialized[0]++;
            Object result = chain.proceed();
            initialized[1]++;
            return result;
        });
        try {
            Class.forName(initializer.getName(), true, context.target().classLoader());
            check(initialized[0] == 1 && initialized[1] == 1, "class initializer before/after");
            check("initialized".equals(initializer.getField("value").get(null)), "class initializer original result");
            Class.forName(initializer.getName(), true, context.target().classLoader());
            check(initialized[0] == 1, "class initializer runs once");
        } finally { handle.unhook(); }
        context.log("LSP_JAVA_API_PASS checks=" + checks + " early=" + early + " deoptimized=" + deoptimized);
    }
}
