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

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.os.Process;

/** Exported solely for authenticated target registration. All controller operations require our exact UID. */
public final class ControlProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        ControlState.get(getContext());
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle input) {
        int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
        if (!"register".equals(method) && !"unregister".equals(method) && uid != Process.myUid())
            throw new SecurityException("Only the installed controller UID may issue commands");
        long identity = Binder.clearCallingIdentity();
        try {
            ControlState state = ControlState.get(getContext());
            if ("register".equals(method)) return state.register(input, uid, pid);
            if ("unregister".equals(method)) return state.unregister(input, uid, pid);
            if ("framework".equals(method)) return state.info();
            if ("frameworkReload".equals(method))
                return state.reloadFramework(input.getString("instance"), input.getBundle("extras"));
            if ("frameworkReloadResult".equals(method)) return state.reloadFrameworkResult(arg);
            if ("targets".equals(method)) return state.inventory();
            if ("traceStart".equals(method)) return state.startRootTrace(input);
            if ("traceRead".equals(method)) return state.rootTrace("read", input);
            if ("traceStop".equals(method)) return state.rootTrace("stop", input);
            if ("traceMark".equals(method)) return state.rootTrace("mark", input);
            if ("processCapabilities".equals(method)) return state.debugProcessCapabilities();
            if ("processRoles".equals(method))
                return state.enableDebugProcesses(input.getString("package"), input.getBoolean("enabled"));
            if ("pulse".equals(method)) {
                state.pulse();
                return reply("OK", "");
            }
            if ("scopeRequest".equals(method)) return state.requestScope(arg);
            if ("scopeResult".equals(method)) return state.scopeResult(arg);
            if ("scopeRemove".equals(method)) return state.removeScope(arg);
            if ("startupList".equals(method)) return state.startupProfiles();
            if ("startupArm".equals(method)) return state.armStartup(input);
            if ("startupArmAndTerminate".equals(method)) return state.armStartupAndTerminate(arg, input);
            if ("terminateTarget".equals(method)) return state.terminateTarget(arg);
            if ("processExitResult".equals(method)) return state.processExitResult(arg);
            if ("startupDisable".equals(method))
                return state.disableStartup(
                        input.getString("package"), input.getString("process"), input.getString("scriptId"));
            return state.route(method, input);
        } catch (SecurityException forbidden) {
            throw forbidden;
        } catch (DeadObjectException gone) {
            return reply("PROCESS_GONE", gone.toString());
        } catch (IllegalStateException offline) {
            return reply("FRAMEWORK_UNAVAILABLE", offline.getMessage());
        } catch (Exception error) {
            return reply("BAD_REQUEST", error.toString());
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        throw new UnsupportedOperationException();
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
