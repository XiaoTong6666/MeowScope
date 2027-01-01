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
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import io.github.xiaotong6666.meowscope.R;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;

/** The installed, same-signer compiler package owns executable files; no plugin code is loaded. */
public final class NativeCompilerPlugin {
    public static final String PACKAGE = "io.github.xiaotong6666.meowscope.compiler";
    public static final long MAX_APK_BYTES = 384L * 1024 * 1024;
    private static final int FLAGS = PackageManager.GET_META_DATA | PackageManager.GET_SIGNING_CERTIFICATES;
    public final Context context;
    public final File executables;
    public final String version;

    private NativeCompilerPlugin(Context context, PackageInfo info) {
        this.context = context;
        executables = new File(info.applicationInfo.nativeLibraryDir);
        version = info.versionName;
    }

    public static NativeCompilerPlugin installed(Context context) throws IOException {
        requirePlatform(context);
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(PACKAGE, FLAGS);
            validate(context, info);
            if (!info.applicationInfo.enabled)
                throw new IOException(context.getString(R.string.compiler_plugin_disabled));
            NativeCompilerPlugin plugin = new NativeCompilerPlugin(context.createPackageContext(PACKAGE, 0), info);
            for (String name : new String[] {"clang", "lld", "compiler_process"}) {
                File executable = new File(plugin.executables, "libmeowscope_" + name + ".so");
                if (!executable.isFile() || !executable.canExecute())
                    throw new IOException(context.getString(R.string.compiler_plugin_incomplete));
            }
            return plugin;
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException(context.getString(R.string.compiler_plugin_missing), missing);
        }
    }

    public static void validateArchive(Context context, File apk) throws IOException {
        requirePlatform(context);
        if (apk.length() == 0 || apk.length() > MAX_APK_BYTES)
            throw new IOException(context.getString(R.string.compiler_plugin_size));
        validate(context, context.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), FLAGS));
    }

    private static void requirePlatform(Context context) throws IOException {
        if (Build.VERSION.SDK_INT < 29) throw new IOException(context.getString(R.string.native_android_version));
    }

    private static void validate(Context context, PackageInfo info) throws IOException {
        if (Build.VERSION.SDK_INT < 29) throw new IOException(context.getString(R.string.native_android_version));
        if (info == null || !PACKAGE.equals(info.packageName) || info.applicationInfo == null)
            throw new IOException(context.getString(R.string.compiler_plugin_invalid));
        Bundle metadata = info.applicationInfo.metaData;
        if (metadata == null || metadata.getInt("meowscope.compiler.api") != 1)
            throw new IOException(context.getString(R.string.compiler_plugin_api));
        if (!Build.SUPPORTED_ABIS[0].equals(metadata.getString("meowscope.compiler.abi")))
            throw new IOException(context.getString(R.string.compiler_plugin_abi, Build.SUPPORTED_ABIS[0]));
        try {
            PackageInfo owner = context.getPackageManager().getPackageInfo(context.getPackageName(), FLAGS);
            if (info.signingInfo == null
                    || owner.signingInfo == null
                    || !new HashSet<>(Arrays.asList(info.signingInfo.getApkContentsSigners()))
                            .equals(new HashSet<>(Arrays.asList(owner.signingInfo.getApkContentsSigners()))))
                throw new IOException(context.getString(R.string.compiler_plugin_signer));
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException(context.getString(R.string.compiler_plugin_signer), missing);
        }
    }
}
