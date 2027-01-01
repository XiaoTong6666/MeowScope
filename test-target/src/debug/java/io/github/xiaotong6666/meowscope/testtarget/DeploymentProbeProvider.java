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

package io.github.xiaotong6666.meowscope.testtarget;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;

/** Debug-only observation/negative control. It does not deploy scripts or provide a fallback engine. */
public final class DeploymentProbeProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        try {
            if (Binder.getCallingUid()
                    != getContext().getPackageManager().getApplicationInfo("io.github.xiaotong6666.meowscope", 0).uid)
                throw new SecurityException("Controller only");
            Bundle result = new Bundle();
            if ("endpoint-state".equals(method)) {
                result = DeploymentProbe.endpointState == null ? new Bundle() : DeploymentProbe.endpointState.call();
                result.putBoolean("bridgeReady", DeploymentProbe.endpointState != null);
            } else if ("native-add".equals(method)) {
                NativeProbe.load();
                result.putInt("value", NativeProbe.add(1, 2));
            } else if ("bundle".equals(method)) {
                Bundle business = new Bundle();
                business.putString("code", "BUSINESS");
                result.putString("value", business.getString("code"));
            } else if ("delayFailure".equals(method)) {
                DeploymentProbe.delayFailure = true;
                DeploymentProbe.startEntered = new java.util.concurrent.CountDownLatch(1);
                DeploymentProbe.startRelease = new java.util.concurrent.CountDownLatch(1);
            } else if ("reset".equals(method)) {
                DeploymentProbe.delayFailure = false;
                DeploymentProbe.startEntered = new java.util.concurrent.CountDownLatch(1);
                DeploymentProbe.startRelease = new java.util.concurrent.CountDownLatch(1);
            } else if ("entered".equals(method))
                result.putBoolean("entered", DeploymentProbe.startEntered.getCount() == 0);
            else if ("release".equals(method)) DeploymentProbe.startRelease.countDown();
            else if ("value".equals(method)) result.putString("value", DeploymentProbe.value("x"));
            else if ("security".equals(method)) {
                long identity = Binder.clearCallingIdentity();
                try {
                    result.putBoolean(
                            "endpointDenied",
                            DeploymentProbe.unauthorized != null && DeploymentProbe.unauthorized.call());
                    try {
                        getContext()
                                .getContentResolver()
                                .call(
                                        Uri.parse("content://io.github.xiaotong6666.meowscope.control"),
                                        "targets",
                                        null,
                                        null);
                        result.putBoolean("providerDenied", false);
                    } catch (SecurityException expected) {
                        result.putBoolean("providerDenied", true);
                    }
                    try {
                        Bundle b = new Bundle();
                        b.putBinder("binder", new Binder());
                        getContext()
                                .getContentResolver()
                                .call(
                                        Uri.parse("content://io.github.xiaotong6666.meowscope.XposedService"),
                                        "SendBinder",
                                        null,
                                        b);
                        result.putBoolean("sdkProviderDenied", false);
                    } catch (SecurityException expected) {
                        result.putBoolean("sdkProviderDenied", true);
                    }
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
            } else if ("die".equals(method))
                new Handler(Looper.getMainLooper())
                        .postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 200);
            else throw new IllegalArgumentException("Unknown method");
            return result;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        return null;
    }

    @Override
    public String getType(Uri u) {
        return null;
    }

    @Override
    public Uri insert(Uri u, ContentValues v) {
        return null;
    }

    @Override
    public int delete(Uri u, String s, String[] a) {
        return 0;
    }

    @Override
    public int update(Uri u, ContentValues v, String s, String[] a) {
        return 0;
    }
}
