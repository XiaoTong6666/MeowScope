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

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import dalvik.system.DexClassLoader;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.compiler.NativeCompiler;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** One job per private process; controller death and unbinding also terminate the compiler. */
public final class CompilerService extends Service {
    private final AtomicBoolean accepted = new AtomicBoolean();
    private final ICompilerService.Stub binder = new ICompilerService.Stub() {
        @Override
        public boolean compile(String id, String language, String entry, String source, ICompilerReply reply)
                throws RemoteException {
            checkCaller();
            ScriptLibrary.get(CompilerService.this).validateId(id);
            if (reply == null) throw new IllegalArgumentException("Missing compiler reply");
            if (!accepted.compareAndSet(false, true)) return false;
            IBinder.DeathRecipient ownerDied = CompilerService::exit;
            try {
                reply.asBinder().linkToDeath(ownerDied, 0);
                new Thread(() -> execute(id, language, entry, source, reply, ownerDied), "script-compiler").start();
            } catch (Throwable failure) {
                exit();
            }
            return true;
        }

        @Override
        public void cancel() {
            checkCaller();
            exit();
        }
    };

    private static void checkCaller() {
        if (Binder.getCallingUid() != Process.myUid()) throw new SecurityException("Compiler is application-private");
    }

    private static void exit() {
        Process.killProcess(Process.myPid());
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        exit();
        return false;
    }

    private void execute(
            String id,
            String name,
            String entry,
            String source,
            ICompilerReply reply,
            IBinder.DeathRecipient ownerDied) {
        String response = null;
        try {
            ScriptCompiler.Language language = ScriptCompiler.Language.valueOf(name);
            ScriptLibrary.deleteTree(new File(getCacheDir(), "compiler-jobs").toPath());
            File workspace = new File(getCacheDir(), "compiler-jobs/" + id);
            ClassLoader kotlin = null;
            File stdlib = null;
            NativeCompilerPlugin plugin = null;
            if (language == ScriptCompiler.Language.KOTLIN) {
                stdlib = library("kotlin-stdlib.jar");
                File distribution = library("kotlin-compiler.zip");
                kotlin = new DexClassLoader(
                        distribution.getAbsolutePath(),
                        getCodeCacheDir().getAbsolutePath(),
                        null,
                        CompilerService.class.getClassLoader().getParent());
            }
            ScriptCompiler.Result result;
            if (language.nativeCode()) {
                if (android.os.Build.VERSION.SDK_INT < 29)
                    throw new IOException(getString(R.string.native_android_version));
                plugin = NativeCompilerPlugin.installed(this);
                File distribution = library(plugin.context, "native-toolchain.zip");
                File toolchain = NativeCompiler.unpack(
                        distribution, new File(getNoBackupFilesDir(), "native-toolchain-v1"), sha256(distribution));
                result = new NativeCompiler()
                        .compile(
                                language,
                                entry,
                                source,
                                toolchain,
                                plugin.executables,
                                android.os.Build.SUPPORTED_ABIS[0],
                                Process.myPid(),
                                library("android.jar"),
                                library("script-api.jar"),
                                library("core-lambda-stubs.jar"),
                                workspace);
            } else
                result = new ScriptCompiler()
                        .compile(
                                language,
                                entry,
                                source,
                                library("android.jar"),
                                library("script-api.jar"),
                                library("core-lambda-stubs.jar"),
                                stdlib,
                                kotlin,
                                workspace,
                                () -> false);
            if (result.success()) {
                result = result.withBuildFingerprint(CompilerFingerprint.require(this, language, plugin));
            }
            response = result.serialize();
        } catch (Throwable failure) {
            android.util.Log.e("meowscope-compiler", "Compiler process failed", failure);
            try {
                String message = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage());
                response = new JSONObject()
                        .put("failure", message.substring(0, Math.min(4096, message.length())))
                        .toString();
            } catch (Throwable ignored) {
                // An exhausted compiler still exits; the controller reports the missing result.
            }
        } finally {
            try {
                if (response != null) reply.complete(id, response);
            } catch (RemoteException ignored) {
            } finally {
                reply.asBinder().unlinkToDeath(ownerDied, 0);
                exit();
            }
        }
    }

    private File library(String name) throws Exception {
        return library(this, name);
    }

    private File library(android.content.Context resources, String name) throws Exception {
        File directory = new File(getNoBackupFilesDir(), "compiler-v2");
        Files.createDirectories(directory.toPath());
        String expected;
        try (InputStream input = resources.getAssets().open("compiler/" + name + ".sha256")) {
            expected = new String(ScriptLibrary.readBounded(this, input, 128), StandardCharsets.US_ASCII).trim();
        }
        File output = new File(directory, name);
        if (output.isFile() && expected.equals(sha256(output)) && !output.canWrite()) return output;
        File temporary = new File(directory, name + ".tmp");
        Files.deleteIfExists(temporary.toPath());
        try {
            try (InputStream input = resources.getAssets().open("compiler/" + name);
                    OutputStream stream = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) stream.write(buffer, 0, count);
            }
            if (!expected.equals(sha256(temporary))) throw new IOException(getString(R.string.dependency_check_failed));
            if (!temporary.setReadOnly()) throw new IOException(getString(R.string.dependency_read_only_failed));
            Files.move(temporary.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
        return output;
    }

    private static String sha256(File file) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder value = new StringBuilder();
        for (byte b : digest.digest()) value.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return value.toString();
    }
}
