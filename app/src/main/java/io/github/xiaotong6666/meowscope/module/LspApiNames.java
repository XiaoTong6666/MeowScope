package io.github.xiaotong6666.meowscope.module;

import io.github.libxposed.api.*;
import io.github.libxposed.api.error.*;
import java.util.LinkedHashMap;
import java.util.Map;

final class LspApiNames {
    private LspApiNames() {}

    static Map<String, String> current() {
        // Build source names at runtime: the framework rewrites complete API names in module DEX.
        String source = "L" + String.join("/", "io", "github", "libxposed", "api") + "/";
        Map<String, String> names = new LinkedHashMap<>();
        add(names, source + "XposedInterface;", XposedInterface.class);
        add(names, source + "XposedModule;", XposedModule.class);
        add(names, source + "XposedModuleInterface;", XposedModuleInterface.class);
        add(names, source + "XposedInterfaceWrapper;", XposedInterfaceWrapper.class);
        add(names, source + "error/XposedFrameworkError;", XposedFrameworkError.class);
        add(names, source + "error/HookFailedError;", HookFailedError.class);
        return names;
    }

    private static void add(Map<String, String> names, String source, Class<?> actual) {
        names.put(source, "L" + actual.getName().replace('.', '/') + ";");
    }
}
