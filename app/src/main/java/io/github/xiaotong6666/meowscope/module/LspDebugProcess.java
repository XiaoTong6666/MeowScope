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

import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.lang.reflect.Method;

/** Versioned optional framework transport. A null response means the installed framework lacks it. */
public final class LspDebugProcess {
    private static final int TRANSACTION = 0x4c535044;
    private static final String DESCRIPTOR = "io.github.libxposed.debug.process.v1";

    private LspDebugProcess() {}

    static IBinder from(Object moduleLoaded) throws Exception {
        try {
            Method accessor = moduleLoaded.getClass().getMethod("getLspProcessService");
            accessor.setAccessible(true);
            return (IBinder) accessor.invoke(moduleLoaded);
        } catch (NoSuchMethodException unsupported) {
            return null;
        }
    }

    public static Bundle request(IBinder service, String operation, Bundle input) throws RemoteException {
        if (service == null) return null;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(operation);
            data.writeBundle(input == null ? new Bundle() : input);
            if (!service.transact(TRANSACTION, data, reply, 0)) return null;
            reply.readException();
            return reply.readBundle(LspDebugProcess.class.getClassLoader());
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
