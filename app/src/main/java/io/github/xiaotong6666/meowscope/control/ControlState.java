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

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.*;
import android.os.Process;
import io.github.libxposed.service.*;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.bundle.ArtifactVerifier;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.protocol.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** App-private registry. Target traffic is one-way so Android's cached-app freezer cannot kill its host. */
public final class ControlState {
    private static final int MAX_REPLY_FIELDS = 24;
    private static ControlState singleton;

    public static synchronized ControlState get(Context context) {
        if (singleton == null) singleton = new ControlState(context.getApplicationContext());
        return singleton;
    }

    private static final class Target {
        final Bundle identity;
        final IScriptEndpoint endpoint;
        final IBinder.DeathRecipient death;
        long readEpoch;

        Target(Bundle identity, IScriptEndpoint endpoint, IBinder.DeathRecipient death) {
            this.identity = identity;
            this.endpoint = endpoint;
            this.death = death;
        }
    }

    private static final class RevokeBatch {
        final String pkg;
        final Map<String, Target> pending = new LinkedHashMap<>();
        final Set<String> attempted = new HashSet<>();
        boolean complete;

        RevokeBatch(String pkg) {
            this.pkg = pkg;
        }
    }

    private static final class Dispatch {
        final Target target;
        final String operation;
        final ReplyMailbox.Ticket<Bundle> ticket;
        final RevokeBatch revocation;
        final long readEpoch;

        Dispatch(Target target, String operation, ReplyMailbox.Ticket<Bundle> ticket, RevokeBatch revocation) {
            this.target = target;
            this.operation = operation;
            this.ticket = ticket;
            this.revocation = revocation;
            this.readEpoch = target.readEpoch;
        }
    }

    private static final class StartupStop {
        final Target target;
        final String scriptId, requestId;
        long through = -1;

        StartupStop(Target target, String scriptId, String requestId) {
            this.target = target;
            this.scriptId = scriptId;
            this.requestId = requestId;
        }
    }

    private static final class ProcessExit {
        final Target target;
        final long deadline = SystemClock.elapsedRealtime() + PROCESS_EXIT_TIMEOUT_MS;
        final CountDownLatch death = new CountDownLatch(1);
        final IBinder.DeathRecipient observer = death::countDown;
        volatile Dispatch dispatch;
        volatile Bundle failure;

        ProcessExit(Target target) throws RemoteException {
            this.target = target;
            target.endpoint.asBinder().linkToDeath(observer, 0);
        }

        boolean exited() {
            return death.getCount() == 0 || !target.endpoint.asBinder().isBinderAlive();
        }

        void releaseObserver() {
            try {
                target.endpoint.asBinder().unlinkToDeath(observer, 0);
            } catch (NoSuchElementException ignored) {
            }
        }
    }

    private final Context context;
    private final Semaphore packageOperations = new Semaphore(1);
    private RootTraceSession rootTrace;
    private final IBinder lease = new IRegistrationLease.Stub() {
        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            try (io.github.xiaotong6666.meowscope.runtime.RuntimeScope.Internal ignored =
                    io.github.xiaotong6666.meowscope.runtime.RuntimeScope.internal()) {
                return super.onTransact(code, data, reply, flags);
            }
        }

        @Override
        public void confirm(String callId, String instance, IBinder endpoint, IControlReply callback)
                throws RemoteException {
            if (callId == null || callId.length() != 36 || instance == null || callback == null) return;
            boolean registered;
            synchronized (targets) {
                Target target = targets.get(instance);
                // Confirmation grants no authority: only the exact published endpoint can confirm its record.
                registered = target != null
                        && target.identity.getInt("uid") == Binder.getCallingUid()
                        && (Binder.getCallingPid() == 0 || target.identity.getInt("pid") == Binder.getCallingPid())
                        && target.endpoint.asBinder().equals(endpoint);
            }
            Bundle response = new Bundle();
            response.putBoolean("registered", registered);
            callback.onReply(callId, response);
        }
    };
    private final Map<String, Target> targets = new LinkedHashMap<>();
    private final Map<String, Bundle> scopes = new LinkedHashMap<>();
    private final Map<String, RevokeBatch> revocations = new LinkedHashMap<>();
    private final Map<String, Dispatch> inFlight = new LinkedHashMap<>();
    private final Map<String, StartupStop> startupStops = new LinkedHashMap<>();
    private final Map<String, ProcessExit> processExits = new LinkedHashMap<>();
    private final StartupStopStore startupStopStore;
    private volatile String startupStopFailure;
    private final ScheduledExecutorService startupStopWorker = Executors.newSingleThreadScheduledExecutor();
    private boolean startupStopQueued;
    private final ReplyMailbox<Bundle> mailbox = new ReplyMailbox<>();
    private volatile XposedService service;
    private volatile boolean startupUnconfirmed;
    private long scopeRevision;
    private final Object visibility = new Object();
    private final ArrayDeque<String> connectionLog = new ArrayDeque<>();
    private final Map<String, String> visibilityStates = new HashMap<>();
    private List<String> visibilityScope;
    private long visibilityRefreshes, lastVisibilityReport;
    private final ExecutorService events = Executors.newSingleThreadExecutor();
    private static final Uri REGISTRATION_URI = Uri.parse("content://" + AUTHORITY + "/registration");

    private ControlState(Context context) {
        this.context = context;
        connectionEvent(
                "controller_started sdk=" + Build.VERSION.SDK_INT + " uid=" + Process.myUid()
                        + " pid=" + Process.myPid() + " version="
                        + io.github.xiaotong6666.meowscope.BuildConfig.VERSION_NAME
                        + " apk=" + context.getApplicationInfo().sourceDir,
                null);
        StartupStopStore restored = null;
        try {
            restored = new StartupStopStore(context);
        } catch (IOException failure) {
            startupStopFailure = "Pending stop recovery unavailable: " + failure.getMessage();
        }
        startupStopStore = restored;
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            public void onServiceBind(XposedService bound) {
                synchronized (targets) {
                    if (service != null
                            && LspProcessTransport.binder(service).equals(LspProcessTransport.binder(bound))) {
                        connectionEvent("framework_duplicate_bind", null);
                        return;
                    }
                    clearTargets();
                    service = bound;
                    startupUnconfirmed = false;
                    scopeRevision++;
                    invalidatePendingScopes();
                }
                connectionEvent("framework_bound connection=" + System.identityHashCode(bound), null);
                events.execute(() -> {
                    try {
                        pulse();
                        pruneDeadStartupStops();
                        pumpRevocations();
                    } catch (RuntimeException failure) {
                        connectionEvent(
                                "framework_initialization_failed connection=" + System.identityHashCode(bound),
                                failure);
                    }
                });
            }

            public void onServiceDied(XposedService dead) {
                synchronized (targets) {
                    if (service != dead) return;
                    service = null;
                    scopeRevision++;
                    clearTargets();
                    invalidatePendingScopes();
                }
                connectionEvent("framework_disconnected connection=" + System.identityHashCode(dead), null);
            }
        });
    }

    /** Called with targets held, so a request cannot be published between connection replacement and invalidation. */
    private void invalidatePendingScopes() {
        synchronized (scopes) {
            for (var entry : scopes.entrySet())
                if ("PENDING".equals(entry.getValue().getString("code"))) {
                    Bundle unknown = reply("UNKNOWN", "Framework connection changed; authorization outcome is unknown");
                    unknown.putString("package", entry.getValue().getString("package"));
                    entry.setValue(unknown);
                }
        }
    }

    private XposedService framework() {
        XposedService current = service;
        if (current == null || current.getApiVersion() < 102)
            throw new IllegalStateException("LSP service API 102 unavailable");
        return current;
    }
    /** targets is held. Outstanding one-way messages retain their observer until reply/death, even across SDK loss. */
    private void clearTargets() {
        List<Target> previous = new ArrayList<>(targets.values());
        targets.clear();
        mailbox.clear();
        for (Target target : previous) maybeUnlink(target);
    }

    private void maybeUnlink(Target target) {
        if (targets.get(target.identity.getString("instance")) == target) return;
        for (RevokeBatch batch : revocations.values()) if (batch.pending.containsValue(target)) return;
        for (Dispatch dispatch : inFlight.values()) if (dispatch.target == target) return;
        for (StartupStop stop : startupStops.values()) if (stop.target == target) return;
        try {
            target.endpoint.asBinder().unlinkToDeath(target.death, 0);
        } catch (NoSuchElementException ignored) {
        }
    }

    private void targetDied(String instance, IBinder binder) {
        List<RevokeBatch> finish = new ArrayList<>();
        synchronized (targets) {
            Target current = targets.get(instance);
            if (current != null && current.endpoint.asBinder().equals(binder)) {
                forgetDurableStops(current.identity);
                targets.remove(instance);
            }
            Iterator<Dispatch> dispatches = inFlight.values().iterator();
            while (dispatches.hasNext()) {
                Dispatch dispatch = dispatches.next();
                if (dispatch.target.identity.getString("instance").equals(instance)
                        && dispatch.target.endpoint.asBinder().equals(binder)) dispatches.remove();
            }
            mailbox.invalidatePrefix(instance + "|");
            for (var entry : startupStops.entrySet()) {
                StartupStop stop = entry.getValue();
                if (stop.target.identity.getString("instance").equals(instance)
                        && stop.target.endpoint.asBinder().equals(binder)) {
                    try {
                        if (startupStopStore != null) startupStopStore.remove(entry.getKey());
                    } catch (IOException failure) {
                        startupStopFailure = "Cannot persist target death: " + failure.getMessage();
                    }
                }
            }
            startupStops
                    .values()
                    .removeIf(stop -> stop.target.identity.getString("instance").equals(instance)
                            && stop.target.endpoint.asBinder().equals(binder));
            for (RevokeBatch batch : revocations.values()) {
                Target pending = batch.pending.get(instance);
                if (pending != null && pending.endpoint.asBinder().equals(binder)) {
                    forgetDurableStops(pending.identity);
                    batch.pending.remove(instance);
                    finish.add(batch);
                }
            }
            targets.notifyAll();
        }
        events.execute(() -> {
            for (RevokeBatch batch : finish) finishRevocation(batch);
            pumpRevocations();
        });
    }

    private boolean grantVisibility(String pkg) {
        String before = visibilityDetails(pkg);
        boolean report = visibilityChanged(pkg, before);
        if (report) connectionEvent("visibility_begin package=" + pkg + " " + before, null);
        try {
            synchronized (visibility) {
                if (!framework().getScope().contains(pkg)) {
                    connectionEvent("visibility_skipped package=" + pkg + " reason=not_in_scope", null);
                    return false;
                }
                context.grantUriPermission(pkg, REGISTRATION_URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            // This is a diagnostic snapshot. Concurrent revocation still governs registration admission.
            String after = visibilityDetails(pkg);
            if (visibilityChanged(pkg, after) || report)
                connectionEvent("visibility_grant_returned package=" + pkg + " " + after, null);
            return true;
        } catch (RuntimeException failure) {
            connectionEvent("visibility_failed package=" + pkg, failure);
            throw failure;
        }
    }

    private boolean visibilityChanged(String pkg, String details) {
        synchronized (connectionLog) {
            return !details.equals(visibilityStates.put(pkg, details));
        }
    }

    private String visibilityDetails(String pkg) {
        try {
            var packages = context.getPackageManager();
            var app = packages.getApplicationInfo(pkg, 0);
            String query = Build.VERSION.SDK_INT >= 33
                    ? Boolean.toString(packages.canPackageQuery(pkg, MODULE))
                    : "unavailable_before_api33";
            return "targetUid=" + app.uid + " targetSdk=" + app.targetSdkVersion + " canQueryController=" + query;
        } catch (Exception | LinkageError failure) {
            return "visibilityProbe=" + failure.getClass().getName();
        }
    }

    private void connectionEvent(String message, Throwable failure) {
        String line = SystemClock.elapsedRealtime() + " " + message;
        if (failure != null) line += " error=" + failure;
        line = line.replace('\n', ' ').replace('\r', ' ');
        if (line.length() > 1024) line = line.substring(0, 1024);
        synchronized (connectionLog) {
            if (connectionLog.size() == 64) connectionLog.removeFirst();
            connectionLog.addLast(line);
        }
        if (failure == null) android.util.Log.i("meowscope-connect", line);
        else android.util.Log.w("meowscope-connect", line, failure);
    }

    public ArrayList<String> connectionDiagnostics() {
        synchronized (connectionLog) {
            return new ArrayList<>(connectionLog);
        }
    }

    private void refreshVisibility() {
        long start = SystemClock.elapsedRealtime();
        List<String> scope = framework().getScope();
        boolean report;
        long refresh;
        synchronized (connectionLog) {
            refresh = ++visibilityRefreshes;
            report = !scope.equals(visibilityScope) || start - lastVisibilityReport >= 30000;
            if (report) {
                visibilityScope = new ArrayList<>(scope);
                lastVisibilityReport = start;
                visibilityStates.keySet().retainAll(scope);
            }
        }
        if (report) connectionEvent("visibility_scope count=" + scope.size() + " packages=" + scope, null);
        for (String pkg : scope) {
            try {
                grantVisibility(pkg);
            } catch (IllegalArgumentException uninstalled) {
                android.util.Log.i("meowscope-control", "Scope package disappeared before visibility grant: " + pkg);
            }
        }
        if (report)
            connectionEvent(
                    "visibility_refreshed count=" + scope.size() + " refresh=" + refresh + " durationMs="
                            + (SystemClock.elapsedRealtime() - start),
                    null);
    }

    public void pulse() {
        String stage = "visibility";
        try {
            connectionEvent("pulse_begin", null);
            refreshVisibility();
            stage = "preferences";
            if (!framework()
                    .getRemotePreferences(GROUP)
                    .edit()
                    .putString("epoch", UUID.randomUUID().toString())
                    .commit()) throw new IllegalStateException("Config notification commit failed");
            connectionEvent("pulse_complete", null);
        } catch (RuntimeException failure) {
            connectionEvent("pulse_failed stage=" + stage, failure);
            throw failure;
        }
    }

    public Bundle register(Bundle input, int callerUid, int callerPid) throws Exception {
        connectionEvent("register_received uid=" + callerUid + " pid=" + callerPid, null);
        try {
            Bundle result = registerTarget(input, callerUid, callerPid);
            connectionEvent(
                    "register_accepted uid=" + callerUid + " pid=" + callerPid + " package="
                            + input.getString("package") + " instance=" + input.getString("instance"),
                    null);
            return result;
        } catch (Exception | LinkageError failure) {
            connectionEvent("register_failed uid=" + callerUid + " pid=" + callerPid, failure);
            throw failure;
        }
    }

    private Bundle registerTarget(Bundle input, int callerUid, int callerPid) throws Exception {
        if (input == null || input.size() > 11) throw new SecurityException("Invalid registration");
        if (input.containsKey("startTicks")
                && (!(input.get("startTicks") instanceof Long) || input.getLong("startTicks") <= 0))
            throw new SecurityException("Invalid process birth");
        final long revision;
        synchronized (targets) {
            revision = scopeRevision;
        }
        XposedService sdk = framework();
        String pkg = input.getString("package"),
                process = input.getString("process"),
                instance = input.getString("instance");
        token(instance);
        if (pkg == null
                || pkg.length() > 255
                || process == null
                || process.length() > 255
                || input.getInt("uid") != callerUid
                || input.getInt("pid") != callerPid
                || input.getInt("sdk") != 1) throw new SecurityException("Target identity mismatch");
        String[] packages = context.getPackageManager().getPackagesForUid(callerUid);
        if (packages == null
                || !Arrays.asList(packages).contains(pkg)
                || !sdk.getScope().contains(pkg)) throw new SecurityException("Caller is not an authorized target");
        boolean injected = false;
        String reportedState = "not_reported";
        for (HookedTarget target : sdk.getRunningTargets())
            if (target.getUid() == callerUid
                    && target.getPid() == callerPid
                    && target.getProcessName().equals(process)) {
                reportedState = target.getState().name();
                if (target.getState() == HookedTarget.State.UP_TO_DATE) injected = true;
            }
        if (!injected) {
            connectionEvent(
                    "register_injection_rejected uid=" + callerUid + " pid=" + callerPid + " process=" + process
                            + " instance=" + instance + " state=" + reportedState,
                    null);
            throw new SecurityException("Caller is not a current injected process");
        }
        IBinder binder = input.getBinder("endpoint");
        if (binder == null) throw new SecurityException("Missing endpoint");
        Bundle identity = reply("OK", "");
        identity.putString("package", pkg);
        identity.putString("process", process);
        identity.putString("instance", instance);
        identity.putInt("pid", callerPid);
        identity.putInt("uid", callerUid);
        identity.putInt("sdk", 1);
        // Reported by the authenticated endpoint; the root collector independently verifies /proc.
        if (input.getLong("startTicks") > 0) identity.putLong("startTicks", input.getLong("startTicks"));
        return publishTarget(sdk, revision, identity, binder);
    }

    /** A target may release only its exact endpoint; this cannot grant scope or register a successor. */
    public Bundle unregister(Bundle input, int callerUid, int callerPid) {
        if (input == null || input.size() != 2) throw new SecurityException("Invalid endpoint release");
        String instance = input.getString("instance");
        token(instance);
        IBinder binder = input.getBinder("endpoint");
        if (binder == null) throw new SecurityException("Missing endpoint");
        Target target;
        synchronized (targets) {
            target = targets.get(instance);
            if (target == null) return reply("NOT_FOUND", "Endpoint is no longer registered");
            if (target.identity.getInt("uid") != callerUid
                    || target.identity.getInt("pid") != callerPid
                    || !target.endpoint.asBinder().equals(binder))
                throw new SecurityException("Endpoint release identity mismatch");
        }
        targetDied(instance, binder);
        synchronized (targets) {
            maybeUnlink(target);
        }
        return reply("OK", "Endpoint released");
    }

    private Bundle publishTarget(XposedService sdk, long revision, Bundle identity, IBinder binder)
            throws RemoteException {
        String pkg = identity.getString("package"), instance = identity.getString("instance");
        IScriptEndpoint endpoint = IScriptEndpoint.Stub.asInterface(binder);
        synchronized (visibility) {
            // Coordinate final publication with grant withdrawal, not only the earlier authorization snapshot.
            if (!sdk.getScope().contains(pkg))
                throw new SecurityException("Scope changed before registration publication");
            synchronized (targets) {
                if (revision != scopeRevision || service != sdk)
                    throw new SecurityException("Authorization changed during registration");
                Target previous = targets.get(instance);
                if (previous != null) {
                    if (!previous.endpoint.asBinder().equals(binder))
                        throw new SecurityException("Instance already registered");
                } else {
                    int retained = targets.size();
                    for (RevokeBatch batch : revocations.values()) retained += batch.pending.size();
                    if (retained >= MAX_TARGETS) throw new IllegalStateException("Target registry full");
                    IBinder.DeathRecipient death = () -> targetDied(instance, binder);
                    binder.linkToDeath(death, 0);
                    if (!binder.isBinderAlive()) {
                        binder.unlinkToDeath(death, 0);
                        throw new DeadObjectException();
                    }
                    Target added = new Target(identity, endpoint, death);
                    targets.put(instance, added);
                    restoreStartupStops(added);
                }
            }
        }
        Bundle response = reply("OK", "");
        response.putBinder("lease", lease);
        response.putInt("registrationLeaseSdk", 1);
        return response;
    }

    public Bundle inventory() {
        framework();
        // Scope can also change in the framework manager while this controller remains bound.
        // Discovery repairs visibility without changing the epoch of already connected targets.
        try {
            refreshVisibility();
        } catch (RuntimeException failure) {
            connectionEvent("visibility_refresh_failed", failure);
        }
        refreshDebugTargets();
        ArrayList<Bundle> registered = new ArrayList<>();
        synchronized (targets) {
            for (Target target : targets.values()) registered.add(new Bundle(target.identity));
        }
        ArrayList<Bundle> running = new ArrayList<>();
        for (HookedTarget target : framework().getRunningTargets()) {
            if (running.size() >= MAX_TARGETS) break;
            Bundle b = new Bundle();
            b.putInt("pid", target.getPid());
            b.putInt("uid", target.getUid());
            b.putString("process", target.getProcessName());
            b.putString("state", target.getState().name());
            running.add(b);
        }
        Bundle result = reply("OK", "");
        result.putParcelableArrayList("targets", registered);
        result.putParcelableArrayList("running", running);
        return result;
    }

    public synchronized Bundle startRootTrace(Bundle options) throws Exception {
        if (Build.VERSION.SDK_INT < 30) return reply("UNSUPPORTED", context.getString(R.string.trace_version));
        String pkg = options.getString("package");
        if (pkg == null || !framework().getScope().contains(pkg)) throw new SecurityException("Target scope required");
        if (rootTrace != null && !rootTrace.finished())
            throw new IllegalStateException("A root collector is already active");
        RootTraceLease.recover(context);
        String defaults = Build.SUPPORTED_64_BIT_ABIS.length > 0 && Build.SUPPORTED_64_BIT_ABIS[0].startsWith("arm64")
                ? "113,129,172"
                : "39,62,228";
        rootTrace = new RootTraceSession(
                context, pkg, options.getString("numbers", defaults), options.getInt("seconds", 60), () -> {
                    if (!framework().getScope().contains(pkg)) throw new SecurityException("Scope withdrawn");
                    refreshDebugTargets();
                    List<Bundle> selected = new ArrayList<>();
                    synchronized (targets) {
                        for (Target target : targets.values())
                            if (pkg.equals(target.identity.getString("package"))
                                    && target.endpoint.asBinder().isBinderAlive())
                                selected.add(new Bundle(target.identity));
                    }
                    return selected;
                });
        return rootTrace.snapshot(0, 16);
    }

    public synchronized Bundle rootTrace(String operation, Bundle query) throws Exception {
        if (rootTrace == null) {
            if ("stop".equals(operation)
                    && RootTraceLease.recover(context, query == null ? null : query.getString("collector"))) {
                Bundle result = reply("OK", context.getString(R.string.trace_recovered));
                result.putString("state", "RECOVERED");
                return result;
            }
            return reply("NOT_FOUND", context.getString(R.string.trace_missing));
        }
        if (query != null && query.containsKey("collector") && !rootTrace.id.equals(query.getString("collector")))
            return reply("TARGET_MISMATCH", context.getString(R.string.trace_changed));
        if ("stop".equals(operation)) rootTrace.stop();
        else if ("mark".equals(operation)) rootTrace.mark(query.getString("label"));
        else if (!"read".equals(operation)) throw new IllegalArgumentException("Unknown trace operation");
        return rootTrace.snapshot(
                query == null ? 0 : query.getLong("cursor"), query == null ? 16 : query.getInt("limit", 16));
    }

    public Bundle debugProcessCapabilities() throws RemoteException {
        Bundle result = io.github.xiaotong6666.meowscope.module.LspDebugProcess.request(
                LspProcessTransport.binder(framework()), "capabilities", null);
        if (result == null) return reply("UNSUPPORTED", "LSP isolated process extension unavailable");
        result.putAll(reply("OK", "Isolated child debugging available"));
        return result;
    }

    private final Map<String, Bundle> reloads = new LinkedHashMap<>();

    public Bundle reloadFramework(String instance, Bundle extras) {
        Target selected;
        synchronized (targets) {
            selected = targets.get(instance);
        }
        if (selected == null) return reply("PROCESS_GONE", context.getString(R.string.process_gone));
        XposedService sdk = framework();
        if (!sdk.getScope().contains(selected.identity.getString("package")))
            throw new SecurityException("Target is not in scope");
        HookedTarget running = null;
        for (HookedTarget candidate : sdk.getRunningTargets())
            if (candidate.getPid() == selected.identity.getInt("pid")
                    && candidate.getUid() == selected.identity.getInt("uid")
                    && candidate.getProcessName().equals(selected.identity.getString("process"))) running = candidate;
        if (running == null) return reply("PROCESS_GONE", context.getString(R.string.process_unknown));
        String request = UUID.randomUUID().toString();
        Bundle pending = reply("PENDING", context.getString(R.string.reload_pending));
        pending.putString("request", request);
        pending.putString("package", selected.identity.getString("package"));
        synchronized (reloads) {
            if (reloads.size() >= 32) {
                var iterator = reloads.values().iterator();
                while (iterator.hasNext()) {
                    if (!"PENDING".equals(iterator.next().getString("code"))) {
                        iterator.remove();
                        break;
                    }
                }
                if (reloads.size() >= 32) return reply("BUSY", context.getString(R.string.reload_busy));
            }
            reloads.put(request, pending);
        }
        try {
            sdk.hotReloadModule(running, extras, (target, result) -> {
                String message = result.message();
                boolean refused =
                        result.status() == io.github.libxposed.service.HotReloadResult.Status.FAILED && message == null;
                if (message == null && result.status() == io.github.libxposed.service.HotReloadResult.Status.FAILED)
                    message = context.getString(R.string.reload_refused);
                Bundle response = reply(
                        result.status().name(),
                        message == null ? "" : message.substring(0, Math.min(1024, message.length())));
                response.putString("request", request);
                response.putString("package", selected.identity.getString("package"));
                response.putBoolean("refused", refused);
                synchronized (reloads) {
                    reloads.put(request, response);
                }
            });
        } catch (RuntimeException failure) {
            synchronized (reloads) {
                reloads.remove(request);
            }
            throw failure;
        }
        return reloadFrameworkResult(request);
    }

    public Bundle reloadFrameworkResult(String request) {
        synchronized (reloads) {
            Bundle result = reloads.get(request);
            return result == null ? reply("NOT_FOUND", context.getString(R.string.reload_unknown)) : new Bundle(result);
        }
    }

    /** Opt in the scoped module's future isolated children; existing sessions are stopped through the usual API. */
    public Bundle enableDebugProcesses(String pkg, boolean enabled) throws RemoteException {
        if (pkg == null || !framework().getScope().contains(pkg)) throw new SecurityException("Target is not in scope");
        Bundle input = new Bundle();
        input.putString("package", pkg);
        input.putBoolean("enabled", enabled);
        Bundle result = io.github.xiaotong6666.meowscope.module.LspDebugProcess.request(
                LspProcessTransport.binder(framework()), "enable", input);
        if (result == null) return reply("UNSUPPORTED", "LSP isolated process extension unavailable");
        result.putAll(reply(
                "OK",
                enabled
                        ? context.getString(R.string.isolated_enabled)
                        : context.getString(R.string.isolated_disabled)));
        return result;
    }

    private void refreshDebugTargets() {
        XposedService sdk = framework();
        final long revision;
        synchronized (targets) {
            revision = scopeRevision;
        }
        try {
            Bundle response = io.github.xiaotong6666.meowscope.module.LspDebugProcess.request(
                    LspProcessTransport.binder(sdk), "list", null);
            if (response == null) return;
            ArrayList<Bundle> rows = response.getParcelableArrayList("targets");
            if (rows == null || rows.size() > MAX_TARGETS) throw new SecurityException("Debug inventory bounds");
            List<HookedTarget> injected = sdk.getRunningTargets();
            for (Bundle row : rows) {
                String pkg = row.getString("package"),
                        process = row.getString("process"),
                        instance = row.getString("instance"),
                        role = row.getString("role");
                int uid = row.getInt("uid", -1), pid = row.getInt("pid", -1), owner = row.getInt("ownerUid", -1);
                token(instance);
                if (!List.of("ISOLATED_CHILD", "APP_ZYGOTE_CHILD").contains(role)
                        || pkg == null
                        || process == null
                        || pkg.length() > 255
                        || process.length() > 255
                        || uid < 0
                        || pid <= 0
                        || uid % 100000 < 90000
                        || owner / 100000 != uid / 100000
                        || row.getInt("sdk") != 1
                        || row.getLong("startTicks") <= 0
                        || !sdk.getScope().contains(pkg)) throw new SecurityException("Untrusted debug identity");
                if (context.getPackageManager().getApplicationInfo(pkg, 0).uid != owner)
                    throw new SecurityException("Debug owner changed");
                boolean matched = false;
                for (HookedTarget target : injected)
                    if (target.getUid() == uid
                            && target.getPid() == pid
                            && target.getProcessName().equals(process)
                            && target.getState() == HookedTarget.State.UP_TO_DATE) matched = true;
                if (!matched) continue;
                IBinder binder = row.getBinder("endpoint");
                if (binder == null) throw new SecurityException("Missing debug endpoint");
                Bundle identity = reply("OK", "");
                for (String key : List.of("package", "process", "instance", "role", "domain", "creation"))
                    identity.putString(key, row.getString(key));
                identity.putInt("uid", uid);
                identity.putInt("pid", pid);
                identity.putInt("ownerUid", owner);
                identity.putInt("sdk", 1);
                identity.putLong("startTicks", row.getLong("startTicks"));
                publishTarget(sdk, revision, identity, binder);
            }
        } catch (Exception failure) {
            android.util.Log.w("meowscope-control", "Isolated inventory unavailable", failure);
        }
    }

    private Target target(String instance) {
        framework();
        token(instance);
        synchronized (targets) {
            return targets.get(instance);
        }
    }

    private Bundle exitEligibility(Target selected) {
        if (selected.identity.getInt("uid") % 100000 < android.os.Process.FIRST_APPLICATION_UID
                || selected.identity.getInt("uid") == android.os.Process.myUid()
                || MODULE.equals(selected.identity.getString("package")))
            return reply("FORBIDDEN", context.getString(R.string.exit_forbidden));
        XposedService sdk = framework();
        if (!sdk.getScope().contains(selected.identity.getString("package")))
            return reply("SCOPE_REVOKED", context.getString(R.string.scope_revoked));
        // A refused/failed reload still needs restart. Only the captured, authenticated endpoint
        // may end itself; FAILED must not grant registration or admission for new deployments.
        for (HookedTarget running : sdk.getRunningTargets())
            if (running.getPid() == selected.identity.getInt("pid")
                    && running.getUid() == selected.identity.getInt("uid")
                    && running.getProcessName().equals(selected.identity.getString("process"))
                    && (running.getState() == HookedTarget.State.UP_TO_DATE
                            || running.getState() == HookedTarget.State.FAILED)) return null;
        return reply("TARGET_UNAVAILABLE", context.getString(R.string.target_missing));
    }

    /** Ends only the selected injected instance. No package force-stop or PID-based fallback. */
    public Bundle terminateTarget(String instance) throws Exception {
        Target selected = target(instance);
        if (selected == null) return reply("TARGET_UNAVAILABLE", context.getString(R.string.target_disconnected));
        return terminateTarget(selected);
    }

    private Bundle terminateTarget(Target selected) throws Exception {
        return terminateTarget(selected, true);
    }

    private Bundle terminateTarget(Target selected, boolean await) throws Exception {
        Bundle denied = exitEligibility(selected);
        if (denied != null) return denied;
        String instance = selected.identity.getString("instance");
        ProcessExit request;
        synchronized (targets) {
            if (targets.get(instance) != selected)
                return reply("TARGET_UNAVAILABLE", context.getString(R.string.connection_replaced));
            ProcessExit previous = processExits.get(instance);
            if (previous != null && SystemClock.elapsedRealtime() <= previous.deadline)
                return processExitResult(previous);
            if (previous != null) {
                previous.releaseObserver();
                processExits.remove(instance);
            }
            if (processExits.size() >= 32) {
                var iterator = processExits.values().iterator();
                while (iterator.hasNext()) {
                    ProcessExit old = iterator.next();
                    if (old.exited() || SystemClock.elapsedRealtime() > old.deadline) {
                        old.releaseObserver();
                        iterator.remove();
                        break;
                    }
                }
                if (processExits.size() >= 32) return reply("BUSY", context.getString(R.string.exit_busy));
            }
            request = new ProcessExit(selected);
            processExits.put(instance, request);
        }
        Bundle arguments = new Bundle();
        arguments.putString("instance", instance);
        arguments.putLong("deadline", request.deadline);
        try {
            request.dispatch = dispatch(selected, "terminate", arguments, null);
            if (request.dispatch == null)
                request.failure = reply("TARGET_UNAVAILABLE", context.getString(R.string.connection_retired));
            else if (await) {
                Bundle receipt = mailbox.await(request.dispatch.ticket, 180);
                if (receipt == null || "TERMINATING".equals(receipt.getString("code")))
                    request.death.await(1500, TimeUnit.MILLISECONDS);
            }
        } catch (ReplyMailbox.BusyException full) {
            request.failure = reply("BUSY", context.getString(R.string.exit_queue_full));
        } catch (RemoteException failure) {
            request.failure = reply("EXIT_UNCONFIRMED", context.getString(R.string.exit_send_failed));
        }
        return processExitResult(request);
    }

    public Bundle processExitResult(String instance) {
        token(instance);
        synchronized (targets) {
            ProcessExit request = processExits.get(instance);
            return request == null
                    ? reply("NOT_FOUND", context.getString(R.string.exit_record_missing))
                    : processExitResult(request);
        }
    }

    private ApplicationInfo packageApplication(String pkg) throws Exception {
        if (pkg == null || !pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))
            throw new IllegalArgumentException("Invalid package");
        if (!framework().getScope().contains(pkg))
            throw new IllegalArgumentException(
                    "Target is not in LSP scope; use target_scope_request and await approval");
        ApplicationInfo application = context.getPackageManager().getApplicationInfo(pkg, 0);
        if (application.uid == android.os.Process.myUid()
                || application.uid % 100000 < android.os.Process.FIRST_APPLICATION_UID)
            throw new IllegalArgumentException("Package lifecycle requires a separate application UID");
        return application;
    }

    private Bundle packageIdentity(Bundle result, ApplicationInfo application) {
        result.putString("package", application.packageName);
        result.putInt("uid", application.uid);
        result.putInt("userId", application.uid / 100000);
        result.putBoolean("stopped", (application.flags & ApplicationInfo.FLAG_STOPPED) != 0);
        return result;
    }

    public Bundle packageStatus(String pkg) throws Exception {
        ApplicationInfo application = packageApplication(pkg);
        Bundle result = packageIdentity(reply("OK", ""), application);
        Intent launcher = context.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launcher != null && launcher.getComponent() != null)
            result.putString("component", launcher.getComponent().flattenToString());
        ArrayList<Bundle> processes = new ArrayList<>();
        synchronized (targets) {
            for (Target target : targets.values())
                if (pkg.equals(target.identity.getString("package"))) processes.add(new Bundle(target.identity));
        }
        result.putParcelableArrayList("processes", processes);
        return result;
    }

    public Bundle launchPackage(String pkg) throws Exception {
        if (!packageOperations.tryAcquire()) return reply("BUSY", "A package operation is already running");
        try {
            ApplicationInfo application = packageApplication(pkg);
            Intent launcher = context.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launcher == null || launcher.getComponent() == null)
                return packageIdentity(reply("NO_LAUNCHER", "Package has no enabled launcher activity"), application);
            Bundle result = PackageControl.execute(context, "launch", application, launcher.getComponent());
            if ("ROOT_UNAVAILABLE".equals(result.getString("code"))) {
                if (packageApplication(pkg).uid != application.uid)
                    throw new IllegalStateException("Target installation changed");
                context.startActivity(launcher);
                result = reply("LAUNCH_REQUESTED", "Android launch requested; background-start restrictions may apply");
                result.putString("backend", "ANDROID");
            }
            result.putString("component", launcher.getComponent().flattenToString());
            return packageIdentity(result, context.getPackageManager().getApplicationInfo(pkg, 0));
        } finally {
            packageOperations.release();
        }
    }

    public Bundle stopPackage(String pkg) throws Exception {
        if (!packageOperations.tryAcquire()) return reply("BUSY", "A package operation is already running");
        try {
            ApplicationInfo application = packageApplication(pkg);
            Bundle result = PackageControl.execute(context, "stop", application, null);
            if (!"ROOT_UNAVAILABLE".equals(result.getString("code")))
                return packageIdentity(result, context.getPackageManager().getApplicationInfo(pkg, 0));
            List<Target> selected = new ArrayList<>();
            synchronized (targets) {
                for (Target target : targets.values())
                    if (pkg.equals(target.identity.getString("package"))) selected.add(target);
            }
            ArrayList<Bundle> exits = new ArrayList<>();
            for (Target target : selected) exits.add(terminateTarget(target, false));
            long deadline = SystemClock.elapsedRealtime() + 1500;
            boolean complete;
            do {
                complete = !exits.isEmpty();
                for (int i = 0; i < exits.size(); i++) {
                    Bundle previous = exits.get(i);
                    String instance = previous.getString("instance");
                    Bundle current = instance == null ? previous : processExitResult(instance);
                    exits.set(i, current);
                    complete &= "PROCESS_EXITED".equals(current.getString("code"));
                }
                if (complete || exits.isEmpty()) break;
                Thread.sleep(25);
            } while (SystemClock.elapsedRealtime() < deadline);
            result = reply(
                    selected.isEmpty() ? "NO_REGISTERED_TARGET" : complete ? "PROCESS_EXITED" : "EXIT_UNCONFIRMED",
                    "Root unavailable; only captured injected processes can exit. This does not force-stop the package");
            result.putString("backend", "LSP");
            result.putParcelableArrayList("processes", exits);
            return packageIdentity(result, context.getPackageManager().getApplicationInfo(pkg, 0));
        } finally {
            packageOperations.release();
        }
    }

    private Bundle processExitResult(ProcessExit request) {
        Bundle result;
        if (request.exited()) result = reply("PROCESS_EXITED", context.getString(R.string.exit_confirmed));
        else if (request.failure != null) result = new Bundle(request.failure);
        else {
            Bundle receipt = request.dispatch == null ? null : request.dispatch.ticket.response();
            if (receipt != null && !"TERMINATING".equals(receipt.getString("code"))) result = new Bundle(receipt);
            else if (SystemClock.elapsedRealtime() > request.deadline)
                result = reply("EXIT_UNCONFIRMED", context.getString(R.string.exit_expired));
            else result = reply("EXIT_PENDING", context.getString(R.string.exit_pending));
        }
        result.putString("instance", request.target.identity.getString("instance"));
        result.putString("package", request.target.identity.getString("package"));
        result.putString("process", request.target.identity.getString("process"));
        result.putInt("pid", request.target.identity.getInt("pid"));
        return result;
    }

    /** Publish first, then address the captured endpoint. A publish failure must never terminate the process. */
    public Bundle armStartupAndTerminate(String instance, Bundle input) throws Exception {
        Target selected = target(instance);
        if (selected == null) return reply("TARGET_UNAVAILABLE", context.getString(R.string.select_online_target));
        if (input == null
                || !selected.identity.getString("package").equals(input.getString("package"))
                || !("*".equals(input.getString("process"))
                        || selected.identity.getString("process").equals(input.getString("process"))))
            throw new IllegalArgumentException(context.getString(R.string.startup_process_mismatch));
        Bundle denied = exitEligibility(selected);
        if (denied != null) return denied;
        Bundle armed = armStartup(input);
        if (!"ARMED".equals(armed.getString("code"))) return armed;
        Bundle result;
        try {
            result = terminateTarget(selected);
        } catch (Exception failure) {
            result = reply(
                    "EXIT_UNCONFIRMED",
                    context.getString(
                            R.string.published_exit_unconfirmed,
                            failure.getClass().getSimpleName()));
        }
        result.putBoolean("startupArmed", true);
        result.putLong("generation", armed.getLong("generation"));
        result.putLong("revision", armed.getLong("revision"));
        return result;
    }

    private Bundle arguments(String method, Bundle input) {
        if ("submit".equals(method)) return new Bundle(input);
        Bundle clean = new Bundle();
        if ("describe".equals(method)) return clean;
        clean.putString("instance", input.getString("instance"));
        switch (method) {
            case "current":
                clean.putString("scriptId", input.getString("scriptId"));
                break;
            case "disable":
                clean.putString("scriptId", input.getString("scriptId"));
                clean.putLong("generation", input.getLong("generation"));
                break;
            case "result":
                clean.putString("requestId", input.getString("requestId"));
                break;
            case "status":
                clean.putString("scriptId", input.getString("scriptId"));
                clean.putString("sessionId", input.getString("sessionId"));
                clean.putLong("generation", input.getLong("generation"));
                break;
            case "events":
                if (input.containsKey("observer")) clean.putString("observer", input.getString("observer"));
                clean.putString("scriptId", input.getString("scriptId"));
                clean.putString("sessionId", input.getString("sessionId"));
                clean.putLong("generation", input.getLong("generation"));
                clean.putLong("cursor", input.getLong("cursor"));
                clean.putInt("limit", input.getInt("limit", 16));
                break;
            case "logs":
                clean.putLong("cursor", input.getLong("cursor"));
                clean.putInt("limit", input.getInt("limit", 16));
                break;
            case "revoke":
                break;
            default:
                throw new IllegalArgumentException("Unknown command");
        }
        return clean;
    }

    public Bundle route(String method, Bundle input) throws Exception {
        Target target = target(input.getString("instance"));
        if (target == null) return reply("TARGET_UNAVAILABLE", "Target is not registered or process is gone");
        if ("revoke".equals(method)) throw new IllegalArgumentException("Use scope removal for revocation");
        Bundle clean = arguments(method, input);
        if ("submit".equals(method) && !"STOP".equals(input.getString("action"))) {
            if (!framework().getScope().contains(target.identity.getString("package")))
                return reply("SCOPE_REVOKED", "No longer authorized");
            boolean current = false;
            for (HookedTarget running : framework().getRunningTargets())
                if (running.getUid() == target.identity.getInt("uid")
                        && running.getPid() == target.identity.getInt("pid")
                        && running.getProcessName().equals(target.identity.getString("process"))
                        && running.getState() == HookedTarget.State.UP_TO_DATE) current = true;
            if (!current) return reply("TARGET_UNAVAILABLE", "Framework no longer reports current injected code");
        }
        Dispatch dispatch;
        try {
            dispatch = dispatch(target, method, clean, null);
        } catch (ReplyMailbox.BusyException full) {
            return reply("BUSY", "Too many pending target replies");
        }
        if (dispatch == null) return reply("TARGET_UNAVAILABLE", "Target was detached");
        Bundle response = mailbox.await(dispatch.ticket, 180);
        synchronized (targets) {
            if (targets.get(target.identity.getString("instance")) != target)
                return reply("TARGET_UNAVAILABLE", "Target changed while awaiting reply");
            if (response == null
                    || (readOperation(method)
                            && (dispatch.readEpoch != target.readEpoch || dispatch.ticket.response() == null)))
                return reply("WAITING_FOR_TARGET", "No target acknowledgement yet; operation may still be pending");
            mailbox.consume(dispatch.ticket);
            return new Bundle(response);
        }
    }

    private static boolean readOperation(String operation) {
        return "status".equals(operation)
                || "logs".equals(operation)
                || "describe".equals(operation)
                || "current".equals(operation)
                || "events".equals(operation);
    }
    /** Do not free transport slots: a frozen target may still have these old read transactions queued. */
    private void invalidateReads(Target target) {
        target.readEpoch++;
        String prefix = target.identity.getString("instance") + "|";
        mailbox.invalidatePrefix(prefix + "status|");
        mailbox.invalidatePrefix(prefix + "logs|");
        mailbox.invalidatePrefix(prefix + "describe|");
        mailbox.invalidatePrefix(prefix + "current|");
        mailbox.invalidatePrefix(prefix + "events|");
    }

    private boolean current(Dispatch dispatch) {
        String instance = dispatch.target.identity.getString("instance");
        if (dispatch.revocation != null)
            return revocations.get(dispatch.revocation.pkg) == dispatch.revocation
                    && dispatch.revocation.pending.get(instance) == dispatch.target;
        return targets.get(instance) == dispatch.target;
    }

    private Dispatch dispatch(Target target, String operation, Bundle args, RevokeBatch revocation)
            throws RemoteException {
        String key = target.identity.getString("instance") + "|" + operation + "|" + fingerprint(args);
        Dispatch dispatch;
        synchronized (targets) {
            Dispatch existing = inFlight.get(key);
            // Keep a separate transport count: expiring mailbox results must not permit endless messages into a frozen
            // Binder.
            if (existing != null) return existing;
            var acquired = mailbox.acquire(key, SystemClock.elapsedRealtime());
            dispatch = new Dispatch(target, operation, acquired.ticket, revocation);
            if (!current(dispatch)) {
                mailbox.consume(acquired.ticket);
                return null;
            }
            if (!acquired.isNew) return dispatch;
            if (inFlight.size() >= ReplyMailbox.MAX_CAPACITY) {
                mailbox.consume(acquired.ticket);
                throw new ReplyMailbox.BusyException();
            }
            if ("disable".equals(operation)
                    || "submit".equals(operation)
                            && ("DEPLOY".equals(args.getString("action")) || "STOP".equals(args.getString("action"))))
                invalidateReads(target);
            inFlight.put(key, dispatch);
            if (revocation != null) revocation.attempted.add(target.identity.getString("instance"));
        }
        Dispatch issued = dispatch;
        try {
            target.endpoint.call(issued.ticket.id, operation, new Bundle(args), new IControlReply.Stub() {
                @Override
                public void onReply(String callId, Bundle response) {
                    if (Binder.getCallingUid() != target.identity.getInt("uid") || !issued.ticket.id.equals(callId))
                        return;
                    int pid = Binder.getCallingPid();
                    // One-way transactions may report pid=0; the nonce and original Binder/Target binding remain
                    // mandatory.
                    if (pid != 0 && pid != target.identity.getInt("pid")) return;
                    Bundle clean;
                    try {
                        clean = replySnapshot(response);
                    } catch (RuntimeException malformed) {
                        clean = reply("BAD_REPLY", "Malformed target acknowledgement");
                    }
                    RevokeBatch finish = null;
                    synchronized (targets) {
                        if (inFlight.get(key) != issued) return;
                        inFlight.remove(key);
                        boolean active = current(issued);
                        boolean fresh = !readOperation(operation) || issued.readEpoch == target.readEpoch;
                        if (active
                                && ("submit".equals(operation)
                                        || "result".equals(operation)
                                        || "disable".equals(operation))
                                && !Arrays.asList("QUEUED", "RUNNING").contains(clean.getString("code")))
                            invalidateReads(target);
                        if (active && fresh) {
                            // This flag is controller-owned; replySnapshot rejects it in remote payloads.
                            clean.putBoolean("remoteConfirmed", true);
                            mailbox.complete(issued.ticket, clean);
                        } else mailbox.consume(issued.ticket);
                        if (active && issued.revocation != null && "OK".equals(clean.getString("code"))) {
                            forgetDurableStops(target.identity);
                            issued.revocation.pending.remove(target.identity.getString("instance"));
                            finish = issued.revocation;
                        }
                        maybeUnlink(target);
                        targets.notifyAll();
                    }
                    RevokeBatch completed = finish;
                    events.execute(() -> {
                        if (completed != null) finishRevocation(completed);
                        pumpRevocations();
                    });
                }
            });
        } catch (RemoteException error) {
            synchronized (targets) {
                if (inFlight.get(key) == issued) inFlight.remove(key);
                mailbox.consume(issued.ticket);
                maybeUnlink(target);
            }
            if (error instanceof DeadObjectException)
                targetDied(target.identity.getString("instance"), target.endpoint.asBinder());
            throw error;
        }
        return dispatch;
    }
    /** Reject arbitrary Parcelables before a response reaches UI code; all allowed values have boot identities. */
    static Bundle replySnapshot(Bundle input) {
        if (input == null) throw new IllegalArgumentException("Missing reply");
        input.setClassLoader(null);
        if (input.size() > MAX_REPLY_FIELDS) throw new IllegalArgumentException("Oversized reply");
        Set<String> allowed = new HashSet<>(Arrays.asList(
                "protocol",
                "code",
                "message",
                "instance",
                "package",
                "process",
                "pid",
                "uid",
                "sdk",
                "sessionId",
                "scriptId",
                "generation",
                "highWater",
                "state",
                "complete",
                "failurePhase",
                "failureCount",
                "retiring",
                "lspNativeApi",
                "startupSdk",
                "observationSdk",
                "processExitSdk",
                "role",
                "domain",
                "creation",
                "ownerUid",
                "startTicks",
                "events",
                "dropped",
                "errors",
                "oldest",
                "latest",
                "gap",
                "lines"));
        Bundle clean = new Bundle();
        for (String key : input.keySet()) {
            if (!allowed.contains(key)) throw new IllegalArgumentException("Unknown reply field");
            Object value = input.get(key);
            if (("lspNativeApi".equals(key)
                            && (!(value instanceof Integer) || (Integer) value < 0 || (Integer) value > 3))
                    || ("highWater".equals(key) && (!(value instanceof Long) || (Long) value < 0))
                    || (("startupSdk".equals(key) || "observationSdk".equals(key) || "processExitSdk".equals(key))
                            && (!(value instanceof Integer) || (Integer) value != 1))
                    || ("events".equals(key) && !(value instanceof ArrayList))
                    || ("gap".equals(key) && !(value instanceof Boolean))
                    || (Set.of("dropped", "errors", "oldest", "latest").contains(key)
                            && (!(value instanceof Long) || (Long) value < 0)))
                throw new IllegalArgumentException("Invalid reply field type");
            if (value instanceof String) {
                if (((String) value).length() > 1024) throw new IllegalArgumentException("Oversized reply string");
                clean.putString(key, (String) value);
            } else if (value instanceof Integer) clean.putInt(key, (Integer) value);
            else if (value instanceof Long) clean.putLong(key, (Long) value);
            else if (value instanceof Boolean) clean.putBoolean(key, (Boolean) value);
            else if ("events".equals(key) && value instanceof ArrayList) {
                ArrayList<?> source = (ArrayList<?>) value;
                if (source.size() > 16) throw new IllegalArgumentException("Oversized observation page");
                ArrayList<String> rows = new ArrayList<>();
                for (Object item : source) {
                    if (!(item instanceof String) || ((String) item).length() > 8192)
                        throw new IllegalArgumentException("Invalid observation row");
                    rows.add((String) item);
                }
                clean.putStringArrayList(key, rows);
            } else if ("lines".equals(key) && value instanceof ArrayList) {
                ArrayList<?> source = (ArrayList<?>) value;
                if (source.size() > 32) throw new IllegalArgumentException("Oversized log page");
                ArrayList<Bundle> lines = new ArrayList<>();
                for (Object item : source) {
                    if (!(item instanceof Bundle)) throw new IllegalArgumentException("Invalid log row");
                    Bundle row = (Bundle) item;
                    row.setClassLoader(null);
                    if (row.size() != 2
                            || !(row.get("sequence") instanceof Long)
                            || !(row.get("text") instanceof String)
                            || row.getString("text").length() > 4096)
                        throw new IllegalArgumentException("Invalid log row");
                    Bundle copy = new Bundle();
                    copy.putLong("sequence", row.getLong("sequence"));
                    copy.putString("text", row.getString("text"));
                    lines.add(copy);
                }
                clean.putParcelableArrayList("lines", lines);
            } else throw new IllegalArgumentException("Invalid reply value");
        }
        if (clean.getInt("protocol") != VERSION || clean.getString("code") == null)
            throw new IllegalArgumentException("Invalid reply protocol");
        return clean;
    }

    private static byte[] readUpload(InputStream input, byte[] buffer, String oversized) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > MAX_UPLOAD - bytes.size()) throw new IOException(oversized);
            bytes.write(buffer, 0, count);
        }
        return bytes.toByteArray();
    }

    public void selectImportedBundle(Bundle artifact, String name) {
        if (!context.getSharedPreferences("ui-control", 0)
                .edit()
                .putString("import.file", artifact.getString("file"))
                .putString("import.sha256", artifact.getString("sha256"))
                .putInt("import.size", artifact.getInt("size"))
                .putString("import.name", name)
                .commit()) throw new IllegalStateException(context.getString(R.string.save_upload_failed));
    }

    public Bundle importedBundle() {
        Map<String, ?> stored = context.getSharedPreferences("ui-control", 0).getAll();
        if (!stored.containsKey("import.file")) return null;
        Bundle artifact = new Bundle();
        artifact.putString("file", (String) stored.get("import.file"));
        artifact.putString("sha256", (String) stored.get("import.sha256"));
        artifact.putInt("size", (Integer) stored.get("import.size"));
        artifact.putInt("sdk", 1);
        artifact.putString("name", (String) stored.get("import.name"));
        return artifact;
    }

    /** Upload only from an app-owned stream. No world-readable paths or writable descriptors reach targets. */
    public synchronized Bundle stage(InputStream input) throws Exception {
        byte[] buffer = new byte[8192];
        byte[] data = readUpload(input, buffer, "Upload exceeds 8 MiB");
        if (data.length == 0) throw new IOException("Empty artifact");
        String digest = BundleSigner.sha256Hex(data), name = ArtifactFile.name(digest);
        XposedService sdk = framework();
        List<String> names = Arrays.asList(sdk.listRemoteFiles());
        if (!names.contains(name))
            name = names.stream()
                    .filter(file -> ArtifactFile.matches(file, digest))
                    .findFirst()
                    .orElse(name);
        if (names.contains(name)) {
            byte[] stored;
            try (InputStream existing = new ParcelFileDescriptor.AutoCloseInputStream(sdk.openRemoteFile(name))) {
                stored = readUpload(existing, buffer, "Stored artifact exceeds limit");
            }
            if (!Arrays.equals(stored, data))
                throw new IOException("Content-addressed artifact is incomplete; delete it before retrying");
        } else {
            long files = Arrays.stream(sdk.listRemoteFiles())
                    .filter(ArtifactFile::isUpload)
                    .count();
            if (files >= 32 && !Arrays.asList(sdk.listRemoteFiles()).contains(name))
                throw new IOException("Artifact limit reached; remove unused uploads");
            try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(sdk.openRemoteFile(name))) {
                out.getChannel().truncate(0);
                out.write(data);
                out.flush();
                out.getFD().sync();
            } catch (Exception failure) {
                try {
                    sdk.deleteRemoteFile(name);
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
        Bundle artifact = new Bundle();
        artifact.putString("file", name);
        artifact.putString("sha256", digest);
        artifact.putInt("size", data.length);
        artifact.putInt("sdk", 1);
        return artifact;
    }

    public synchronized Bundle startupProfiles() {
        pruneDeadStartupStops();
        SharedPreferences prefs = framework().getRemotePreferences(StartupProfile.GROUP);
        String snapshot = prefs.getString(StartupProfile.KEY, "");
        StartupProfile.decode(snapshot); // Do not present corrupt storage as an empty/disabled configuration.
        Bundle result = reply(
                startupUnconfirmed || startupStopFailure != null ? "UNKNOWN" : "OK",
                startupStopFailure != null
                        ? startupStopFailure
                        : startupUnconfirmed ? "Startup commit outcome unknown; retry publication or disable" : "");
        result.putInt("startupSdk", 1);
        result.putString("profiles", snapshot);
        result.putLong("revision", prefs.getLong("revision", 0));
        synchronized (targets) {
            result.putInt("pendingStops", startupStopStore == null ? startupStops.size() : startupStopStore.size());
        }
        return result;
    }

    private long publishProfiles(SharedPreferences prefs, List<StartupProfile> profiles) {
        long old = prefs.getLong("revision", 0);
        if (old == Long.MAX_VALUE) throw new IllegalStateException("Startup revision exhausted");
        confirmProfiles(prefs, profiles, old + 1);
        return old + 1;
    }

    private void confirmProfiles(SharedPreferences prefs, List<StartupProfile> profiles, long revision) {
        startupUnconfirmed = true;
        if (!prefs.edit()
                .putString(StartupProfile.KEY, StartupProfile.encode(profiles))
                .putLong("revision", revision)
                .commit()) throw new IllegalStateException("Startup configuration commit failed");
        startupUnconfirmed = false;
    }

    /** Controller UID only. The remote artifact is verified again before one immutable snapshot is published. */
    public synchronized Bundle armStartup(Bundle input) throws Exception {
        Set<String> fields = new HashSet<>(Arrays.asList(
                "startupSdk",
                "package",
                "process",
                "scriptId",
                "generation",
                "stage",
                "file",
                "sha256",
                "size",
                "sdk"));
        if (input == null || !input.keySet().equals(fields))
            throw new IllegalArgumentException("Invalid startup fields");
        for (String key : fields) {
            Object value = input.get(key);
            boolean valid = "generation".equals(key)
                    ? value instanceof Long
                    : Arrays.asList("startupSdk", "sdk", "size").contains(key)
                            ? value instanceof Integer
                            : value instanceof String;
            if (!valid) throw new IllegalArgumentException("Invalid startup field type");
        }
        if (input.getInt("startupSdk") != 1 || input.getInt("sdk") != 1)
            throw new IllegalArgumentException("Unsupported startup SDK");
        XposedService sdk = framework();
        SharedPreferences prefs = sdk.getRemotePreferences(StartupProfile.GROUP);
        long revision = prefs.getLong("revision", 0);
        if (revision == Long.MAX_VALUE) throw new IllegalStateException("Startup revision exhausted");
        StartupProfile candidate = new StartupProfile(
                        input.getString("package"),
                        input.getString("process"),
                        input.getString("scriptId"),
                        input.getLong("generation"),
                        revision + 1,
                        input.getString("sha256"),
                        input.getInt("size"),
                        StartupProfile.Stage.valueOf(input.getString("stage")),
                        android.os.Process.myUid() / 100000)
                .withArtifactFile(input.getString("file"));
        if (candidate.packageName.equals(context.getPackageName()))
            throw new IllegalArgumentException("Controller is not a target");
        if (candidate.stage == StartupProfile.Stage.PACKAGE_LOADED && Build.VERSION.SDK_INT < 29)
            throw new IllegalArgumentException("PACKAGE_LOADED requires API 29+");
        if (!sdk.getScope().contains(candidate.packageName))
            throw new SecurityException("Startup target is not in scope");
        context.getPackageManager().getApplicationInfo(candidate.packageName, 0);
        List<StartupProfile> profiles = new ArrayList<>(StartupProfile.decode(prefs.getString(StartupProfile.KEY, "")));
        StartupProfile previous = null;
        for (StartupProfile p : profiles) {
            if (p.key().equals(candidate.key())) previous = p;
            else if (p.userId == candidate.userId
                    && p.packageName.equals(candidate.packageName)
                    && p.scriptId.equals(candidate.scriptId)
                    && (p.processName.equals("*") || candidate.processName.equals("*")))
                throw new IllegalArgumentException("Overlapping startup process selectors");
        }
        if (previous != null
                && (candidate.generation < previous.generation
                        || candidate.generation == previous.generation
                                && !candidate.artifactIdentity().equals(previous.artifactIdentity())))
            throw new IllegalArgumentException("Startup generation is stale or conflicts");
        if (!Arrays.asList(sdk.listRemoteFiles()).contains(candidate.file))
            throw new IOException("Startup artifact has not been staged");
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(sdk.openRemoteFile(candidate.file))) {
            ArtifactVerifier.read(in, candidate.size, candidate.sha256);
        }
        if (service != sdk || !sdk.getScope().contains(candidate.packageName))
            throw new IllegalStateException("Authorization changed during startup validation");
        if (previous != null
                && previous.generation == candidate.generation
                && previous.stage == candidate.stage
                && previous.file.equals(candidate.file)) {
            candidate = previous;
            // The SDK updates its local cache before commit; replay must confirm the remote write again.
            confirmProfiles(prefs, profiles, revision);
        } else {
            if (previous != null) profiles.remove(previous);
            profiles.add(candidate);
            publishProfiles(prefs, profiles);
        }
        grantVisibility(candidate.packageName);
        Bundle result = reply("ARMED", context.getString(R.string.startup_await_launch));
        result.putLong("revision", candidate.revision);
        result.putLong("generation", candidate.generation);
        result.putString("sha256", candidate.sha256);
        return result;
    }

    /** Revokes future activation first. Runtime listeners and explicit STOP both converge on session stop. */
    public Bundle disableStartup(String pkg, String process, String id) throws Exception {
        scriptId(id);
        if (pkg == null || process == null) throw new IllegalArgumentException("Missing startup selector");
        synchronized (this) {
            if (startupStopStore == null) throw new IOException(startupStopFailure);
            pruneDeadStartupStops();
            // Write intent before remote profile mutation. A controller death between either
            // operation preserves the user's online stop request for this exact process instance.
            synchronized (targets) {
                List<StartupStopStore.Entry> pending = new ArrayList<>();
                for (Target item : targets.values())
                    if (pkg.equals(item.identity.getString("package"))
                            && ("*".equals(process) || process.equals(item.identity.getString("process"))))
                        pending.add(new StartupStopStore.Entry(item.identity, id, -1));
                startupStopStore.add(pending);
                startupStopFailure = null;
                for (Target item : targets.values()) {
                    if (pkg.equals(item.identity.getString("package"))
                            && ("*".equals(process) || process.equals(item.identity.getString("process"))))
                        invalidateReads(item);
                    restoreStartupStops(item);
                }
            }
            SharedPreferences prefs = framework().getRemotePreferences(StartupProfile.GROUP);
            List<StartupProfile> profiles =
                    new ArrayList<>(StartupProfile.decode(prefs.getString(StartupProfile.KEY, "")));
            profiles.removeIf(p -> p.packageName.equals(pkg)
                    && p.processName.equals(process)
                    && p.scriptId.equals(id)
                    && p.userId == android.os.Process.myUid() / 100000);
            publishProfiles(prefs, profiles);
        }
        synchronized (targets) {
            long pending = startupStopStore.entries().stream()
                    .filter(entry -> entry.pkg.equals(pkg)
                            && entry.script.equals(id)
                            && ("*".equals(process) || entry.process.equals(process)))
                    .count();
            scheduleStartupStops();
            return reply(
                    pending == 0 ? "DISABLED" : "DISABLED_STOP_PENDING",
                    pending == 0
                            ? context.getString(R.string.startup_disabled)
                            : context.getString(R.string.startup_stopping, pending));
        }
    }

    /** targets is held. Recovery only attaches after the normal SDK/UID/PID registration checks. */
    private void restoreStartupStops(Target target) {
        if (startupStopStore == null) return;
        for (StartupStopStore.Entry entry : startupStopStore.entries()) {
            if (!entry.matches(target.identity)) continue;
            StartupStop pending = startupStops.get(entry.key());
            if (pending == null || pending.target != target || !pending.requestId.equals(entry.request)) {
                StartupStop recovered = new StartupStop(target, entry.script, entry.request);
                recovered.through = entry.through;
                startupStops.put(entry.key(), recovered);
            }
        }
        scheduleStartupStops();
    }

    /** Exact process death or authenticated revoke acknowledgement is sufficient to retire its stop intents. */
    private void forgetDurableStops(Bundle identity) {
        if (startupStopStore == null) return;
        for (StartupStopStore.Entry entry : startupStopStore.entries())
            if (entry.matches(identity)) {
                try {
                    startupStopStore.remove(entry.key());
                } catch (IOException failure) {
                    startupStopFailure = "Cannot persist confirmed stop: " + failure.getMessage();
                }
            }
    }

    /** SDK absence alone is not proof of death (the framework may have reconnected). Require
     * the controller's real kill(pid,0) to return ESRCH as well; EPERM and all other errors retain it. */
    private void pruneDeadStartupStops() {
        if (startupStopStore == null || startupStopStore.size() == 0) return;
        List<HookedTarget> running = framework().getRunningTargets();
        for (StartupStopStore.Entry entry : startupStopStore.entries()) {
            if (running.stream().anyMatch(target -> target.getPid() == entry.pid)) continue;
            boolean dead = false;
            try {
                android.system.Os.kill(entry.pid, 0);
            } catch (android.system.ErrnoException missing) {
                dead = missing.errno == android.system.OsConstants.ESRCH;
            }
            if (!dead) continue;
            synchronized (targets) {
                // Do not retire a newer explicit stop that replaced this snapshot meanwhile.
                try {
                    if (startupStopStore.acknowledge(entry.key(), entry.request)) {
                        StartupStop pending = startupStops.get(entry.key());
                        if (pending != null && pending.requestId.equals(entry.request)) {
                            startupStops.remove(entry.key());
                            maybeUnlink(pending.target);
                        }
                    }
                } catch (IOException failure) {
                    startupStopFailure = "Cannot persist dead target cleanup: " + failure.getMessage();
                }
            }
        }
    }

    /** targets is held. At most one bounded pump, stopped when its queue empties. */
    private void scheduleStartupStops() {
        if (startupStopQueued || startupStops.isEmpty()) return;
        startupStopQueued = true;
        startupStopWorker.schedule(this::pumpStartupStops, 200, TimeUnit.MILLISECONDS);
    }

    private void pumpStartupStops() {
        Map<String, StartupStop> snapshot;
        synchronized (targets) {
            snapshot = new LinkedHashMap<>(startupStops);
        }
        for (var entry : snapshot.entrySet()) {
            StartupStop stop = entry.getValue();
            try {
                StartupStopStore.Entry persisted = startupStopStore.get(entry.getKey());
                if (persisted == null || !persisted.request.equals(stop.requestId)) continue;
                Bundle query = new Bundle(stop.target.identity);
                query.putString("scriptId", stop.scriptId);
                if (stop.through < 0) {
                    Bundle current = route("current", query);
                    if (!Arrays.asList("OK", "UNKNOWN_SESSION").contains(current.getString("code"))) continue;
                    if (!current.containsKey("highWater")) continue;
                    long through = current.getLong("highWater");
                    // Persist the generation fence before dispatch. An acknowledgement lost at
                    // controller death must not cause recovery to stop a newer user deployment.
                    if (!startupStopStore.fence(entry.getKey(), stop.requestId, through)) continue;
                    stop.through = through;
                }
                query.putLong("generation", stop.through);
                Bundle result = route("disable", query);
                if (!"STOPPING".equals(result.getString("code"))) continue;
                synchronized (targets) {
                    startupStopStore.acknowledge(entry.getKey(), stop.requestId);
                    startupStops.remove(entry.getKey(), stop);
                    maybeUnlink(stop.target);
                }
            } catch (Exception unavailable) {
                // SDK loss and a frozen target retain the pending stop intent and its exact instance.
            }
        }
        synchronized (targets) {
            startupStopQueued = false;
            scheduleStartupStops();
        }
    }

    public Bundle info() {
        XposedService sdk = framework();
        Bundle b = reply("OK", sdk.getFrameworkName());
        b.putInt("api", sdk.getApiVersion());
        b.putInt("startupSdk", 1);
        b.putStringArrayList("scope", new ArrayList<>(sdk.getScope()));
        b.putStringArrayList("connectionDiagnostics", connectionDiagnostics());
        return b;
    }

    private void finishScope(String request, XposedService expected, Bundle result) {
        synchronized (scopes) {
            Bundle previous = scopes.get(request);
            if (previous != null) {
                Bundle response = service == expected ? result : reply("UNKNOWN", "Framework disconnected");
                response.putString("package", previous.getString("package"));
                scopes.put(request, response);
            }
        }
    }

    public Bundle requestScope(String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))
            throw new IllegalArgumentException("Invalid package");
        String request = UUID.randomUUID().toString();
        XposedService requestedBy = framework();
        synchronized (targets) {
            if (service != requestedBy)
                return reply("UNKNOWN", "Framework connection changed before authorization was submitted");
            synchronized (scopes) {
                if (scopes.size() >= 32) {
                    String discard = null;
                    for (var entry : scopes.entrySet())
                        if (!"PENDING".equals(entry.getValue().getString("code"))) {
                            discard = entry.getKey();
                            break;
                        }
                    if (discard == null) return reply("BUSY", "Too many pending scope requests");
                    scopes.remove(discard);
                }
                Bundle pending = reply("PENDING", "Awaiting LSP authorization");
                pending.putString("package", pkg);
                scopes.put(request, pending);
            }
        }
        try {
            requestedBy.requestScope(Collections.singletonList(pkg), new XposedService.OnScopeEventListener() {
                public void onScopeRequestApproved(List<String> approved) {
                    if (approved.contains(pkg)) {
                        try {
                            if (!grantVisibility(pkg)) {
                                finishScope(
                                        request,
                                        requestedBy,
                                        reply("REVOKED", "Scope was removed before discovery was enabled"));
                                return;
                            }
                        } catch (RuntimeException error) {
                            finishScope(
                                    request,
                                    requestedBy,
                                    reply("VISIBILITY_FAILED", "Scope approved but target discovery grant failed"));
                            return;
                        }
                    }
                    finishScope(
                            request,
                            requestedBy,
                            reply(
                                    approved.contains(pkg) ? "APPROVED" : "DENIED",
                                    "Restart target to inject if necessary"));
                }

                public void onScopeRequestFailed(String message) {
                    finishScope(request, requestedBy, reply("DENIED", message));
                }
            });
        } catch (RuntimeException failure) {
            finishScope(request, requestedBy, reply("UNKNOWN", "Scope request was not confirmed"));
            throw failure;
        }
        Bundle result = reply("PENDING", "");
        result.putString("requestId", request);
        result.putString("package", pkg);
        return result;
    }

    public Bundle scopeResult(String id) {
        token(id);
        synchronized (scopes) {
            Bundle b = scopes.get(id);
            return b == null ? reply("UNKNOWN_REQUEST", "") : new Bundle(b);
        }
    }

    public synchronized Bundle removeScope(String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))
            throw new IllegalArgumentException("Invalid package");
        SharedPreferences startup = framework().getRemotePreferences(StartupProfile.GROUP);
        List<StartupProfile> retained =
                new ArrayList<>(StartupProfile.decode(startup.getString(StartupProfile.KEY, "")));
        if (retained.removeIf(p -> p.packageName.equals(pkg)) || startupUnconfirmed) publishProfiles(startup, retained);
        framework().removeScope(Collections.singletonList(pkg));
        if (framework().getScope().contains(pkg)) throw new IllegalStateException("Scope removal was not acknowledged");
        RevokeBatch batch;
        synchronized (visibility) {
            synchronized (targets) {
                scopeRevision++;
                batch = revocations.get(pkg);
                if (batch == null) {
                    if (revocations.size() >= MAX_TARGETS)
                        return reply(
                                "BUSY",
                                "Scope removed but revocation tracking is full; retry to confirm endpoint cleanup");
                    batch = new RevokeBatch(pkg);
                    revocations.put(pkg, batch);
                }
                Iterator<Target> it = targets.values().iterator();
                while (it.hasNext()) {
                    Target target = it.next();
                    if (pkg.equals(target.identity.getString("package"))) {
                        it.remove();
                        mailbox.invalidatePrefix(target.identity.getString("instance") + "|");
                        batch.pending.put(target.identity.getString("instance"), target);
                    }
                }
                startupStops.values().removeIf(stop -> pkg.equals(stop.target.identity.getString("package")));
                // An explicit retry can resubmit a failed revoke; an outstanding one-way request is still coalesced.
                batch.attempted.clear();
                for (Target target : batch.pending.values())
                    mailbox.invalidatePrefix(target.identity.getString("instance") + "|revoke|");
            }
        }
        pumpRevocations();
        long deadline = SystemClock.elapsedRealtime() + 180;
        synchronized (targets) {
            while (!batch.complete && SystemClock.elapsedRealtime() < deadline) {
                try {
                    targets.wait(Math.max(1, deadline - SystemClock.elapsedRealtime()));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (batch.complete)
                return reply("OK", "Scope removed; endpoint admission revoked, resources may still be draining");
            return reply(
                    "REVOKE_PENDING",
                    "Scope removed; waiting for endpoint revocation confirmation before withdrawing visibility");
        }
    }

    private void pumpRevocations() {
        List<RevokeBatch> batches;
        synchronized (targets) {
            batches = new ArrayList<>(revocations.values());
        }
        for (RevokeBatch batch : batches) {
            List<Target> pending = new ArrayList<>();
            synchronized (targets) {
                if (revocations.get(batch.pkg) != batch) continue;
                for (var entry : batch.pending.entrySet())
                    if (!batch.attempted.contains(entry.getKey())) pending.add(entry.getValue());
            }
            for (Target target : pending) {
                Bundle args = new Bundle();
                args.putString("instance", target.identity.getString("instance"));
                try {
                    dispatch(target, "revoke", args, batch);
                } catch (ReplyMailbox.BusyException full) {
                    break;
                } catch (RemoteException gone) {
                    // DeadObject is handled by the transport; other failures retain the grant and require retry.
                }
            }
            finishRevocation(batch);
        }
    }
    /** Never withdraw visibility while a live endpoint still needs it to authenticate its queued revoke. */
    private void finishRevocation(RevokeBatch batch) {
        synchronized (visibility) {
            boolean registered = false;
            synchronized (targets) {
                if (revocations.get(batch.pkg) != batch || !batch.pending.isEmpty()) return;
                for (Target target : targets.values())
                    if (batch.pkg.equals(target.identity.getString("package"))) registered = true;
            }
            try {
                boolean removed = !framework().getScope().contains(batch.pkg);
                // A reapproved generation can still be registered while a second SDK removal is underway.
                // Capture and revoke that generation before withdrawing the shared per-package grant.
                if (removed && registered) return;
                if (removed) {
                    boolean installed = true;
                    try {
                        context.getPackageManager().getApplicationInfo(batch.pkg, 0);
                    } catch (android.content.pm.PackageManager.NameNotFoundException uninstalled) {
                        installed = false;
                    }
                    if (installed)
                        context.revokeUriPermission(batch.pkg, REGISTRATION_URI, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
            } catch (RuntimeException unconfirmed) {
                return;
            }
            synchronized (targets) {
                if (revocations.get(batch.pkg) == batch && batch.pending.isEmpty()) {
                    revocations.remove(batch.pkg);
                    batch.complete = true;
                    targets.notifyAll();
                }
            }
        }
    }
}
