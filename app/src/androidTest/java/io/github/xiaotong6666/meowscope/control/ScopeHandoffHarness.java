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

    private Bundle run(Instrumentation instrumentation) throws Exception {
        ControlState state = ControlState.get(instrumentation.getTargetContext());
        XposedService original;
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            original = (XposedService) field(ControlState.class, state, "service");
            if (original != null) break;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        check(original != null, "Original framework connection unavailable");
        XposedServiceHelper.OnServiceListener listener =
                (XposedServiceHelper.OnServiceListener) field(XposedServiceHelper.class, null, "mListener");
        Framework first = new Framework(), second = new Framework(), third = new Framework();
        try {
            listener.onServiceBind(first.service);
            drain(state);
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
}
