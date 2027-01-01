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

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;
import io.github.libxposed.api.XposedInterfaceWrapper;
import io.github.libxposed.api.error.HookFailedError;
import io.github.libxposed.api.error.XposedFrameworkError;
import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

// Compile-only fixture: never deployed. Every XposedInterface method and its nested
// callable interfaces must compile through ECJ -> D8 without bundling the SDK.
public final class Example implements DynamicScript {
    @Override
    public void onStart(ScriptContext context) {
        context.log(context.lsp().getFrameworkName());
    }

    static void publicApi(ScriptContext context, Method method, Constructor<Parent> ctor,
            Parent receiver, Object[] args) throws Throwable {
        XposedInterface lsp = context.lsp();
        int api = lsp.getApiVersion();
        String name = lsp.getFrameworkName();
        String version = lsp.getFrameworkVersion();
        long code = lsp.getFrameworkVersionCode();
        long properties = lsp.getFrameworkProperties();
        android.content.pm.ApplicationInfo info = lsp.getModuleApplicationInfo();
        android.content.SharedPreferences preferences = lsp.getRemotePreferences("compile-only");
        String[] files = lsp.listRemoteFiles();
        try (android.os.ParcelFileDescriptor file = lsp.openRemoteFile("compile-only")) {
            file.getFileDescriptor();
        }
        lsp.log(android.util.Log.INFO, name, version);
        lsp.log(android.util.Log.ERROR, name, version, new Exception("compile-only"));

        XposedInterface.Hooker hooker = chain -> dispatch(chain, receiver, args, 0);
        var handle = lsp.hook(method)
                .setId("compile-only")
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(hooker);
        java.lang.reflect.Executable executable = handle.getExecutable();
        String id = handle.getId();
        handle = handle.replaceHook(chain -> hooker.intercept(chain));
        handle.unhook();
        lsp.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept(chain -> chain.proceed()).unhook();
        lsp.hookClassInitializer(Parent.class)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> chain.proceed()).unhook();
        boolean deoptimized = lsp.deoptimize(method);

        var invoker = lsp.getInvoker(method);
        invoker.setType(XposedInterface.Invoker.Type.ORIGIN).invoke(receiver, args);
        invoker.setType(XposedInterface.Invoker.Type.Chain.FULL).invokeSpecial(receiver, args);
        var partialChain = new XposedInterface.Invoker.Type.Chain(50);
        int priority = partialChain.maxPriority();
        invoker.setType(partialChain).invoke(receiver, args);
        invoker.setType(new XposedInterface.Invoker.Type.Origin()).invoke(receiver, args);
        XposedInterface.CtorInvoker<Parent> constructor = lsp.getInvoker(ctor);
        Parent instance = constructor.setType(XposedInterface.Invoker.Type.ORIGIN).newInstance(args);
        Child special = constructor.newInstanceSpecial(Child.class, args);
        constructor.invoke(instance, args);
        constructor.invokeSpecial(special, args);
    }

    static Object dispatch(XposedInterface.Chain chain, Object receiver, Object[] args, int mode)
            throws Throwable {
        java.lang.reflect.Executable executable = chain.getExecutable();
        Object originalReceiver = chain.getThisObject();
        java.util.List<Object> arguments = chain.getArgs();
        if (!arguments.isEmpty()) {
            Object argument = chain.getArg(0);
        }
        return switch (mode) {
            case 0 -> chain.proceed();
            case 1 -> chain.proceed(args);
            case 2 -> chain.proceedWith(receiver);
            default -> chain.proceedWith(receiver, args);
        };
    }

    // Availability of SDK lifecycle types does not imply dynamic callback delivery.
    static void moduleTypes(XposedModule module, XposedModuleInterface.ModuleLoadedParam loaded,
            XposedModuleInterface.PackageLoadedParam pkg,
            XposedModuleInterface.PackageReadyParam ready,
            XposedModuleInterface.SystemServerStartingParam system,
            XposedModuleInterface.HotReloadingParam reloading,
            XposedModuleInterface.HotReloadedParam reloaded) {
        boolean systemServer = loaded.isSystemServer();
        String process = loaded.getProcessName();
        String name = pkg.getPackageName();
        android.content.pm.ApplicationInfo info = pkg.getApplicationInfo();
        boolean first = pkg.isFirstPackage();
        ClassLoader initial = pkg.getDefaultClassLoader();
        ClassLoader finalLoader = ready.getClassLoader();
        android.app.AppComponentFactory factory = ready.getAppComponentFactory();
        ClassLoader boot = system.getClassLoader();
        android.os.Bundle extras = reloading.getExtras();
        reloading.setSavedInstanceState(extras);
        Object saved = reloaded.getSavedInstanceState();
        android.os.Bundle restoredExtras = reloaded.getExtras();
        java.util.List<XposedInterface.HookHandle> old = reloaded.getOldHookHandles();
        XposedModuleInterface callbacks = module;
        XposedInterfaceWrapper wrapper = module;
        wrapper.detach();
    }

    static XposedFrameworkError[] errors(Throwable cause) {
        return new XposedFrameworkError[] {
                new XposedFrameworkError("compile-only"),
                new XposedFrameworkError("compile-only", cause),
                new XposedFrameworkError(cause),
                new HookFailedError("compile-only"),
                new HookFailedError("compile-only", cause),
                new HookFailedError(cause)
        };
    }

    static class Parent { public Parent() {} }
    static final class Child extends Parent { public Child() {} }
}
