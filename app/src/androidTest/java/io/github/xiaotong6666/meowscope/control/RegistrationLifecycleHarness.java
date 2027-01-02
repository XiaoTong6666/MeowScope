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

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.*;
import io.github.libxposed.service.*;
import io.github.xiaotong6666.meowscope.protocol.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Real-device lifetime checks; duplicate delivery and pulse failure are explicitly injected. */
final class RegistrationLifecycleHarness {
    private static final String TARGET = MODULE + ".testtarget";
    private final Instrumentation instrumentation;
    private final ControlState state;

    private RegistrationLifecycleHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        state = ControlState.get(instrumentation.getTargetContext());
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private XposedService sdk() throws Exception {
        return (XposedService) field(ControlState.class, "service").get(state);
    }

    private void drain() throws Exception {
        ((ExecutorService) field(ControlState.class, "events").get(state))
                .submit(() -> {})
                .get(5, TimeUnit.SECONDS);
    }

    private void emit(String text) {
        Bundle stream = new Bundle();
        stream.putString("stream", "REGISTRATION_LIFECYCLE " + text + "\n");
        instrumentation.sendStatus(0, stream);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private Bundle probe() {
        return instrumentation
                .getTargetContext()
                .getContentResolver()
                .call(Uri.parse("content://" + TARGET + ".deployment"), "endpoint-state", null, null);
    }

    private boolean registered() throws Exception {
        Map<?, ?> targets = (Map<?, ?>) field(ControlState.class, "targets").get(state);
        synchronized (targets) {
            return !targets.isEmpty();
        }
    }

    private Bundle connected() throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            ArrayList<Bundle> targets = state.inventory().getParcelableArrayList("targets");
            if (targets != null)
                for (Bundle target : targets) {
                    if (!TARGET.equals(target.getString("package"))) continue;
                    Bundle response = state.route("describe", target);
                    if ("OK".equals(response.getString("code"))) return target;
                }
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("No authenticated fixture: " + state.connectionDiagnostics());
    }

    private void bindFailure() throws Exception {
        Bundle before = connected();
        drain();
        Bundle initial = probe();
        check(initial.getBoolean("endpoint") && initial.getBoolean("leaseAlive"), "Missing original lease " + initial);
        XposedService original = sdk();
        String epoch = original.getRemotePreferences(GROUP).getString("epoch", null);
        Field context = field(ControlState.class, "context");
        Context saved = (Context) context.get(state);
        AtomicBoolean fail = new AtomicBoolean(true);
        ContextWrapper failing = new ContextWrapper(saved) {
            @Override
            public void grantUriPermission(String pkg, Uri uri, int flags) {
                if (pkg.equals(TARGET) && fail.compareAndSet(true, false))
                    throw new SecurityException("FIXTURE_PULSE_GRANT_FAILURE_ONCE");
                super.grantUriPermission(pkg, uri, flags);
            }
        };
        var delivery = XposedServiceHelper.class.getDeclaredMethod("onBinderReceived", IBinder.class);
        delivery.setAccessible(true);
        IBinder binder = LspProcessTransport.binder(original);
        emit("BIND_INJECTION original=" + before + " endpoint=" + initial);
        try {
            context.set(state, failing);
            delivery.invoke(null, binder);
            drain();
            check(fail.get(), "Duplicate binder unexpectedly reran pulse");
            check(registered(), "Duplicate binder discarded registry");
            check(sdk() == original, "Duplicate binder replaced SDK wrapper");
            check(
                    Objects.equals(epoch, sdk().getRemotePreferences(GROUP).getString("epoch", null)),
                    "Duplicate changed epoch");
            emit("DUPLICATE_BIND_IDEMPOTENT authenticated=" + state.route("describe", before));
            // A forwarding Binder deliberately simulates a different connection identity.
            // All framework operations still go to the actual installed service.
            IBinder replacement = new Binder() {
                @Override
                protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                    return binder.transact(code, data, reply, flags);
                }
            };
            delivery.invoke(null, replacement);
            drain();
        } finally {
            context.set(state, saved);
        }
        check(!fail.get(), "Replacement pulse fault did not execute");
        check(!registered(), "Replacement did not clear registry");
        check(
                Objects.equals(epoch, sdk().getRemotePreferences(GROUP).getString("epoch", null)),
                "Failed pulse changed epoch");
        emit("REPLACEMENT_FAILED registryEmpty=true originalLease=" + probe());
        long until = SystemClock.elapsedRealtime() + 45000;
        while (!registered() && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
        check(registered(), "Lease confirmation failed to recover registry");
        Bundle after = connected();
        check(
                before.getInt("pid") == after.getInt("pid")
                        && Objects.equals(before.getString("instance"), after.getString("instance")),
                "Recovery replaced target");
        emit("BIND_RECOVERED automatically=true authenticated=true target=" + after);
    }

    private void lostConfirmation(boolean fixed) throws Exception {
        Bundle before = connected();
        Field leaseField = field(ControlState.class, "lease");
        IBinder saved = (IBinder) leaseField.get(state);
        var delivered = new CountDownLatch(1);
        var droppedId = new java.util.concurrent.atomic.AtomicReference<String>();
        var droppedReply = new java.util.concurrent.atomic.AtomicReference<IControlReply>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        IBinder transport = new IRegistrationLease.Stub() {
            @Override
            public void confirm(String id, String instance, IBinder endpoint, IControlReply callback)
                    throws RemoteException {
                if (calls.incrementAndGet() == 1) {
                    droppedId.set(id);
                    droppedReply.set(callback);
                    delivered.countDown();
                    return; // Deliberately lose one actual oneway acknowledgement; Binder stays alive.
                }
                IRegistrationLease.Stub.asInterface(saved).confirm(id, instance, endpoint, callback);
            }
        };
        try {
            leaseField.set(state, transport);
            state.pulse();
            before = connected();
            emit("CONFIRMATION_ARMED target=" + before);
            check(delivered.await(40, TimeUnit.SECONDS), "No real confirmation request");
            Bundle pending = probe();
            check(droppedId.get().equals(pending.getString("confirmation")), "Wrong in-flight request");
            emit("CONFIRMATION_REPLY_DROPPED id=" + droppedId.get());
            Thread.sleep(13000);
            Bundle afterTimeout = probe();
            check(
                    afterTimeout.getBoolean("leaseAlive") && registered(),
                    "Timeout incorrectly dropped healthy connection");
            if (fixed) check(afterTimeout.getString("confirmation") == null, "Expired confirmation retained");
            // A late negative result must not invalidate a newer request or the still-valid lease.
            Bundle late = new Bundle();
            late.putBoolean("registered", false);
            if (fixed) {
                droppedReply.get().onReply(droppedId.get(), late);
                Thread.sleep(500);
                check(probe().getBoolean("leaseAlive") && registered(), "Late acknowledgement invalidated connection");
            }
            var targets = (Map<?, ?>) field(ControlState.class, "targets").get(state);
            var clear = ControlState.class.getDeclaredMethod("clearTargets");
            clear.setAccessible(true);
            synchronized (targets) {
                clear.invoke(state);
            }
            long until = SystemClock.elapsedRealtime() + 45000;
            while (!registered() && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
            if (!fixed) {
                check(!registered() && calls.get() == 1, "Baseline did not remain stalled");
                emit("CONFIRMATION_BASELINE_STALLED actualRequests=" + calls.get() + " target=" + probe());
            } else {
                check(registered() && calls.get() >= 2, "Lost reply permanently stopped confirmation");
                Bundle after = connected();
                check(
                        before.getInt("pid") == after.getInt("pid")
                                && before.getString("instance").equals(after.getString("instance")),
                        "Recovery replaced target");
                droppedReply.get().onReply(droppedId.get(), late);
                Thread.sleep(500);
                check(probe().getBoolean("leaseAlive"), "Old confirmation invalidated new lease");
                emit("CONFIRMATION_RECOVERED actualRequests=" + calls.get() + " target=" + after);
            }
        } finally {
            leaseField.set(state, saved);
        }
    }

    private void lateConfirmation() throws Exception {
        Bundle before = connected();
        Field leaseField = field(ControlState.class, "lease");
        IBinder saved = (IBinder) leaseField.get(state);
        CountDownLatch oldArrived = new CountDownLatch(1), newArrived = new CountDownLatch(1);
        var oldId = new java.util.concurrent.atomic.AtomicReference<String>();
        var newId = new java.util.concurrent.atomic.AtomicReference<String>();
        var oldReply = new java.util.concurrent.atomic.AtomicReference<IControlReply>();
        var newReply = new java.util.concurrent.atomic.AtomicReference<IControlReply>();
        IBinder oldLease = new IRegistrationLease.Stub() {
            @Override
            public void confirm(String id, String instance, IBinder endpoint, IControlReply reply) {
                oldId.set(id);
                oldReply.set(reply);
                oldArrived.countDown();
            }
        };
        IBinder newLease = new IRegistrationLease.Stub() {
            @Override
            public void confirm(String id, String instance, IBinder endpoint, IControlReply reply) {
                newId.set(id);
                newReply.set(reply);
                newArrived.countDown();
            }
        };
        try {
            leaseField.set(state, oldLease);
            state.pulse();
            check(oldArrived.await(40, TimeUnit.SECONDS), "Old confirmation absent");
            leaseField.set(state, newLease);
            state.pulse();
            check(newArrived.await(40, TimeUnit.SECONDS), "New confirmation absent after connection rebuild");
            check(newId.get().equals(probe().getString("confirmation")), "New request not published");
            Bundle negative = new Bundle();
            negative.putBoolean("registered", false);
            oldReply.get().onReply(oldId.get(), negative);
            Thread.sleep(500);
            Bundle retained = probe();
            check(
                    retained.getBoolean("leaseAlive") && newId.get().equals(retained.getString("confirmation")),
                    "Old negative confirmation cleared the new lease/request " + retained);
            Bundle positive = new Bundle();
            positive.putBoolean("registered", true);
            newReply.get().onReply(newId.get(), positive);
            Thread.sleep(500);
            check(
                    probe().getBoolean("leaseAlive") && probe().getString("confirmation") == null,
                    "New reply not accepted");
            oldReply.get().onReply(oldId.get(), negative);
            Thread.sleep(500);
            check(probe().getBoolean("leaseAlive"), "Late old reply cleared acknowledged new lease");
            Bundle after = connected();
            check(
                    before.getInt("pid") == after.getInt("pid")
                            && before.getString("instance").equals(after.getString("instance")),
                    "Process/instance changed");
            emit("LATE_CONFIRMATION_IGNORED old=" + oldId.get() + " new=" + newId.get() + " target=" + after);
        } finally {
            leaseField.set(state, saved);
        }
    }

    private void setupExhausted() throws Exception {
        Bundle before = probe();
        emit("SETUP_LIMIT_OBSERVATION initial=" + before);
        long until = SystemClock.elapsedRealtime() + 25000;
        Bundle after;
        do {
            after = probe();
            if (after.getInt("setupAttempts") == 5) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        check(
                after.getInt("setupAttempts") == 5
                        && after.getInt("injectedFailures") == 5
                        && after.getInt("failureBudget") == 0,
                "Five failures not reached " + after);
        // The fault budget is exhausted: this same dependency now succeeds if called.
        Thread.sleep(12000);
        after = probe();
        check(after.getInt("pid") == before.getInt("pid") && !after.getBoolean("runtimeClosed"), "Runtime changed");
        check(
                after.getInt("setupAttempts") == 5
                        && !after.getBoolean("endpoint")
                        && !after.getBoolean("retryPending")
                        && after.getLong("registrationThreads") == 0,
                "Terminal setup unexpectedly resumed " + after);
        emit("SETUP_TERMINAL_CONFIRMED dependencyRestored=true after12s=" + after);
    }

    private void externalScope() throws Exception {
        XposedService service = sdk();
        check(!service.getScope().contains(TARGET), "Target must begin outside scope");
        emit("EXTERNAL_READY controllerPid=" + android.os.Process.myPid());
        long until = SystemClock.elapsedRealtime() + 30000;
        boolean injected = false;
        do {
            for (HookedTarget target : service.getRunningTargets())
                if (TARGET.equals(target.getProcessName()) && target.getState() == HookedTarget.State.UP_TO_DATE)
                    injected = true;
            if (!injected) Thread.sleep(100);
        } while (!injected && SystemClock.elapsedRealtime() < until);
        check(injected, "No actual injected target");
        check(
                !instrumentation.getTargetContext().getPackageManager().canPackageQuery(TARGET, MODULE),
                "Initial visibility premise missing");
        check(!registered(), "Already registered before observation");
        Thread.sleep(16000);
        check(!registered(), "External scope automatically registered without refresh");
        check(
                !instrumentation.getTargetContext().getPackageManager().canPackageQuery(TARGET, MODULE),
                "Visibility changed during observation");
        emit("EXTERNAL_NO_REFRESH invisible=true registryEmpty=true observedMs=16000");
        Bundle target = connected();
        Bundle endpoint = probe();
        check(
                endpoint.getInt("pid") == target.getInt("pid") && endpoint.getBoolean("leaseAlive"),
                "Recovered endpoint mismatch");
        emit("EXTERNAL_RECOVERED authenticated=true target=" + target + " endpoint=" + endpoint);
    }

    private void inspectEndpoint() throws Exception {
        Bundle endpoint = probe();
        check(endpoint.getBoolean("bridgeReady"), "Module fixture bridge absent");
        emit("ENDPOINT_INITIAL " + endpoint);
        long until = SystemClock.elapsedRealtime() + 15000;
        Bundle after;
        do {
            after = probe();
            check(after.getInt("pid") == endpoint.getInt("pid"), "Process changed during initialization retry");
            if (after.getBoolean("endpoint") && after.getBoolean("leaseAlive")) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        check(!after.getBoolean("runtimeClosed"), "Endpoint retry closed shared runtime");
        check(after.getInt("runtimeIdentity") == endpoint.getInt("runtimeIdentity"), "Endpoint retry replaced runtime");
        check(
                after.getBoolean("endpoint")
                        && after.getBoolean("leaseAlive")
                        && after.getLong("registrationThreads") == 1,
                "Endpoint retry failed " + after);
        check(after.getLong("endpointListeners") == 1, "Endpoint listener leaked or absent " + after);
        Bundle target = connected();
        emit("ENDPOINT_RECOVERED automatically=true target=" + target + " endpoint=" + after);
    }

    static Bundle run(Instrumentation instrumentation, Bundle arguments) throws Exception {
        var test = new RegistrationLifecycleHarness(instrumentation);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (test.sdk() == null && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
        check(test.sdk() != null, "Real framework unavailable");
        test.drain();
        switch (arguments.getString("action", "bind-failure")) {
            case "lost-confirmation" -> test.lostConfirmation(true);
            case "lost-confirmation-baseline" -> test.lostConfirmation(false);
            case "late-confirmation" -> test.lateConfirmation();
            case "setup-exhausted" -> test.setupExhausted();
            case "bind-failure" -> test.bindFailure();
            case "external-scope" -> test.externalScope();
            case "inspect-endpoint" -> test.inspectEndpoint();
            default -> throw new IllegalArgumentException("Unknown lifecycle action");
        }
        Bundle result = new Bundle();
        result.putString("stream", "REGISTRATION_LIFECYCLE PASS action=" + arguments.getString("action") + "\n");
        return result;
    }
}
