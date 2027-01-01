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

package io.github.xiaotong6666.meowscope.control;

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.reply;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.system.Os;
import io.github.xiaotong6666.meowscope.trace.KernelProcess;
import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Bounded root transport for Android package lifecycle operations. No caller-supplied commands. */
public final class PackageControl {
    private static final String READY = "MEOWSCOPE_PACKAGE_READY\n";
    private static final long TIMEOUT_MS = 8000;

    private PackageControl() {}

    static Bundle execute(Context context, String operation, ApplicationInfo application, ComponentName component)
            throws Exception {
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        JSONObject request = new JSONObject()
                .put("operation", operation)
                .put("package", application.packageName)
                .put("uid", application.uid)
                .put("controllerUid", Os.getuid())
                .put("controllerPid", Os.getpid())
                .put("controllerTicks", KernelProcess.startTicks(Os.getpid()))
                .put("deadline", deadline);
        if (component != null) request.put("component", component.flattenToString());
        String apk = "'" + context.getApplicationInfo().sourceDir.replace("'", "'\\''") + "'";
        java.lang.Process helper;
        try {
            helper = new ProcessBuilder(
                            "su",
                            "-c",
                            "CLASSPATH=" + apk + " exec /system/bin/app_process /system/bin "
                                    + PackageControl.class.getName())
                    .redirectError(new File("/dev/null"))
                    .start();
        } catch (IOException unavailable) {
            return reply("ROOT_UNAVAILABLE", "su is unavailable");
        }
        try (InputStream input = helper.getInputStream();
                InputStream errors = helper.getErrorStream();
                OutputStream output = helper.getOutputStream()) {
            try {
                output.write((request + "\n").getBytes(StandardCharsets.UTF_8));
                output.close();
            } catch (IOException refused) {
                // su can refuse and close stdin before the request is written. Inspect its receipt below.
            }
            long remaining = Math.max(1, deadline - SystemClock.elapsedRealtime() + 500);
            if (!helper.waitFor(remaining, TimeUnit.MILLISECONDS))
                return reply("ACTION_UNCONFIRMED", "Root operation timed out; inspect package state before retrying");
            String response = read(input);
            if (!response.startsWith(READY))
                return reply("ROOT_UNAVAILABLE", "su did not start the package control helper");
            try {
                JSONObject result = new JSONObject(response.substring(READY.length()));
                if (!application.packageName.equals(result.getString("package"))
                        || application.uid != result.getInt("uid"))
                    throw new IOException("Package reply identity changed");
                Bundle bundle = reply(result.getString("code"), result.optString("message"));
                bundle.putString("backend", "ROOT");
                if (result.has("stopped")) bundle.putBoolean("stopped", result.getBoolean("stopped"));
                if (result.has("startResult")) bundle.putInt("startResult", result.getInt("startResult"));
                return bundle;
            } catch (Exception malformed) {
                return reply("ACTION_UNCONFIRMED", "Root helper exited without a valid completion receipt");
            }
        } finally {
            if (helper.isAlive()) helper.destroyForcibly();
        }
    }

    private static String read(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] bytes = new byte[1024];
        int count;
        while ((count = input.read(bytes)) != -1) {
            if (output.size() + count > 8192) throw new IOException("Package response exceeds limit");
            output.write(bytes, 0, count);
        }
        return output.toString(StandardCharsets.UTF_8.name());
    }

    private static void owner(JSONObject request) throws Exception {
        if (SystemClock.elapsedRealtime() >= request.getLong("deadline")
                || !KernelProcess.read(request.getInt("controllerPid"))
                        .matches(request.getInt("controllerUid"), request.getLong("controllerTicks")))
            throw new IOException("Package operation expired or controller exited");
    }

    public static void main(String[] args) {
        JSONObject result = new JSONObject();
        boolean ready = false;
        boolean dispatched = false;
        try {
            if (Os.getuid() != 0 || args.length != 0) throw new SecurityException("Root helper requires UID 0");
            JSONObject request = new JSONObject(read(System.in));
            String pkg = request.getString("package"), operation = request.getString("operation");
            int uid = request.getInt("uid"), user = uid / 100000;
            if (!pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
                    || uid % 100000 < android.os.Process.FIRST_APPLICATION_UID
                    || uid == request.getInt("controllerUid")
                    || !("launch".equals(operation) || "stop".equals(operation)))
                throw new IllegalArgumentException("Invalid package operation");
            long remaining = request.getLong("deadline") - SystemClock.elapsedRealtime();
            if (remaining <= 0 || remaining > TIMEOUT_MS) throw new IOException("Invalid package deadline");
            owner(request);
            result.put("package", pkg).put("uid", uid);
            System.out.print(READY);
            System.out.flush();
            ready = true;
            // This process may outlive a refused/interrupted su client. Late authorization must not dispatch work.
            Thread watchdog = new Thread(
                    () -> {
                        try {
                            while (true) {
                                owner(request);
                                Thread.sleep(100);
                            }
                        } catch (Exception expired) {
                            System.exit(2);
                        }
                    },
                    "package-deadline");
            watchdog.setDaemon(true);
            watchdog.start();
            Looper.prepareMainLooper();
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Object thread = threadClass.getMethod("systemMain").invoke(null);
            Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
            Context context = (Context) Context.class
                    .getMethod("createContextAsUser", UserHandle.class, int.class)
                    .invoke(system, UserHandle.getUserHandleForUid(uid), 0);
            ApplicationInfo application = context.getPackageManager().getApplicationInfo(pkg, 0);
            if (application.uid != uid) throw new SecurityException("Target installation changed");
            Object manager = Class.forName("android.app.ActivityManager")
                    .getMethod("getService")
                    .invoke(null);
            Class<?> managerClass = Class.forName("android.app.IActivityManager");
            Method call;
            Object[] parameters;
            if ("stop".equals(operation)) {
                call = managerClass.getMethod("forceStopPackage", String.class, int.class);
                parameters = new Object[] {pkg, user};
            } else {
                ComponentName component = ComponentName.unflattenFromString(request.getString("component"));
                Intent intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
                if (intent == null || component == null || !component.equals(intent.getComponent()))
                    throw new IllegalStateException("Launcher changed or is unavailable");
                Class<?> appThreadClass = Class.forName("android.app.IApplicationThread");
                Class<?> profilerClass = Class.forName("android.app.ProfilerInfo");
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    call = managerClass.getMethod(
                            "startActivityAsUserWithFeature",
                            appThreadClass,
                            String.class,
                            String.class,
                            Intent.class,
                            String.class,
                            IBinder.class,
                            String.class,
                            int.class,
                            int.class,
                            profilerClass,
                            Bundle.class,
                            int.class);
                    parameters = new Object[] {
                        null, "com.android.shell", null, intent, null, null, null, 0, 0, null, null, user
                    };
                } else {
                    call = managerClass.getMethod(
                            "startActivityAsUser",
                            appThreadClass,
                            String.class,
                            Intent.class,
                            String.class,
                            IBinder.class,
                            String.class,
                            int.class,
                            int.class,
                            profilerClass,
                            Bundle.class,
                            int.class);
                    parameters =
                            new Object[] {null, "com.android.shell", intent, null, null, null, 0, 0, null, null, user};
                }
            }
            owner(request);
            dispatched = true;
            Object outcome = call.invoke(manager, parameters);
            boolean stopped =
                    (context.getPackageManager().getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_STOPPED) != 0;
            result.put("stopped", stopped);
            if ("stop".equals(operation)) {
                result.put("code", stopped ? "OK" : "ACTION_UNCONFIRMED");
            } else {
                int start = (Integer) outcome;
                result.put("startResult", start);
                result.put("code", start >= 0 && start <= 3 ? "OK" : "LAUNCH_REJECTED");
            }
        } catch (Throwable failure) {
            try {
                Throwable cause = failure instanceof InvocationTargetException ? failure.getCause() : failure;
                result.put("code", dispatched ? "ACTION_UNCONFIRMED" : "ROOT_FAILED");
                String message = cause.getClass().getName() + ": " + cause.getMessage();
                result.put("message", message.substring(0, Math.min(message.length(), 512)));
            } catch (Exception ignored) {
            }
        }
        if (ready) System.out.println(result);
        System.exit(0);
    }
}
