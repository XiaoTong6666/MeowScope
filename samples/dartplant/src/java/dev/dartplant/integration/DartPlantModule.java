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

package dev.dartplant.integration;

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
import io.github.libxposed.api.XposedModuleInterface;

/** Uses DartPlant's own fixture JNI ABI; native implementation and provenance are supplied separately. */
public final class DartPlantModule implements DynamicScript, XposedModuleInterface {
    private static final int CALLBACK_ABI_VERSION = 2;
    private static native long nativeStatus();
    private static native long nativeBootstrapEntry();
    private static native long nativeCountsEntry();
    private static native long nativeRetireEntry();
    private static native long nativeMappingEntry();
    private static native long nativeExceptionEntry();
    private static native long nativeObjectRootEntry();
    private static native long nativeLoaderDrainEntry();
    private static native long nativeTypeArgsPrepareEntry();
    private static native long nativeTypeArgsProbeEntry();
    private static native long nativeP6InstallEntry();
    private static native long nativeP6ProbeEntry();
    private static native long nativeClosureInstallEntry();
    private static native long nativeClosureProbeEntry();
    private static native long nativeOrdinaryInstallEntry();
    private static native long nativeOrdinaryMarkSharedEntry();
    private static native long nativeOrdinaryProbeEntry();
    private ScriptContext context;

    public void onStart(ScriptContext context) {
        this.context = context;
        // Bound logcat evidence to this deployment before native_init can emit any records.
        android.util.Log.i("DartPlantModule", "DARTPLANT_DEPLOYMENT_RUN script=" + context.scriptId() + ";");
        System.loadLibrary("dartplant");
        if (nativeStatus() != 1) throw new IllegalStateException("DartPlant LSP native host not ready");
        context.log("DARTPLANT_NATIVE_API_READY");
        android.util.Log.i("DartPlantModule", "DARTPLANT_HOST {event=module_loaded, native_ready=true, process=" + context.target().processName() + "}");
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!"dev.dartplant.dartplant_fixture.meowscope".equals(param.getPackageName())) return;
        try {
            Class<?> probe = param.getClassLoader().loadClass("dev.dartplant.dartplant_fixture.ExternalModuleProbe");
            int callbackAbi = (Integer) probe.getDeclaredMethod("callbackAbiVersion").invoke(null);
            if (callbackAbi != CALLBACK_ABI_VERSION) {
                throw new IllegalStateException("DartPlant callback ABI mismatch: module="
                        + CALLBACK_ABI_VERSION + " fixture=" + callbackAbi);
            }
            var hook = context.lsp().hook(probe.getDeclaredMethod("value"))
                    .setId(context.scriptId()).intercept(chain -> ((Integer) chain.proceed()) + 100);
            context.onClose(hook::unhook);
            probe.getDeclaredMethod("registerCallbacks", long.class, long.class, long.class,
                            long.class, long.class, long.class, long.class, long.class, long.class,
                            long.class, long.class, long.class, long.class, long.class, long.class,
                            long.class)
                    .invoke(null, nativeBootstrapEntry(), nativeCountsEntry(),
                            nativeRetireEntry(), nativeMappingEntry(), nativeExceptionEntry(),
                            nativeObjectRootEntry(), nativeLoaderDrainEntry(),
                            nativeTypeArgsPrepareEntry(), nativeTypeArgsProbeEntry(),
                            nativeP6InstallEntry(), nativeP6ProbeEntry(),
                            nativeClosureInstallEntry(), nativeClosureProbeEntry(),
                            nativeOrdinaryInstallEntry(), nativeOrdinaryMarkSharedEntry(),
                            nativeOrdinaryProbeEntry());
            android.util.Log.i("DartPlantModule", "DARTPLANT_HOST {event=package_ready, hook=installed, "
                    + "bootstrap=registered, callback_abi=" + callbackAbi + "}");
            context.log("DARTPLANT_FLUTTER_CALLBACKS_READY replay=" + context.lspLifecycleReplay());
        } catch (Exception failure) {
            throw new IllegalStateException("DartPlant fixture registration failed", failure);
        }
    }
}
