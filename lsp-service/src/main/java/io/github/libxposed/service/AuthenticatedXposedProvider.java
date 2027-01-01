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

package io.github.libxposed.service;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;

/** Restricts the SDK's SendBinder entry to the platform/root transport, before caching any Binder. */
public final class AuthenticatedXposedProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        RemotePreferences.shouldNotifyCleared = true;
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (uid != 0 && uid != 1000) throw new SecurityException("Framework delivery only");
        if (!IXposedService.SEND_BINDER.equals(method) || extras == null)
            throw new IllegalArgumentException("Invalid framework delivery");
        IBinder binder = extras.getBinder("binder");
        if (binder == null) throw new IllegalArgumentException("Missing framework Binder");
        XposedServiceHelper.onBinderReceived(binder);
        return new Bundle();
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
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri u, String s, String[] a) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri u, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
