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

import android.app.*;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.*;
import android.system.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Focused native-fd tests; no external document, notification, or unrelated application is read. */
public final class ImportCancellationInstrumentation {
    private final Instrumentation instrumentation;
    private final String selectedCase;

    private ImportCancellationInstrumentation(Instrumentation instrumentation, Bundle arguments) {
        this.instrumentation = instrumentation;
        selectedCase = arguments.getString("case");
        if (selectedCase != null
                && !java.util.Arrays.asList("pipe", "pre-cancel", "slice", "reliable", "activity")
                        .contains(selectedCase)) throw new IllegalArgumentException("Unknown import cancellation case");
        expected = "observe".equals(arguments.getString("phase")) ? arguments.getString("expected") : null;
        if ("observe".equals(arguments.getString("phase")) && expected == null)
            throw new IllegalArgumentException("Missing expected value");
    }

    private Context getTargetContext() {
        return instrumentation.getTargetContext();
    }

    private void runOnMainSync(Runnable task) {
        instrumentation.runOnMainSync(task);
    }

    private void waitForIdleSync() {
        instrumentation.waitForIdleSync();
    }

    private Activity startActivitySync(Intent intent) throws Exception {
        ComponentName component = intent.getComponent();
        if (component == null
                || !ControlActivity.class.getName().equals(component.getClassName())
                || !getTargetContext().getPackageName().equals(component.getPackageName()))
            throw new IllegalArgumentException("Only the controller fixture Activity may be launched");
        Instrumentation.ActivityMonitor monitor =
                instrumentation.addMonitor(ControlActivity.class.getName(), null, false);
        try {
            // An instrumentation-only background process may not receive an OEM activity-start exemption.
            // Use the explicit test-driver shell launch, and keep the Activity observation itself finite.
            String command = "am start -n " + component.flattenToString();
            // Drain the short non-waiting command output: closing its pipe before am writes can
            // terminate the launcher with SIGPIPE before it asks ActivityManager to start anything.
            try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.getUiAutomation().executeShellCommand(command))) {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] bytes = new byte[1024];
                int total = 0, count;
                while ((count = output.read(bytes)) != -1) {
                    if ((total += count) > 8192) throw new AssertionError("Controller launch output exceeded limit");
                    response.write(bytes, 0, count);
                }
                String launch = response.toString("UTF-8");
                if (launch.contains("Error:") || launch.contains("Exception"))
                    throw new AssertionError("Controller shell launch failed: " + launch);
            }
            Activity activity = monitor.waitForActivityWithTimeout(5000);
            if (activity == null)
                throw new AssertionError("Controller Activity launch was not observed within 5 seconds");
            return activity;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private interface CaseBody {
        void run() throws Exception;
    }

    private void group(String name, CaseBody body) throws Exception {
        if (selectedCase != null && !selectedCase.equals(name)) return;
        android.util.Log.i("meowscope-DEPLOYMENT-import", "IMPORT_CANCEL_CASE BEGIN " + name);
        body.run();
        android.util.Log.i("meowscope-DEPLOYMENT-import", "IMPORT_CANCEL_CASE PASS " + name + " checks=" + checks);
    }

    private int checks;
    private String expected;
    private Class<?> cancellationType, readerType;

    private Object cancellation() throws Exception {
        var constructor = cancellationType.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private boolean cancel(Object token) throws Exception {
        var method = cancellationType.getDeclaredMethod("cancel");
        method.setAccessible(true);
        return (Boolean) method.invoke(token);
    }

    private InputStream take(AssetFileDescriptor asset, Object token) throws Exception {
        var method = readerType.getDeclaredMethod("take", AssetFileDescriptor.class, cancellationType);
        method.setAccessible(true);
        try {
            return (InputStream) method.invoke(null, asset, token);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
            throw (Error) error.getCause();
        }
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private void closed(FileDescriptor fd) throws Exception {
        try {
            Os.fstat(fd);
            throw new AssertionError("Source descriptor still open");
        } catch (ErrnoException failure) {
            check(failure.errno == OsConstants.EBADF, "Unexpected close result");
        }
    }

    private void blockedPipe() throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        FileDescriptor descriptor = pipe[0].getFileDescriptor();
        Object token = cancellation();
        InputStream reader = take(new AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH), token);
        CountDownLatch entered = new CountDownLatch(1), finished = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread thread = new Thread(
                () -> {
                    entered.countDown();
                    try {
                        reader.read(new byte[16]);
                        error.set(new AssertionError("Open idle pipe returned before cancellation"));
                    } catch (Throwable failure) {
                        error.set(failure);
                    } finally {
                        try {
                            reader.close();
                        } catch (IOException failure) {
                            error.set(failure);
                        }
                        finished.countDown();
                    }
                },
                "deployment-document-pipe-test");
        thread.setDaemon(true);
        thread.start();
        try {
            check(entered.await(2, TimeUnit.SECONDS), "Reader did not start");
            check(!finished.await(150, TimeUnit.MILLISECONDS), "Idle pipe did not remain open");
            check(cancel(token), "Cancellation was not admitted");
            check(finished.await(2, TimeUnit.SECONDS), "Cancellation did not release idle pipe read");
            check(
                    error.get() instanceof OperationCanceledException,
                    "Expected cancellation, got "
                            + (error.get() == null
                                    ? "none"
                                    : error.get().getClass().getName()));
            // Writer is deliberately still open: exit was not caused by producer EOF or cross-thread fd close.
            Os.fstat(pipe[1].getFileDescriptor());
            check(pipe[1].getFileDescriptor().valid(), "Producer unexpectedly closed");
            closed(descriptor);
        } finally {
            cancel(token);
            pipe[1].close();
            thread.join(2000);
            reader.close();
        }
    }

    private void canceledBeforeTake() throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        FileDescriptor descriptor = pipe[0].getFileDescriptor();
        Object token = cancellation();
        cancel(token);
        try {
            try {
                take(new AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH), token);
                throw new AssertionError("Canceled reader accepted");
            } catch (OperationCanceledException expected) {
                checks++;
            }
            closed(descriptor);
        } finally {
            pipe[1].close();
            pipe[0].close();
        }
    }

    private void assetWindow() throws Exception {
        File file = File.createTempFile(
                "deployment-document-", ".dexs", getTargetContext().getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write("PREFIXbodySUFFIX".getBytes(StandardCharsets.UTF_8));
            }
            ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            FileDescriptor raw = descriptor.getFileDescriptor();
            try (InputStream reader = take(new AssetFileDescriptor(descriptor, 6, 4), cancellation())) {
                byte[] buffer = new byte[16];
                int count = reader.read(buffer);
                check(
                        count == 4 && "body".equals(new String(buffer, 0, count, StandardCharsets.UTF_8)),
                        "AFD offset/length ignored");
                check(reader.read() == -1, "Read escaped declared document window");
                // EOF closes source before stage() performs potentially slower remote publication.
                closed(raw);
            }
        } finally {
            if (!file.delete()) file.deleteOnExit();
        }
    }

    private void reliablePipeError() throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        FileDescriptor descriptor = pipe[0].getFileDescriptor();
        InputStream reader =
                take(new AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH), cancellation());
        try {
            pipe[1].closeWithError("DEPLOYMENT intentional document producer failure");
            try {
                reader.read();
                throw new AssertionError("Reliable pipe error treated as clean EOF");
            } catch (IOException expected) {
                checks++;
            }
            closed(descriptor);
        } finally {
            reader.close();
            pipe[1].close();
        }
    }

    private Bundle source(String operation) {
        return getTargetContext()
                .getContentResolver()
                .call(
                        Uri.parse("content://io.github.xiaotong6666.meowscope.test.idle-document/blocked.dexs"),
                        operation,
                        null,
                        null);
    }

    private void activityDestroy() throws Exception {
        java.util.Map<String, Object> before = new java.util.HashMap<>();
        var preferences = getTargetContext().getSharedPreferences("ui-control", 0);
        for (var entry : preferences.getAll().entrySet())
            if (entry.getKey().startsWith("import.")) before.put(entry.getKey(), entry.getValue());
        Activity activity = startActivitySync(
                new Intent(getTargetContext(), ControlActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Throwable originalFailure = null;
        try {
            Method receive =
                    ControlActivity.class.getDeclaredMethod("onActivityResult", int.class, int.class, Intent.class);
            receive.setAccessible(true);
            Intent document = new Intent()
                    .setData(Uri.parse("content://io.github.xiaotong6666.meowscope.test.idle-document/blocked.dexs"));
            runOnMainSync(() -> {
                try {
                    receive.invoke(activity, 3103, Activity.RESULT_OK, document);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            });
            long until = SystemClock.elapsedRealtime() + 5000;
            while (!source("stats").getBoolean("opened") && SystemClock.elapsedRealtime() < until) Thread.sleep(30);
            check(source("stats").getBoolean("opened"), "Activity import did not open test source");
            check(!source("stats").getBoolean("readerClosed"), "Idle source did not remain open before destroy");
            runOnMainSync(activity::finish);
            waitForIdleSync();
            until = SystemClock.elapsedRealtime() + 5000;
            Bundle state;
            do {
                state = source("stats");
                if (state.getBoolean("readerClosed")) break;
                Thread.sleep(30);
            } while (SystemClock.elapsedRealtime() < until);
            check(
                    state.getBoolean("readerClosed") && state.getBoolean("writerHeld"),
                    "Destroy did not close reader while uncooperative producer stayed open");
            java.util.Map<String, Object> after = new java.util.HashMap<>();
            for (var entry : preferences.getAll().entrySet())
                if (entry.getKey().startsWith("import.")) after.put(entry.getKey(), entry.getValue());
            check(before.equals(after), "Destroyed import published a new durable selection");
        } catch (Exception | Error failure) {
            originalFailure = failure;
            throw failure;
        } finally {
            try {
                runOnMainSync(activity::finish);
                source("release");
            } catch (RuntimeException | Error cleanup) {
                if (originalFailure == null) throw cleanup;
                originalFailure.addSuppressed(cleanup);
            }
        }
    }

    public static Bundle run(Instrumentation instrumentation, Bundle arguments) throws Exception {
        return new ImportCancellationInstrumentation(instrumentation, arguments).run();
    }

    private Bundle run() throws Exception {
        Bundle result = new Bundle();
        if (expected != null) {
            Bundle value = getTargetContext()
                    .getContentResolver()
                    .call(
                            Uri.parse("content://io.github.xiaotong6666.meowscope.secondary.observe"),
                            "value",
                            null,
                            null);
            check(value != null && expected.equals(value.getString("value")), "Secondary observed value mismatch");
            result.putString("stream", "DEPLOYMENT OBSERVE PASS value=" + value.getString("value") + "\n");
        } else {
            ClassLoader loader = ControlActivity.class.getClassLoader();
            cancellationType = Class.forName(
                    io.github.xiaotong6666.meowscope.editor.DocumentImport.class.getName() + "$ImportCancellation",
                    true,
                    loader);
            readerType = Class.forName(
                    io.github.xiaotong6666.meowscope.editor.DocumentImport.class.getName()
                            + "$PollingDocumentInputStream",
                    true,
                    loader);
            group("pipe", this::blockedPipe);
            group("pre-cancel", this::canceledBeforeTake);
            group("slice", this::assetWindow);
            group("reliable", this::reliablePipeError);
            group("activity", this::activityDestroy);
            result.putString(
                    "stream",
                    "DEPLOYMENT IMPORT_CANCEL PASS checks=" + checks + " case="
                            + (selectedCase == null ? "all" : selectedCase) + "\n");
        }
        return result;
    }
}
