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

package io.github.xiaotong6666.meowscope.editor;

import android.content.Context;
import android.os.Build;
import io.github.xiaotong6666.meowscope.BuildConfig;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Identifies the compiler inputs that can change the meaning of a published artifact. */
final class CompilerFingerprint {
    private static final String FORMAT = "compiler-fingerprint-v1";

    private CompilerFingerprint() {}

    static String current(Context context, ScriptCompiler.Language language) {
        try {
            return require(context, language, null);
        } catch (Exception unavailable) {
            return "";
        }
    }

    static String require(Context context, ScriptCompiler.Language language, NativeCompilerPlugin installed)
            throws Exception {
        List<String> inputs = new ArrayList<>();
        inputs.add(FORMAT);
        inputs.add("versionCode=" + BuildConfig.VERSION_CODE);
        inputs.add("abi=" + Build.SUPPORTED_ABIS[0]);
        digest(context, "android.jar", inputs);
        digest(context, "script-api.jar", inputs);
        digest(context, "core-lambda-stubs.jar", inputs);
        if (language == ScriptCompiler.Language.KOTLIN) {
            digest(context, "kotlin-compiler.zip", inputs);
            digest(context, "kotlin-stdlib.jar", inputs);
        }
        if (language.nativeCode()) {
            NativeCompilerPlugin plugin = installed == null ? NativeCompilerPlugin.installed(context) : installed;
            inputs.add("pluginVersion=" + String.valueOf(plugin.version));
            digest(plugin.context, "native-toolchain.zip", inputs);
        }
        return BundleSigner.sha256Hex(String.join("\n", inputs).getBytes(StandardCharsets.UTF_8));
    }

    private static void digest(Context context, String name, List<String> inputs) throws Exception {
        String digest;
        try (InputStream input = context.getAssets().open("compiler/" + name + ".sha256")) {
            digest = new String(ScriptLibrary.readBounded(context, input, 128), StandardCharsets.US_ASCII).trim();
        }
        if (!digest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid compiler asset digest");
        inputs.add(name + "=" + digest);
    }
}
