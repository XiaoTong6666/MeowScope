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

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.GROUP;
import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.MODULE;

import android.app.Instrumentation;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.libxposed.service.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

/** Exercises connection replacement through the real SDK listener, without stopping the LSP daemon. */
final class ScopeHandoffHarness {
    private static final String PACKAGE = "io.github.xiaotong6666.meowscope.secondary";
    private int checks;

    private static final class Framework {
        final XposedService service;
        final List<IXposedScopeCallback> callbacks = new ArrayList<>();
        volatile Runnable versionRead;
        volatile Runnable scopeRead;
        volatile RuntimeException scopeFailure;
        volatile List<String> scope = Collections.emptyList();

        Framework() throws Exception {
            Binder binder = new Binder();
            IXposedService endpoint = (IXposedService) Proxy.newProxyInstance(
                    IXposedService.class.getClassLoader(),
                    new Class<?>[] {IXposedService.class},
                    (proxy, method, arguments) -> {
                        switch (method.getName()) {
                            case "asBinder":
                                return binder;
                            case "getApiVersion":
                                Runnable action = versionRead;
                                versionRead = null;
                                if (action != null) action.run();
                                return 102;
                            case "getScope":
                                if (scopeFailure != null) throw scopeFailure;
                                List<String> snapshot = scope;
                                Runnable read = scopeRead;
                                scopeRead = null;
                                if (read != null) read.run();
                                return snapshot;
                            case "getRunningTargets":
                                return Collections.emptyList();
                            case "requestRemotePreferences":
                                return new Bundle();
                            case "requestScope":
                                callbacks.add((IXposedScopeCallback) arguments[1]);
                                return null;
                            case "getFrameworkName":
                                return "DEPLOYMENT handoff fixture";
                            case "getFrameworkVersion":
                                return "1";
                            case "getFrameworkVersionCode":
                            case "getFrameworkProperties":
                                return 0L;
                            case "listRemoteFiles":
                                return new String[0];
                            case "deleteRemoteFile":
                                return false;
                            case "toString":
                                return "DEPLOYMENT handoff fixture";
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == arguments[0];
                            default:
                                return null;
                        }
                    });
            Constructor<XposedService> constructor = XposedService.class.getDeclaredConstructor(IXposedService.class);
            constructor.setAccessible(true);
            service = constructor.newInstance(endpoint);
        }

        void release() throws Exception {
            for (IXposedScopeCallback callback : callbacks) callback.onScopeRequestFailed("Test complete");
        }
    }

    private static Object field(Class<?> owner, Object object, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private void code(Bundle reply, String expected) {
        check(expected.equals(reply.getString("code")), "Expected " + expected + ", got " + reply);
    }

    private void drain(ControlState state) throws Exception {
        ExecutorService events = (ExecutorService) field(ControlState.class, state, "events");
        events.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private XposedService framework(ControlState state) throws Exception {
        XposedService original;
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            original = (XposedService) field(ControlState.class, state, "service");
            if (original != null) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        check(original != null, "Original framework connection unavailable");
        drain(state);
        return original;
    }

    private Bundle run(Instrumentation instrumentation) throws Exception {
        ControlState state = ControlState.get(instrumentation.getTargetContext());
        XposedService original = framework(state);
        XposedServiceHelper.OnServiceListener listener =
                (XposedServiceHelper.OnServiceListener) field(XposedServiceHelper.class, null, "mListener");
        Framework first = new Framework(), second = new Framework(), third = new Framework();
        try {
            first.scopeFailure = new IllegalStateException("Injected scope read failure");
            listener.onServiceBind(first.service);
            drain(state);
            check(
                    state.connectionDiagnostics().stream()
                            .anyMatch(line -> line.contains("pulse_failed stage=visibility")
                                    && line.contains("Injected scope read failure")),
                    "Connection initialization failure was lost");
            first.scopeFailure = null;
            listener.onServiceBind(first.service);
            drain(state);
            check(
                    state.connectionDiagnostics()
                            .get(state.connectionDiagnostics().size() - 1)
                            .contains("framework_duplicate_bind"),
                    "Repeated Binder was not idempotent");
            state.pulse();
            List<String> recovery = state.connectionDiagnostics();
            check(
                    recovery.get(recovery.size() - 1).contains("pulse_complete"),
                    "Connection recovery did not finish discovery");
            check(
                    state.info().getStringArrayList("connectionDiagnostics") != null,
                    "Framework status omitted connection diagnostics");
            first.scopeFailure = new IllegalStateException("Injected discovery failure");
            code(state.inventory(), "OK");
            check(
                    state.connectionDiagnostics().stream()
                            .anyMatch(line -> line.contains("visibility_refresh_failed")
                                    && line.contains("Injected discovery failure")),
                    "Discovery failure was lost");
            first.scopeFailure = null;
            String epoch = first.service.getRemotePreferences(GROUP).getString("epoch", null);
            first.scope = Collections.singletonList(MODULE);
            code(state.inventory(), "OK");
            check(
                    state.connectionDiagnostics().stream()
                            .anyMatch(line -> line.contains("visibility_grant_returned package=" + MODULE + " ")),
                    "External scope change did not refresh visibility");
            check(
                    epoch != null
                            && epoch.equals(
                                    first.service.getRemotePreferences(GROUP).getString("epoch", null)),
                    "Discovery changed the connected target epoch");
            first.scopeRead = () -> first.scope = Collections.emptyList();
            code(state.inventory(), "OK");
            check(
                    state.connectionDiagnostics().stream()
                            .anyMatch(line -> line.contains("visibility_skipped package=" + MODULE)
                                    && line.contains("reason=not_in_scope")),
                    "Discovery granted visibility after scope removal");
            try {
                state.register(null, android.os.Process.myUid(), android.os.Process.myPid());
                throw new AssertionError("Malformed registration was accepted");
            } catch (SecurityException expected) {
                check("Invalid registration".equals(expected.getMessage()), "Registration rejection changed");
            }
            check(
                    state.connectionDiagnostics().stream()
                            .anyMatch(line ->
                                    line.contains("register_failed uid=") && line.contains("Invalid registration")),
                    "Registration rejection was lost");
            Bundle old = state.requestScope(PACKAGE);
            code(old, "PENDING");
            check(first.callbacks.size() == 1, "Original request not sent exactly once");

            // Replacement can arrive before the old death callback; the SDK explicitly permits repeated binds.
            listener.onServiceBind(second.service);
            drain(state);
            code(state.scopeResult(old.getString("requestId")), "UNKNOWN");
            Bundle current = state.requestScope(PACKAGE);
            code(current, "PENDING");
            listener.onServiceDied(first.service);
            code(state.scopeResult(current.getString("requestId")), "PENDING");
            first.callbacks.get(0).onScopeRequestApproved(Collections.emptyList());
            code(state.scopeResult(old.getString("requestId")), "UNKNOWN");
            code(state.scopeResult(current.getString("requestId")), "PENDING");
            second.callbacks.get(0).onScopeRequestFailed("User denied");
            code(state.scopeResult(current.getString("requestId")), "DENIED");

            // Replace during the API check, before request publication; never enqueue onto the old connection.
            second.versionRead = () -> listener.onServiceBind(third.service);
            Bundle racing = state.requestScope(PACKAGE);
            code(racing, "UNKNOWN");
            check(!racing.containsKey("requestId"), "Unsubmitted request advertised as pending");
            check(second.callbacks.size() == 1, "Request submitted after its connection was replaced");
            drain(state);
            code(state.scopeResult(current.getString("requestId")), "DENIED");

            Bundle dying = state.requestScope(PACKAGE);
            code(dying, "PENDING");
            listener.onServiceDied(third.service);
            code(state.scopeResult(dying.getString("requestId")), "UNKNOWN");
            check(
                    state.connectionDiagnostics().stream().anyMatch(line -> line.contains("framework_disconnected")),
                    "Disconnected framework diagnostics unavailable");
            listener.onServiceBind(first.service);
            drain(state);
            Bundle recovered = state.requestScope(PACKAGE);
            code(recovered, "PENDING");
            listener.onServiceDied(third.service);
            code(state.scopeResult(recovered.getString("requestId")), "PENDING");
            check(first.callbacks.size() == 2, "Recovered connection did not accept a new request");
            first.callbacks.get(1).onScopeRequestFailed("User denied");
            code(state.scopeResult(recovered.getString("requestId")), "DENIED");
            Bundle result = new Bundle();
            result.putString("stream", "DEPLOYMENT SCOPE_HANDOFF PASS checks=" + checks + "\n");
            return result;
        } finally {
            listener.onServiceBind(original);
            drain(state);
            first.release();
            second.release();
            third.release();
        }
    }

    static Bundle execute(Instrumentation instrumentation) throws Exception {
        return new ScopeHandoffHarness().run(instrumentation);
    }

    static Bundle registrationRecovery(Instrumentation instrumentation) throws Exception {
        return new ScopeHandoffHarness().recoverRegistration(instrumentation);
    }

    private Bundle recoverRegistration(Instrumentation instrumentation) throws Exception {
        String pkg = MODULE + ".testtarget";
        ControlState state = ControlState.get(instrumentation.getTargetContext());
        XposedService sdk = framework(state);
        check(!sdk.getScope().contains(pkg), "Fresh target must start outside scope");
        String epoch = sdk.getRemotePreferences(GROUP).getString("epoch", null);
        Bundle ready = new Bundle();
        ready.putString("stream", "DEPLOYMENT REGISTRATION_WAITING\n");
        instrumentation.sendStatus(0, ready);

        HookedTarget running = null;
        long until = SystemClock.elapsedRealtime() + 30000;
        do {
            for (HookedTarget target : sdk.getRunningTargets())
                if (pkg.equals(target.getProcessName()) && target.getState() == HookedTarget.State.UP_TO_DATE)
                    running = target;
            if (running != null) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        check(running != null, "Fresh target was not injected after external scope approval");
        boolean blocked = android.os.Build.VERSION.SDK_INT >= 33
                && !instrumentation.getTargetContext().getPackageManager().canPackageQuery(pkg, MODULE);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            check(
                    blocked,
                    "Fresh target already sees the controller; discovery regression precondition was not achieved");
        Bundle registered = null;
        until = SystemClock.elapsedRealtime() + 10000;
        do {
            ArrayList<Bundle> targets = state.inventory().getParcelableArrayList("targets");
            for (Bundle target : targets) if (pkg.equals(target.getString("package"))) registered = target;
            if (registered != null) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        check(registered != null, "Discovery did not recover target registration");
        check(registered.getInt("pid") == running.getPid(), "Discovery restarted the target process");
        check(field(ControlState.class, state, "service") == sdk, "Discovery replaced the framework connection");
        check(
                epoch != null && epoch.equals(sdk.getRemotePreferences(GROUP).getString("epoch", null)),
                "Discovery reset existing registration leases");
        Bundle description;
        do {
            description = state.route("describe", registered);
        } while ("WAITING_FOR_TARGET".equals(description.getString("code")) && SystemClock.elapsedRealtime() < until);
        code(description, "OK");
        check(
                registered.getString("instance").equals(description.getString("instance")),
                "Authenticated target description changed instance");
        Bundle result = new Bundle();
        result.putString(
                "stream",
                "DEPLOYMENT REGISTRATION_RECOVERY PASS checks=" + checks + " targetPid=" + running.getPid()
                        + " visibilityBlocked=" + blocked + "\n");
        return result;
    }
}
