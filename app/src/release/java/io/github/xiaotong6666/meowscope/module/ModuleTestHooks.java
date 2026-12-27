package io.github.xiaotong6666.meowscope.module;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/** Release build has no fixture integration. */
final class ModuleTestHooks {
    ModuleTestHooks(XposedModule module) {}

    boolean active() {
        return false;
    }

    void onEndpoint(String packageName, ClassLoader loader, TargetEndpoint endpoint) {}

    void onPackageReady(PackageReadyParam param, String processName) {}
}
