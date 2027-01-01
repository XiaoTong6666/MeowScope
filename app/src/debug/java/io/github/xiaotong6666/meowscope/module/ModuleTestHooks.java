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

package io.github.xiaotong6666.meowscope.module;

import android.util.Log;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import io.github.xiaotong6666.meowscope.lookup.DexKitNativeLoader;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptTarget;
import java.util.*;
import java.util.zip.ZipFile;

/** Debug-only fixture integration; no probe classes or payloads enter the release module. */
final class ModuleTestHooks {
    private final XposedModule module;
    private ScriptSession session;

    ModuleTestHooks(XposedModule module) {
        this.module = module;
    }

    boolean active() {
        return session != null;
    }

    void onEndpoint(String packageName, ClassLoader loader, TargetEndpoint endpoint) throws Exception {
        if (!packageName.equals("io.github.xiaotong6666.meowscope.testtarget")) return;
        loader.loadClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe")
                .getField("unauthorized")
                .set(null, (java.util.concurrent.Callable<Boolean>) () -> {
                    long identity = android.os.Binder.clearCallingIdentity();
                    try {
                        endpoint.describe();
                        return false;
                    } catch (SecurityException expected) {
                        return true;
                    } finally {
                        android.os.Binder.restoreCallingIdentity(identity);
                    }
                });
    }

    void onPackageReady(PackageReadyParam param, String processName) {
        if (!param.getPackageName().equals("io.github.xiaotong6666.meowscope.testtarget") || session != null) return;
        try (ZipFile apk = new ZipFile(module.getModuleApplicationInfo().sourceDir)) {
            var entry = apk.getEntry("assets/hello-runtime.dexs");
            if (entry == null) throw new IllegalStateException("Missing embedded fixture");
            session = FixtureBootstrap.start(
                    apk.getInputStream(entry),
                    new ScriptTarget(param.getPackageName(), processName, param.getClassLoader()),
                    message -> module.log(Log.INFO, "meowscope-RUNTIME", message));
            param.getClassLoader()
                    .loadClass("io.github.xiaotong6666.meowscope.testtarget.RuntimeProbe")
                    .getMethod("markLsp", String.class)
                    .invoke(null, session.sessionId());
            var lifecycle = apk.getEntry("assets/hook-lifecycle.dexs");
            if (lifecycle == null) throw new IllegalStateException("Missing HOOK_LIFECYCLE fixture");
            var bundle = new DexsBundleReader().read(apk.getInputStream(lifecycle), DexsBundleReader.LOCAL_FIXTURE);
            Class<?> probe =
                    param.getClassLoader().loadClass("io.github.xiaotong6666.meowscope.testtarget.HookLifecycleProbe");
            probe.getField("bridge")
                    .set(
                            null,
                            new HookLifecycleHarness(
                                    new ScriptTarget(param.getPackageName(), processName, param.getClassLoader()),
                                    new LspBackend(module),
                                    bundle,
                                    message -> module.log(Log.INFO, "meowscope-HOOK_LIFECYCLE", message)));

            List<String> sources = new ArrayList<>();
            sources.add(param.getApplicationInfo().sourceDir);
            if (param.getApplicationInfo().splitSourceDirs != null)
                Collections.addAll(sources, param.getApplicationInfo().splitSourceDirs);
            ScriptTarget lookupTarget =
                    new ScriptTarget(param.getPackageName(), processName, param.getClassLoader(), sources);
            var lookupEntry = apk.getEntry("assets/method-lookup.dexs");
            if (lookupEntry == null) throw new IllegalStateException("Missing LOOKUP fixture");
            var lookupBundle =
                    new DexsBundleReader().read(apk.getInputStream(lookupEntry), DexsBundleReader.LOCAL_FIXTURE);
            param.getClassLoader()
                    .loadClass("io.github.xiaotong6666.meowscope.testtarget.MethodLookupProbe")
                    .getField("bridge")
                    .set(
                            null,
                            new MethodLookupHarness(
                                    lookupTarget,
                                    new LspBackend(module),
                                    lookupBundle,
                                    new DexKitNativeLoader(module.getModuleApplicationInfo().nativeLibraryDir),
                                    new java.io.File(param.getApplicationInfo().dataDir, "cache"),
                                    message -> module.log(Log.INFO, "meowscope-LOOKUP", message)));

        } catch (Throwable error) {
            module.log(Log.ERROR, "meowscope-RUNTIME", "Fixture failed", error);
        }
    }
}
