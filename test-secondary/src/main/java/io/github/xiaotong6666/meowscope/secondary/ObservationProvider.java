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

package io.github.xiaotong6666.meowscope.secondary;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;

/** Only observes the fixture's pure method; deployment always comes from the actual injected module. */
public final class ObservationProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        PhaseProbe.mark("provider-create");
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        try {
            if (Binder.getCallingUid()
                    != getContext().getPackageManager().getApplicationInfo("io.github.xiaotong6666.meowscope", 0).uid)
                throw new SecurityException("Controller only");
            if (method.startsWith("stability-")) return StabilityProbe.call(method);
            if ("process".equals(method))
                return ProcessProbeBindings.connect(getContext(), arg, Binder.getCallingUid());
            if ("syscall".equals(method)) return SyscallProbe.run();
            if ("syscall-burst".equals(method)) return SyscallProbe.burst();
            if ("phases".equals(method)) return PhaseProbe.snapshot();
            if ("release-reload".equals(method)) {
                PhaseProbe.releaseReload();
                return PhaseProbe.snapshot();
            }
            if ("analysis".equals(method)) {
                try {
                    return AnalysisProbe.run(getContext());
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }
            if (!"value".equals(method)) throw new IllegalArgumentException("Unknown operation");
            Bundle result = new Bundle();
            result.putString("value", Probe.value("x"));
            result.putInt("pid", android.os.Process.myPid());
            return result;
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            throw new SecurityException(missing);
        }
    }

    @Override
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        throw new UnsupportedOperationException();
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
