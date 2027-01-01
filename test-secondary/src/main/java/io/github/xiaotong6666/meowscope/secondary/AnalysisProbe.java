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
import android.os.*;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.net.*;
import java.util.concurrent.*;
import org.json.*;

/** Known Java -> JNI -> JSON -> report -> UI path, with no network request or module test bridge. */
public final class AnalysisProbe {
    private static final IllegalStateException EXPECTED = new IllegalStateException("fixture original exception");

    public static native String nativeSnapshot();

    public static native int snapshotCalls();

    @dalvik.annotation.optimization.FastNative
    public static native int fastLength(String value);

    @dalvik.annotation.optimization.CriticalNative
    public static native long criticalSum(long a, long b);

    public static native int specialCalls(boolean critical);

    public static JSONObject collect() throws Exception {
        return report(new JSONArray(nativeSnapshot()));
    }

    public static JSONObject report(JSONArray values) throws Exception {
        return new JSONObject().put("samples", values).put("count", values.length());
    }

    public static String render(JSONObject report) throws Exception {
        return "samples=" + report.getInt("count");
    }

    public static void fail() {
        throw EXPECTED;
    }

    public static Class<?> connectionType() throws Exception {
        return connection().getClass();
    }

    private static HttpURLConnection connection() throws Exception {
        return (HttpURLConnection) new URL("https://example.invalid/").openConnection();
    }

    private static Object process(String name, Class<?>[] signature, Object... args) throws Exception {
        Method method = android.os.Process.class.getDeclaredMethod(name, signature);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    private static void processSources(Bundle result) throws Exception {
        Object pids = process("getPids", new Class<?>[] {String.class, int[].class}, "/proc", new int[8]);
        Object commands = process("getPidsForCommands", new Class<?>[] {String[].class}, (Object)
                new String[] {"meowscope-no-such-process"});
        String[] names = {"Uid:", "Threads:"};
        long[] lines = new long[2];
        process(
                "readProcLines",
                new Class<?>[] {String.class, String[].class, long[].class},
                "/proc/self/status",
                names,
                lines);
        long[] stat = new long[1];
        Object parsed = process(
                "readProcFile",
                new Class<?>[] {String.class, int[].class, String[].class, long[].class, float[].class},
                "/proc/self/statm",
                new int[] {32 | 0x2000},
                null,
                stat,
                null);
        result.putBoolean("pids", pids instanceof int[]);
        result.putBoolean("commands", commands == null || commands instanceof int[]);
        result.putLong("sourceUid", lines[0]);
        result.putBoolean("procParsed", Boolean.TRUE.equals(parsed));
    }

    public static Bundle run(Context context) throws Exception {
        Bundle result = new Bundle();
        CountDownLatch complete = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            ProbeConnection connection = new ProbeConnection(context, result, complete);
            try {
                if (!context.bindService(
                        new Intent(context, AnalysisService.class), connection, Context.BIND_AUTO_CREATE))
                    throw new IllegalStateException("Fixture service bind rejected");
            } catch (Throwable failure) {
                result.putString("failure", failure.toString());
                complete.countDown();
            }
        });
        if (!complete.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Fixture main thread timed out");
        return result;
    }

    public static final class ProbeConnection implements ServiceConnection {
        final Context context;
        final Bundle result;
        final CountDownLatch complete;

        ProbeConnection(Context context, Bundle result, CountDownLatch complete) {
            this.context = context;
            this.result = result;
            this.complete = complete;
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            try {
                Parcel data = Parcel.obtain(), reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken("meowscope.fixture.analysis");
                    data.writeInt(35);
                    if (!service.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
                        throw new AssertionError("Binder rejected");
                    reply.readException();
                    result.putInt("binder", reply.readInt());
                } finally {
                    reply.recycle();
                    data.recycle();
                }
                JSONObject report = collect();
                TextView view = new TextView(context);
                view.setText(render(report));
                result.putString("text", view.getText().toString());
                result.putString("method", connection().getRequestMethod());
                try {
                    fail();
                } catch (IllegalStateException error) {
                    result.putBoolean("sameException", error == EXPECTED);
                }
                processSources(result);
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                try {
                    result.putString("fdKind", android.system.Os.readlink("/proc/self/fd/" + pipe[0].getFd()));
                    result.putBoolean(
                            "selfReadable",
                            android.system.Os.access("/proc/self/status", android.system.OsConstants.R_OK));
                } finally {
                    pipe[0].close();
                    pipe[1].close();
                }
                result.putInt("calls", snapshotCalls());
                result.putInt("fast", (Integer) AnalysisProbe.class
                        .getMethod("fastLength", String.class)
                        .invoke(null, "fixture"));
                result.putLong("critical", (Long) AnalysisProbe.class
                        .getMethod("criticalSum", long.class, long.class)
                        .invoke(null, 35L, 7L));
                result.putInt("fastCalls", specialCalls(false));
                result.putInt("criticalCalls", specialCalls(true));
                result.putInt("uid", android.os.Process.myUid());
            } catch (Throwable failure) {
                result.putString("failure", failure.getClass().getName() + ": " + failure.getMessage());
            } finally {
                context.unbindService(this);
                complete.countDown();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {}
    }

    private AnalysisProbe() {}
}
