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

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.*;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.os.Process;
import io.github.libxposed.api.XposedModule;
import io.github.xiaotong6666.meowscope.bundle.*;
import io.github.xiaotong6666.meowscope.lookup.*;
import io.github.xiaotong6666.meowscope.protocol.*;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Lives for the injected process. Only the installed module app UID may invoke this Binder. */
final class TargetEndpoint extends IScriptEndpoint.Stub {
    private static final class Request {
        final String fingerprint;
        final Bundle command;
        Bundle reply;
        ActivationRegistry.Activation<ScriptSession> activation;

        Request(String fingerprint, Bundle reply, Bundle command) {
            this.command = command;
            this.fingerprint = fingerprint;
            this.reply = reply;
        }
    }

    private final String instance;
    private final ProcessRuntime runtime;
    private final ScriptTarget target;
    private final XposedModule module;
    private final int controllerUid;
    private final android.content.pm.PackageManager packages;
    private final Set<String> controllerSignatures;
    private final IBinder debugProcessService;
    private final Bundle debugIdentity;
    private final ScriptSessionManager manager;
    private final LogBuffer log;
    private final Map<String, Request> requests = new LinkedHashMap<>();
    private final Map<String, ScriptSession> sessions;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16),
            r -> {
                Thread thread = new Thread(r, "meowscope-control");
                thread.setDaemon(true);
                thread.setContextClassLoader(TargetEndpoint.class.getClassLoader());
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private final ThreadPoolExecutor controls = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16),
            r -> {
                Thread thread = new Thread(r, "meowscope-stop");
                thread.setDaemon(true);
                thread.setContextClassLoader(TargetEndpoint.class.getClassLoader());
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService registration = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "meowscope-registration");
        thread.setDaemon(true);
        thread.setContextClassLoader(TargetEndpoint.class.getClassLoader());
        return thread;
    });
    private volatile IBinder controller;
    private volatile boolean accepting = true;
    private final Object exitGate = new Object();
    private final SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
        if ("epoch".equals(key)) {
            forgetController();
        }
    };

    TargetEndpoint(
            Context context,
            ProcessRuntime runtime,
            XposedModule module,
            IBinder debugProcessService,
            Bundle debugIdentity) {
        this.runtime = runtime;
        this.target = runtime.target;
        instance = runtime.instance;
        log = runtime.log;
        sessions = runtime.sessions;
        this.module = module;
        this.debugProcessService = debugProcessService;
        this.debugIdentity = debugIdentity == null ? null : new Bundle(debugIdentity);
        int moduleUid = module.getModuleApplicationInfo().uid;
        if (debugIdentity == null) {
            // One cached module ApplicationInfo may be shared across installed Android users.
            controllerUid = Process.myUid() / 100000 * 100000 + moduleUid % 100000;
        } else {
            // The framework may cache ApplicationInfo from a different installed user.
            // The broker resolves the controller for this actual target user through PMS.
            int verifiedUid = debugIdentity.getInt("controllerUid", -1);
            if (verifiedUid < 0
                    || verifiedUid / 100000 != Process.myUid() / 100000
                    || verifiedUid % 100000 != moduleUid % 100000)
                throw new SecurityException("Invalid isolated controller user/app identity");
            controllerUid = verifiedUid;
        }
        packages = context.getPackageManager();
        // Framework ApplicationInfo may still name the removed APK after a controller update.
        // The loaded module's signing certificate is captured by the build, independently of that path.
        controllerSignatures = Collections.singleton(ControllerSignature.VALUE);
        manager = runtime.manager;
        prefs = module.getRemotePreferences(GROUP);
    }

    void start(Context context) {
        try {
            prefs.registerOnSharedPreferenceChangeListener(listener);
            registration.scheduleWithFixedDelay(() -> register(context), 0, 2, TimeUnit.SECONDS);
        } catch (RuntimeException | Error failure) {
            dispose();
            throw failure;
        }
    }

    private void register(Context context) {
        if (!accepting) return;
        if (controller != null) {
            try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                confirmController(context);
            } catch (Throwable failure) {
                registrationEvent(context, "lease_confirmation", failure);
            }
            return;
        }
        registrationAttempts++;
        String stage = "identity";
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            if (registrationAttempts == 1) registrationEvent(context, "begin", null);
            if (debugIdentity != null) {
                stage = "isolated_broker";
                Bundle input = new Bundle();
                input.putString("instance", instance);
                input.putBinder("endpoint", asBinder());
                Bundle result = LspDebugProcess.request(debugProcessService, "register", input);
                if (result == null || !result.getBoolean("registered"))
                    throw new IllegalStateException("Isolated registration not acknowledged");
                rememberController(debugProcessService, false);
                registrationEvent(context, "connected_broker", null);
                return;
            }
            Bundle input = identity();
            input.putBinder("endpoint", asBinder());
            Bundle result;
            stage = "provider_acquire";
            // An unstable client cannot make Android kill the target when the controller dies during registration.
            try (ContentProviderClient provider = context.getContentResolver()
                    .acquireUnstableContentProviderClient(Uri.parse("content://" + AUTHORITY))) {
                if (provider == null) throw new IllegalStateException("Controller provider not visible yet");
                stage = "provider_call";
                result = provider.call("register", null, input);
            }
            stage = "lease response=" + (result == null ? "null" : result.getString("code"));
            IBinder lease = result == null ? null : result.getBinder("lease");
            if (lease == null) throw new IllegalStateException("Controller registration returned no lease");
            stage = "lease_link";
            rememberController(lease, result.getInt("registrationLeaseSdk") == 1);
            lastRegistrationFailure = null;
            registrationEvent(context, controller == lease ? "connected" : "lease_gone", null);
        } catch (Exception | LinkageError error) {
            // Registration is retried; no script is deployed merely because a process was injected.
            try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                String failure = stage + " " + error.getClass().getName();
                long now = SystemClock.elapsedRealtime();
                if (!failure.equals(lastRegistrationFailure) || now - lastRegistrationReport >= 30000) {
                    lastRegistrationFailure = failure;
                    lastRegistrationReport = now;
                    registrationEvent(context, stage, error);
                }
            }
        }
    }

    private long registrationAttempts, lastRegistrationReport;
    private String lastRegistrationFailure;

    private void registrationEvent(Context context, String stage, Throwable failure) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            String message = "target_registration stage=" + stage + " attempt=" + registrationAttempts
                    + " sdk=" + Build.VERSION.SDK_INT + " uid=" + Process.myUid() + " pid=" + Process.myPid()
                    + " controllerUid=" + controllerUid + " package=" + target.packageName()
                    + " process=" + target.processName() + " instance=" + instance
                    + " contextPackage=" + context.getPackageName()
                    + " version=" + io.github.xiaotong6666.meowscope.BuildConfig.VERSION_NAME;
            if (debugIdentity == null) {
                try {
                    var app = packages.getApplicationInfo(MODULE, 0);
                    message += " controllerPackageUid=" + app.uid + " controllerEnabled=" + app.enabled;
                } catch (Exception | LinkageError probe) {
                    message += " controllerPackageProbe=" + probe.getClass().getName();
                }
                try {
                    var provider = packages.resolveContentProvider(AUTHORITY, 0);
                    message += provider == null
                            ? " provider=null"
                            : " provider=" + provider.packageName + " providerUid=" + provider.applicationInfo.uid
                                    + " exported=" + provider.exported + " enabled=" + provider.enabled;
                } catch (Exception | LinkageError probe) {
                    message += " providerProbe=" + probe.getClass().getName();
                }
            }
            if (failure == null) android.util.Log.i("meowscope-connect", message);
            else android.util.Log.w("meowscope-connect", message, failure);
        } catch (Throwable ignored) {
            // A failed diagnostic must not cancel the only periodic registration task.
        }
    }

    private IBinder.DeathRecipient controllerDeath;
    private long nextControllerCheck;
    private String controllerCheck;
    private long controllerCheckDeadline;
    private int controllerCheckTimeouts;
    private boolean controllerConfirmation;

    private void confirmController(Context context) {
        IBinder expected;
        String check;
        boolean timedOut = false;
        synchronized (this) {
            if (!accepting || !controllerConfirmation || debugIdentity != null || controller == null) return;
            long now = SystemClock.elapsedRealtime();
            if (controllerCheck != null) {
                if (now < controllerCheckDeadline) return;
                // A missing reply says nothing about admission or Binder death. Retain the lease.
                controllerCheck = null;
                controllerCheckDeadline = 0;
                controllerCheckTimeouts = Math.min(controllerCheckTimeouts + 1, 5);
                nextControllerCheck = now + Math.min(300000L, 30000L << (controllerCheckTimeouts - 1));
                timedOut = true;
            }
            if (!timedOut && now < nextControllerCheck) return;
            expected = controller;
            check = timedOut ? null : (controllerCheck = UUID.randomUUID().toString());
            if (!timedOut) controllerCheckDeadline = now + 10000;
        }
        if (timedOut) {
            registrationEvent(context, "lease_confirmation_timeout", null);
            return;
        }
        try {
            IRegistrationLease.Stub.asInterface(expected)
                    .confirm(check, instance, asBinder(), new IControlReply.Stub() {
                        @Override
                        public void onReply(String callId, Bundle response) {
                            try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                                if (Binder.getCallingUid() != controllerUid || !check.equals(callId)) return;
                                synchronized (TargetEndpoint.this) {
                                    if (!accepting || controller != expected || !check.equals(controllerCheck)) return;
                                    controllerCheck = null;
                                    controllerCheckDeadline = 0;
                                    controllerCheckTimeouts = 0;
                                    nextControllerCheck = SystemClock.elapsedRealtime() + 30000;
                                    if (response != null && response.getBoolean("registered")) return;
                                    forgetController(expected);
                                }
                                registrationEvent(context, "registration_lost", null);
                            }
                        }
                    });
        } catch (RemoteException | RuntimeException failure) {
            synchronized (this) {
                if (controller != expected || !check.equals(controllerCheck)) return;
                forgetController(expected);
            }
            registrationEvent(context, "lease_confirmation", failure);
        }
    }

    private synchronized void forgetController() {
        forgetController(controller);
    }

    private synchronized void forgetController(IBinder expected) {
        if (controller != expected) return;
        IBinder old = controller;
        IBinder.DeathRecipient death = controllerDeath;
        controller = null;
        controllerDeath = null;
        controllerCheck = null;
        controllerCheckDeadline = 0;
        controllerCheckTimeouts = 0;
        nextControllerCheck = 0;
        controllerConfirmation = false;
        if (old != null && death != null)
            try {
                old.unlinkToDeath(death, 0);
            } catch (NoSuchElementException ignored) {
            }
    }

    private synchronized void rememberController(IBinder lease, boolean confirmation) throws RemoteException {
        if (!accepting) return;
        forgetController();
        controller = lease;
        controllerConfirmation = confirmation;
        nextControllerCheck = SystemClock.elapsedRealtime() + 30000;
        controllerDeath = () -> forgetController(lease);
        try {
            lease.linkToDeath(controllerDeath, 0);
        } catch (RemoteException error) {
            forgetController(lease);
            throw error;
        }
        if (!lease.isBinderAlive()) forgetController(lease);
    }

    private static Set<String> signatures(android.content.pm.PackageInfo info) {
        if (info == null || info.signatures == null || info.signatures.length == 0)
            throw new SecurityException("Missing installed module signature");
        Set<String> signatures = new HashSet<>();
        for (android.content.pm.Signature signature : info.signatures) signatures.add(signature.toCharsString());
        return signatures;
    }

    private void authorizeUid() {
        if (Binder.getCallingUid() != controllerUid)
            throw new SecurityException("Only the module app may control scripts");
        if (debugIdentity != null) {
            try {
                Bundle identity = LspDebugProcess.request(debugProcessService, "controller", null);
                ArrayList<String> signatures = identity == null ? null : identity.getStringArrayList("signatures");
                if (identity == null
                        || identity.getInt("controllerUid") != controllerUid
                        || signatures == null
                        || !controllerSignatures.equals(new HashSet<>(signatures)))
                    throw new SecurityException("Installed module identity changed");
                return;
            } catch (RemoteException failure) {
                throw new SecurityException("Cannot verify isolated controller", failure);
            }
        }
        try {
            android.content.pm.PackageInfo installed =
                    packages.getPackageInfo(MODULE, android.content.pm.PackageManager.GET_SIGNATURES);
            if (installed.applicationInfo == null
                    || installed.applicationInfo.uid != controllerUid
                    || !controllerSignatures.equals(signatures(installed)))
                throw new SecurityException("Installed module identity changed");
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            throw new SecurityException("Module is no longer installed");
        }
    }

    private void authorize(String expected) {
        authorizeUid();
        if (!instance.equals(expected)) throw new IllegalArgumentException("Stale/missing target instance");
    }

    private Bundle identity() {
        Bundle b = reply("OK", "");
        b.putString("instance", instance);
        b.putString("package", target.packageName());
        b.putString("process", target.processName());
        b.putInt("pid", Process.myPid());
        b.putInt("uid", Process.myUid());
        b.putInt("sdk", ScriptContext.SDK_VERSION);
        try {
            b.putLong("startTicks", io.github.xiaotong6666.meowscope.trace.KernelProcess.startTicks(Process.myPid()));
        } catch (java.io.IOException error) {
            throw new IllegalStateException("Cannot read own process birth", error);
        }
        if (debugIdentity != null) {
            for (String key : List.of("role", "domain", "creation")) b.putString(key, debugIdentity.getString(key));
            b.putInt("ownerUid", debugIdentity.getInt("ownerUid"));
            b.putLong("startTicks", debugIdentity.getLong("startTicks"));
        }
        return b;
    }

    /** Guard generated Bundle unmarshalling as well as the local handlers below. */
    @Override
    public boolean onTransact(int code, Parcel data, Parcel response, int flags) throws RemoteException {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            return super.onTransact(code, data, response, flags);
        }
    }

    /** Both request and reply are one-way: a cached/frozen peer must never receive a synchronous transaction. */
    @Override
    public void call(String callId, String operation, Bundle input, IControlReply callback) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            String correlation = callId != null && callId.length() == 36 ? callId : "";
            Bundle response;
            try {
                authorizeUid();
                token(callId);
                if (callback == null) throw new IllegalArgumentException("Missing reply channel");
                Bundle arguments = input == null ? new Bundle() : new Bundle(input);
                validateArguments(operation, arguments);
                switch (operation) {
                    case "terminate":
                        terminate(arguments, correlation, callback);
                        return;
                    case "describe":
                        response = describe();
                        break;
                    case "submit":
                        response = submit(arguments);
                        break;
                    case "result":
                        response = result(arguments.getString("instance"), arguments.getString("requestId"));
                        break;
                    case "status":
                        response = status(
                                arguments.getString("instance"),
                                arguments.getString("scriptId"),
                                arguments.getString("sessionId"),
                                arguments.getLong("generation"));
                        break;
                    case "current":
                        authorize(arguments.getString("instance"));
                        String script = arguments.getString("scriptId");
                        ScriptSession current = manager.pending(script);
                        if (current == null) current = manager.current(script);
                        if (current == null) current = runtime.find(script, runtime.highWater(script));
                        response = current == null ? reply("UNKNOWN_SESSION", "") : session(current);
                        if (current == null) response.putLong("generation", runtime.highWater(script));
                        response.putLong("highWater", runtime.highWater(script));
                        break;
                    case "disable":
                        authorize(arguments.getString("instance"));
                        runtime.disableThrough(arguments.getString("scriptId"), arguments.getLong("generation"));
                        response = reply(
                                "STOPPING", "Observed generations revoked; admitted callbacks may still be draining");
                        break;
                    case "logs":
                        response = logs(
                                arguments.getString("instance"),
                                arguments.getLong("cursor"),
                                arguments.getInt("limit", 16));
                        break;
                    case "events":
                        response = events(arguments);
                        break;
                    case "revoke":
                        revoke(arguments.getString("instance"));
                        // This acknowledges closed admission, not completion of admitted user leases.
                        response = reply("OK", "Admission revoked; existing sessions are stopping");
                        response.putString("instance", instance);
                        response.putString("state", "STOPPING");
                        break;
                    default:
                        throw new IllegalArgumentException("Unsupported operation");
                }
            } catch (SecurityException forbidden) {
                response = reply("FORBIDDEN", forbidden.getClass().getName());
            } catch (IllegalArgumentException | NullPointerException malformed) {
                response = reply("BAD_REQUEST", malformed.getClass().getName());
            } catch (Throwable failure) {
                // Never invoke an overridable Throwable diagnostic from this control path.
                response = reply("FAILED", failure.getClass().getName());
            }
            sendReply(callback, correlation, response);
        }
    }

    private static void sendReply(IControlReply callback, String correlation, Bundle response) {
        if (callback == null) return;
        try {
            // A lost one-way receipt cannot revoke an accepted command.
            callback.onReply(correlation, response);
        } catch (Throwable unavailable) {
            // The client must observe the original Binder's death, not rely on the acknowledgement.
        }
    }

    private void terminate(Bundle arguments, String correlation, IControlReply callback) {
        authorize(arguments.getString("instance"));
        synchronized (exitGate) {
            long remaining = arguments.getLong("deadline") - SystemClock.elapsedRealtime();
            Bundle response;
            boolean exit = false;
            if (!accepting) response = reply("REVOKED", "This endpoint has retired");
            else if (Process.myUid() % 100000 < Process.FIRST_APPLICATION_UID
                    || Process.myUid() == controllerUid
                    || MODULE.equals(target.packageName()))
                response = reply("FORBIDDEN", "Only an injected application may end its own process");
            else if (remaining <= 0) response = reply("EXPIRED", "Process exit request expired");
            else if (remaining > PROCESS_EXIT_TIMEOUT_MS)
                response = reply("BAD_REQUEST", "Process exit deadline is too far away");
            else {
                accepting = false;
                exit = true;
                response = reply("TERMINATING", "Self-exit accepted; process death is not yet confirmed");
            }
            response.putString("instance", instance);
            sendReply(callback, correlation, response);
            // No user cleanup, script worker, shell or arbitrary PID participates in forced self-exit.
            // Retirement and exit share this gate: an old endpoint cannot kill a new Java generation.
            if (exit) Process.killProcess(Process.myPid());
        }
    }

    private static void validateArguments(String operation, Bundle arguments) {
        if (operation == null || operation.length() > 16 || arguments.size() > 12)
            throw new IllegalArgumentException("Invalid operation envelope");
        List<String> allowed;
        switch (operation) {
            case "describe":
                allowed = Collections.emptyList();
                break;
            case "submit":
                validate(arguments, SystemClock.elapsedRealtime());
                return;
            case "result":
                allowed = Arrays.asList("instance", "requestId");
                break;
            case "status":
                allowed = Arrays.asList("instance", "scriptId", "sessionId", "generation");
                break;
            case "events":
                allowed =
                        Arrays.asList("instance", "scriptId", "sessionId", "generation", "cursor", "limit", "observer");
                break;
            case "current":
                allowed = Arrays.asList("instance", "scriptId");
                break;
            case "disable":
                allowed = Arrays.asList("instance", "scriptId", "generation");
                break;
            case "logs":
                allowed = Arrays.asList("instance", "cursor", "limit");
                break;
            case "revoke":
                allowed = Collections.singletonList("instance");
                break;
            case "terminate":
                allowed = Arrays.asList("instance", "deadline");
                if (!arguments.keySet().equals(new HashSet<>(allowed)))
                    throw new IllegalArgumentException("Missing process exit fields");
                break;
            default:
                throw new IllegalArgumentException("Unsupported operation");
        }
        for (String key : arguments.keySet()) {
            Object value = arguments.get(key);
            boolean validType;
            if ("generation".equals(key) || "cursor".equals(key) || "deadline".equals(key))
                validType = value instanceof Long;
            else if ("limit".equals(key)) validType = value instanceof Integer;
            else validType = value instanceof String;
            if (!allowed.contains(key) || !validType || value instanceof String && ((String) value).length() > 160)
                throw new IllegalArgumentException("Only bounded operation primitives are accepted");
        }
        if (!"describe".equals(operation)) token(arguments.getString("instance"));
        if ("result".equals(operation)) token(arguments.getString("requestId"));
        if ("status".equals(operation) || "events".equals(operation)) {
            scriptId(arguments.getString("scriptId"));
            token(arguments.getString("sessionId"));
            if (arguments.getLong("generation") < 1) throw new IllegalArgumentException("Invalid generation");
        }
        if ("events".equals(operation) && arguments.containsKey("observer"))
            throw new IllegalArgumentException("The custom Java native observer API was removed");
        if ("current".equals(operation)) scriptId(arguments.getString("scriptId"));
        if ("disable".equals(operation)) {
            scriptId(arguments.getString("scriptId"));
            if (!(arguments.get("generation") instanceof Long) || arguments.getLong("generation") < 0)
                throw new IllegalArgumentException("Invalid disable fence");
        }
        if (("logs".equals(operation) || "events".equals(operation))
                && (arguments.getLong("cursor") < 0
                        || arguments.getInt("limit", 16) < 1
                        || arguments.getInt("limit", 16) > 32))
            throw new IllegalArgumentException("Invalid log cursor/limit");
        if ("events".equals(operation) && arguments.getInt("limit", 16) > 16)
            throw new IllegalArgumentException("Observation pages contain at most 16 events");
    }

    public Bundle describe() {
        try (RuntimeScope.Internal binderScope = RuntimeScope.internal()) {
            authorizeUid();
            Bundle result = identity();
            if (!runtime.finalLoaderMatches)
                result.putString(
                        "message",
                        "FINAL_LOADER_MISMATCH: early sessions retain their default loader; disable early configuration and restart for live deployment");
            result.putInt("startupSdk", 1);
            result.putInt("observationSdk", 1);
            result.putInt("processExitSdk", 1);
            result.putInt("lspNativeApi", io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost.apiVersion());
            return result;
        }
    }

    public Bundle submit(Bundle input) {
        try (RuntimeScope.Internal binderScope = RuntimeScope.internal()) {
            authorizeUid();
            try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
                Bundle command = new Bundle(input);
                validate(command, SystemClock.elapsedRealtime());
                if (!instance.equals(command.getString("instance")))
                    return reply("TARGET_MISMATCH", "Target restarted");
                String id = command.getString("requestId"), fingerprint = fingerprint(command);
                synchronized (requests) {
                    if (!accepting) return reply("REVOKED", "Restart target after granting scope");
                    Request prior = requests.get(id);
                    if (prior != null) {
                        refreshRequest(prior);
                        return prior.fingerprint.equals(fingerprint)
                                ? new Bundle(prior.reply)
                                : reply("REQUEST_CONFLICT", "Request ID reused with different content");
                    }
                    if (requests.size() >= MAX_REQUESTS) {
                        String discard = null;
                        for (var entry : requests.entrySet()) {
                            refreshRequest(entry.getValue());
                            if (!Arrays.asList("QUEUED", "RUNNING")
                                    .contains(entry.getValue().reply.getString("code"))) {
                                discard = entry.getKey();
                                break;
                            }
                        }
                        if (discard == null) return reply("BUSY", "Request history full");
                        requests.remove(discard);
                    }
                    Request request = new Request(fingerprint, reply("QUEUED", ""), command);
                    requests.put(id, request);
                    try {
                        ("STOP".equals(command.getString("action")) ? controls : worker)
                                .execute(() -> execute(command, request));
                    } catch (RejectedExecutionException full) {
                        request.reply = reply("BUSY", "Command queue full");
                    }
                    return new Bundle(request.reply);
                }
            } catch (IllegalArgumentException | NullPointerException error) {
                return reply("BAD_REQUEST", error.getClass().getName());
            }
        }
    }

    private void execute(Bundle command, Request request) {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            synchronized (requests) {
                if (!accepting) {
                    request.reply = reply("REVOKED", "");
                    return;
                }
                if (command.getLong("deadline") < SystemClock.elapsedRealtime()) {
                    request.reply = reply("EXPIRED", "Command expired before execution");
                    return;
                }
                request.reply = reply("RUNNING", "");
            }
            Bundle response = reply("FAILED", "Command worker did not finish normally");
            try {
                if ("DEPLOY".equals(command.getString("action"))) response = deploy(command, request);
                else {
                    ScriptSession session = runtime.stop(
                            command.getString("scriptId"),
                            command.getString("sessionId"),
                            command.getLong("generation"));
                    response = session(session); // STOPPING is observable; never claim resources are already closed.
                }
            } catch (ScriptSessionManager.DeployException failed) {
                remember(failed.session);
                response = session(failed.session);
                response.putString("code", "DEPLOY_FAILED");
            } catch (IllegalStateException stale) {
                response = reply("STALE_SESSION", stale.getClass().getName());
            } catch (Exception | LinkageError error) {
                response = reply("INVALID_BUNDLE", error.getClass().getName());
            } finally {
                try {
                    if (!accepting) manager.close();
                } finally {
                    synchronized (requests) {
                        request.reply = response;
                        refreshRequest(request);
                    }
                }
            }
        }
    }

    private Bundle deploy(Bundle command, Request request) throws Exception {
        if (!runtime.finalLoaderMatches)
            return reply(
                    "LOADER_MISMATCH",
                    "Final ClassLoader differs from the early runtime; disable early configuration and restart");
        var activation = runtime.activate(
                command.getString("scriptId"),
                command.getLong("generation"),
                command.getInt("sdk"),
                command.getString("file"),
                command.getString("sha256"),
                command.getInt("size"),
                ignored -> {});
        synchronized (requests) {
            request.activation = activation;
        }
        return activationReply(request);
    }

    private Bundle activationReply(Request request) {
        var activation = request.activation;
        if (activation == null || !activation.complete()) return reply("RUNNING", "Activation in progress");
        if (activation.value() != null) return session(activation.value());
        ScriptSession failed = runtime.find(request.command.getString("scriptId"), activation.generation);
        if (failed != null) {
            Bundle response = session(failed);
            response.putString("code", "DEPLOY_FAILED");
            return response;
        }
        return reply("INVALID_BUNDLE", activation.failure());
    }

    /** requests is held. Joiners retain the original attempt even after a newer generation replaces its slot. */
    private void refreshRequest(Request request) {
        if ("RUNNING".equals(request.reply.getString("code"))
                && request.activation != null
                && request.activation.complete()) request.reply = activationReply(request);
    }

    private void remember(ScriptSession session) {
        runtime.remember(session);
    }

    private Bundle session(ScriptSession session) {
        ScriptSession.Snapshot snapshot = session.snapshot();
        Bundle b = reply("OK", snapshot.failureType);
        b.putString("instance", instance);
        b.putString("sessionId", session.sessionId());
        b.putString("scriptId", session.scriptId());
        b.putLong("generation", session.generation());
        b.putString("state", snapshot.state.name());
        b.putBoolean("complete", snapshot.complete);
        b.putString("failurePhase", snapshot.failurePhase == null ? "" : snapshot.failurePhase);
        b.putLong("failureCount", snapshot.failureCount);
        b.putInt("retiring", manager.retiringCount(session.scriptId(), session.generation()));
        return b;
    }

    public Bundle result(String expected, String id) {
        try (RuntimeScope.Internal binderScope = RuntimeScope.internal()) {
            authorize(expected);
            token(id);
            synchronized (requests) {
                Request request = requests.get(id);
                if (request == null) return reply("UNKNOWN_REQUEST", "");
                refreshRequest(request);
                if ("RUNNING".equals(request.reply.getString("code"))
                        && "DEPLOY".equals(request.command.getString("action"))) {
                    String script = request.command.getString("scriptId");
                    long generation = request.command.getLong("generation");
                    ScriptSession observed = runtime.find(script, generation);
                    if (observed != null) {
                        Bundle state = session(observed);
                        if (observed.state() == ScriptSession.State.LOADING) state.putString("code", "RUNNING");
                        else
                            state.putString(
                                    "code", "RUNNING"); // execute() owns finalization until its attempt is captured.
                        return state;
                    }
                }
                return new Bundle(request.reply);
            }
        }
    }

    public Bundle status(String expected, String id, String sessionId, long generation) {
        try (RuntimeScope.Internal binderScope = RuntimeScope.internal()) {
            authorize(expected);
            scriptId(id);
            token(sessionId);
            synchronized (sessions) {
                ScriptSession session = sessions.get(sessionId);
                if (session == null) session = manager.pending(id);
                return session == null
                                || !session.sessionId().equals(sessionId)
                                || !session.scriptId().equals(id)
                                || session.generation() != generation
                        ? reply("UNKNOWN_SESSION", "")
                        : session(session);
            }
        }
    }

    public Bundle logs(String expected, long cursor, int limit) {
        try (RuntimeScope.Internal binderScope = RuntimeScope.internal()) {
            authorize(expected);
            synchronized (log) {
                ArrayList<Bundle> lines = new ArrayList<>();
                for (var line : log.after(cursor, limit)) {
                    Bundle b = new Bundle();
                    b.putLong("sequence", line.sequence);
                    b.putString("text", line.text);
                    lines.add(b);
                }
                Bundle result = reply("OK", "");
                result.putParcelableArrayList("lines", lines);
                result.putLong("oldest", log.oldest());
                result.putLong("latest", log.latest());
                result.putBoolean("gap", cursor < log.oldest() - 1);
                return result;
            }
        }
    }

    private Bundle events(Bundle query) throws org.json.JSONException {
        authorize(query.getString("instance"));
        ScriptSession session = runtime.find(query.getString("scriptId"), query.getLong("generation"));
        if (session == null
                || !session.sessionId().equals(query.getString("sessionId"))
                || !session.scriptId().equals(query.getString("scriptId"))
                || session.generation() != query.getLong("generation")) return reply("UNKNOWN_SESSION", "");

        ObservationPage page = session.observationPage(query.getLong("cursor"), query.getInt("limit", 16));
        ArrayList<String> rows = new ArrayList<>();
        for (ObservationEvent event : page.events) rows.add(ObservationJson.encode(instance, session, event));
        Bundle result = reply("OK", "");
        result.putStringArrayList("events", rows);
        result.putLong("oldest", page.oldest);
        result.putLong("latest", page.latest);
        result.putLong("dropped", page.dropped);
        result.putLong("errors", page.errors);
        result.putBoolean("gap", page.gap);
        return result;
    }

    public void revoke(String expected) {
        try (RuntimeScope.Internal binderScope = RuntimeScope.internal()) {
            authorize(expected);
            runtime.revokeController();
            shutdown();
        }
    }

    private void shutdown() {
        dispose();
        runtime.close();
    }

    /** Releases only this endpoint; a failed candidate must not close the shared script runtime. */
    void dispose() {
        synchronized (exitGate) {
            accepting = false;
        }
        worker.shutdownNow();
        controls.shutdownNow();
        synchronized (requests) {
            for (Request request : requests.values())
                if ("QUEUED".equals(request.reply.getString("code"))) request.reply = reply("REVOKED", "");
        }
        registration.shutdownNow();
        forgetController();
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(listener);
        } catch (RuntimeException failure) {
            android.util.Log.w("meowscope-connect", "Endpoint listener cleanup failed", failure);
        }
    }

    boolean retireForReload(Context context, long timeoutMillis) throws Exception {
        shutdown();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for (ExecutorService executor : List.of(worker, controls, registration))
            if (!executor.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                return false;
        Bundle input = new Bundle();
        input.putString("instance", instance);
        input.putBinder("endpoint", asBinder());
        try (ContentProviderClient provider = context.getContentResolver()
                .acquireUnstableContentProviderClient(Uri.parse("content://" + AUTHORITY))) {
            if (provider == null) throw new IllegalStateException("Controller unavailable during endpoint release");
            Bundle response = provider.call("unregister", null, input);
            if (response == null || !List.of("OK", "NOT_FOUND").contains(response.getString("code")))
                throw new IllegalStateException("Endpoint release was not acknowledged");
        }
        return true;
    }
}
