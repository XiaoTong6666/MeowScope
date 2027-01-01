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

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.editor.*;
import io.github.xiaotong6666.meowscope.protocol.StartupProfile;
import io.github.xiaotong6666.meowscope.ui.ComposeUi;
import io.github.xiaotong6666.meowscope.ui.UiNavigation;
import java.io.*;
import java.util.*;
import org.json.*;

/** Real compiler, remote artifact, LSP hooks and paginated controller transport against an independent APK. */
final class MethodObservationHarness {
    private static final String PKG = MODULE + ".secondary";
    private final Instrumentation instrumentation;
    private final Context context;
    private final ControlState control;
    private final ScriptLibrary library;
    private Bundle target, artifact, active;
    private String document, id;
    private boolean ownUpload;
    private int checks;

    private MethodObservationHarness(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
        context = instrumentation.getTargetContext();
        control = ControlState.get(context);
        library = ScriptLibrary.get(context);
    }

    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private void progress(String message) {
        Bundle status = new Bundle();
        status.putString("stream", "INTEGRATION OBSERVATION " + message + "\n");
        instrumentation.sendStatus(0, status);
    }

    private io.github.libxposed.service.XposedService service() throws Exception {
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        return (io.github.libxposed.service.XposedService) field.get(control);
    }

    private Bundle read(String operation, Bundle args) throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        Bundle reply;
        do {
            reply = control.route(operation, args);
            if (!"WAITING_FOR_TARGET".equals(reply.getString("code"))) return reply;
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError(operation + " timeout: " + reply);
    }

    private Bundle identity(Bundle session) {
        Bundle result = new Bundle();
        result.putString("instance", target.getString("instance"));
        result.putString("scriptId", id);
        result.putString("sessionId", session.getString("sessionId"));
        result.putLong("generation", session.getLong("generation"));
        return result;
    }

    private Bundle submit(Bundle command) throws Exception {
        Bundle response = control.route("submit", command);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (Arrays.asList("WAITING_FOR_TARGET", "QUEUED", "RUNNING").contains(response.getString("code"))
                && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(50);
            response = read("result", command);
        }
        return response;
    }

    private Bundle deploy(long generation) throws Exception {
        Bundle command = command("DEPLOY", target.getString("instance"), id, generation);
        command.putAll(artifact);
        Bundle result = submit(command);
        check("ACTIVE".equals(result.getString("state")), "Deploy failed: " + result);
        return result;
    }

    private void drain(Bundle session) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        Bundle result;
        do {
            result = read("status", identity(session));
            if (result.getBoolean("complete")) {
                check("STOPPED".equals(result.getString("state")), "Stop failed: " + result);
                return;
            }
            Thread.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Not drained: " + result);
    }

    private Bundle page(Bundle session, long cursor) throws Exception {
        Bundle query = identity(session);
        query.putLong("cursor", cursor);
        query.putInt("limit", 16);
        Bundle result = read("events", query);
        check("OK".equals(result.getString("code")), "Event read failed: " + result);
        check(result.getLong("errors") == 0, "Observation errors: " + result);
        return result;
    }

    private List<JSONObject> events(Bundle session) throws Exception {
        List<JSONObject> rows = new ArrayList<>();
        long cursor = 0;
        for (int pageCount = 0; pageCount < 32; pageCount++) {
            Bundle response = page(session, cursor);
            check(!response.getBoolean("gap") && response.getLong("dropped") == 0, "Unexpected overflow in fixture");
            ArrayList<String> values = response.getStringArrayList("events");
            for (String value : values) {
                JSONObject row = new JSONObject(value);
                check(
                        row.getLong("sequence") > cursor && row.getLong("sequence") <= response.getLong("latest"),
                        "Sequence mismatch");
                check(
                        target.getString("instance").equals(row.getString("instance"))
                                && session.getString("sessionId").equals(row.getString("session"))
                                && id.equals(row.getString("script"))
                                && row.getLong("generation") == session.getLong("generation"),
                        "Identity mismatch");
                check(
                        row.getInt("pid") == target.getInt("pid")
                                && row.getInt("uid") == target.getInt("uid")
                                && row.getInt("tid") > 0
                                && row.getString("role").equals("app"),
                        "Wrong observed process/TID");
                check(
                        row.getString("clock").equals("monotonic")
                                && row.getString("activation").equals("LIVE")
                                && row.getLong("profileRevision") == 0,
                        "Wrong event provenance");
                cursor = row.getLong("sequence");
                rows.add(row);
            }
            if (cursor == response.getLong("latest")) return rows;
            check(!values.isEmpty(), "Event cursor stalled");
        }
        throw new AssertionError("Too many pages");
    }

    private JSONObject event(List<JSONObject> rows, String label, String kind) throws Exception {
        for (JSONObject row : rows)
            if (label.equals(row.getString("label")) && kind.equals(row.getString("kind"))) return row;
        throw new AssertionError("Missing " + kind + " " + label + ": " + rows);
    }

    private Bundle fixture(int expectedCalls) {
        Bundle result =
                context.getContentResolver().call(Uri.parse("content://" + PKG + ".observe"), "analysis", null, null);
        check(result != null && !result.containsKey("failure"), "Fixture failed: " + result);
        check(
                "samples=1".equals(result.getString("text")) && "GET".equals(result.getString("method")),
                "Changed output: " + result);
        check(
                result.getBoolean("sameException") && result.getInt("calls") == expectedCalls,
                "Original result/exception/count changed: " + result);
        check(result.getInt("binder") == 42, "App Binder result changed");
        check(
                result.getInt("fast") == 7
                        && result.getLong("critical") == 42
                        && result.getInt("fastCalls") == expectedCalls
                        && result.getInt("criticalCalls") == expectedCalls,
                "Fast/CriticalNative ABI or original count changed: " + result);
        check(
                result.getInt("uid") == target.getInt("uid") && result.getLong("sourceUid") == target.getInt("uid"),
                "Source borrowed root identity");
        check(
                result.getBoolean("pids")
                        && result.getBoolean("commands")
                        && result.getBoolean("procParsed")
                        && result.getBoolean("selfReadable")
                        && result.getString("fdKind").startsWith("pipe:["),
                "Target sources incomplete: " + result);
        return result;
    }

    private static String source() {
        return """
                package scripts;
                import io.github.xiaotong6666.meowscope.scriptapi.*;
                import java.lang.reflect.*;
                public class Main implements DynamicScript {
                  private void observe(ObservationTrace trace, Executable method, String id) {
                    if (trace.rejectionReason(method)!=null) throw new IllegalStateException(trace.rejectionReason(method));
                    trace.observe(method,id);
                  }
                  public void onStart(ScriptContext c) throws Exception {
                    ObservationTrace t=c.observations();
                    Class<?> p=c.findClass("io.github.xiaotong6666.meowscope.secondary.AnalysisProbe");
                    for(String name:new String[]{"nativeSnapshot","collect","fail"}) observe(t,p.getDeclaredMethod(name),name);
                    observe(t,p.getDeclaredMethod("fastLength",String.class),"fast-native");
                    observe(t,p.getDeclaredMethod("criticalSum",long.class,long.class),"critical-native");
                    observe(t,p.getDeclaredMethod("report",org.json.JSONArray.class),"report");
                    observe(t,p.getDeclaredMethod("render",org.json.JSONObject.class),"render");
                    c.hook(p.getDeclaredMethod("collect"),"collect-window",chain->{
                      try(ObservationWindow w=t.window("collect")){return chain.proceed();}
                    });
                    observe(t,org.json.JSONArray.class.getConstructor(String.class),"json-array");
                    observe(t,org.json.JSONObject.class.getMethod("put",String.class,Object.class),"json-put");
                    observe(t,org.json.JSONObject.class.getMethod("getInt",String.class),"json-get");
                    observe(t,android.widget.TextView.class.getMethod("setText",CharSequence.class),"ui");
                    Class<?> connection=(Class<?>)p.getMethod("connectionType").invoke(null);
                    observe(t,connection.getMethod("getRequestMethod"),"https-metadata");
                    Class<?> process=android.os.Process.class;
                    Method pids=process.getDeclaredMethod("getPids",String.class,int[].class);
                    observe(t,pids,"process-pids");
                    observe(t,process.getDeclaredMethod("getPidsForCommands",String[].class),"process-commands");
                    observe(t,process.getDeclaredMethod("readProcFile",String.class,int[].class,String[].class,long[].class,float[].class),"process-file");
                    observe(t,process.getDeclaredMethod("readProcLines",String.class,String[].class,long[].class),"process-lines");
                    boolean blocked=false;
                    try {c.hook(pids,"forbidden",chain->chain.proceed());} catch(IllegalArgumentException expected){blocked=true;}
                    if(!blocked || t.rejectionReason(process.getMethod("killProcess",int.class))==null) throw new AssertionError("Process control open");
                    if(t.rejectionReason(android.os.Binder.class.getMethod("getCallingUid"))==null) throw new AssertionError("Binder control open");
                    Class<?> service=c.findClass("io.github.xiaotong6666.meowscope.secondary.AnalysisService");
                    observe(t,service.getDeclaredMethod("onCreate"),"service-create");
                    observe(t,service.getDeclaredMethod("onBind",android.content.Intent.class),"service-bind");
                    observe(t,service.getDeclaredMethod("onDestroy"),"service-destroy");
                    observe(t,c.findClass("io.github.xiaotong6666.meowscope.secondary.AnalysisService$ProbeBinder").getDeclaredMethod("onTransact",int.class,android.os.Parcel.class,android.os.Parcel.class,int.class),"app-binder");
                    observe(t,c.findClass("io.github.xiaotong6666.meowscope.secondary.AnalysisProbe$ProbeConnection").getDeclaredMethod("onServiceConnected",android.content.ComponentName.class,android.os.IBinder.class),"service-connected");
                  }
                }
                """;
    }

    private void compile() throws Exception {
        var documentInfo = library.create();
        document = documentInfo.id;
        id = documentInfo.scriptId();
        var saved = library.save(document, "INTEGRATION observation acceptance", "scripts.Main", source());
        var compiler = CompilationManager.get(context);
        compiler.compile(saved);
        long until = SystemClock.elapsedRealtime() + 70000;
        while (compiler.busy() && SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        check(
                !compiler.busy() && library.load(document).compiled(),
                "Compilation failed: " + compiler.message(document));
        Set<String> previous = new HashSet<>(Arrays.asList(service().listRemoteFiles()));
        try (InputStream input = library.openCompiled(document)) {
            artifact = control.stage(input);
        }
        ownUpload = !previous.contains(artifact.getString("file"));
        progress("compiled digest=" + artifact.getString("sha256"));
    }

    private void schema() {
        Bundle reply = reply("OK", "");
        reply.putStringArrayList("events", new ArrayList<>(Collections.nCopies(17, "{}")));
        reject(reply);
        reply.putStringArrayList("events", new ArrayList<>(List.of("x".repeat(8193))));
        reject(reply);
        reply.putIntegerArrayList("events", new ArrayList<>(List.of(1)));
        reject(reply);
        reply.putStringArrayList("events", new ArrayList<>());
        reply.putLong("errors", -1);
        reject(reply);
        reply.putLong("errors", 0);
        check(ControlState.replySnapshot(reply).getLong("errors") == 0, "Valid event page rejected");
    }

    private void reject(Bundle reply) {
        try {
            ControlState.replySnapshot(reply);
            throw new AssertionError("Bad event schema accepted");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    private void timeline() throws Exception {
        Intent intent = new Intent(context, ObservationActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtras(identity(active));
        Activity activity = TimelineTestLauncher.launch(instrumentation, intent);
        try {
            long until = SystemClock.elapsedRealtime() + 15000;
            String[] status = {""};
            do {
                instrumentation.runOnMainSync(() -> {
                    try {
                        status[0] = ComposeUi.tag(activity, "timeline-status").getText();
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    }
                });
                if (status[0].contains(UiNavigation.prefix(context, R.string.events_progress))) break;
                TimelineTestLauncher.refreshIfDisconnected(instrumentation, activity, status[0]);
                Thread.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            check(
                    status[0].contains(UiNavigation.prefix(context, R.string.events_progress)),
                    "Timeline UI failed: " + status[0]);
            Uri export = Uri.parse("content://" + MODULE + ".test.export/timeline");
            context.getContentResolver().call(export, "reset", null, null);
            try {
                instrumentation.runOnMainSync(() -> ((ObservationActivity) activity)
                        .onActivityResult(6201, Activity.RESULT_OK, new Intent().setData(export)));
                until = SystemClock.elapsedRealtime() + 10000;
                do {
                    instrumentation.runOnMainSync(() -> {
                        try {
                            status[0] =
                                    ComposeUi.tag(activity, "timeline-status").getText();
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                    });
                    if (status[0].equals(context.getResources().getQuantityString(R.plurals.events_exported, 16, 16)))
                        break;
                    Thread.sleep(50);
                } while (SystemClock.elapsedRealtime() < until);
                check(
                        status[0].equals(context.getResources().getQuantityString(R.plurals.events_exported, 16, 16)),
                        "Export failed: " + status[0]);
                List<String> exported = context.getContentResolver()
                        .call(export, "read", null, null)
                        .getStringArrayList("rows");
                check(exported.size() == 16, "Export did not contain exactly the loaded page");
                for (String value : exported)
                    check(
                            new JSONObject(value).getString("session").equals(active.getString("sessionId")),
                            "Export mixed sessions");
            } finally {
                context.getContentResolver().call(export, "reset", null, null);
            }
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        return new MethodObservationHarness(instrumentation).run(false);
    }

    static Bundle unsupported(Instrumentation instrumentation) throws Exception {
        return new MethodObservationHarness(instrumentation).run(true);
    }

    private Bundle run(boolean unsupported) throws Exception {
        try {
            long until = SystemClock.elapsedRealtime() + 20000;
            do {
                try {
                    if (service() != null) {
                        control.pulse();
                        for (Bundle candidate : control.inventory().<Bundle>getParcelableArrayList("targets"))
                            if (PKG.equals(candidate.getString("package"))) target = candidate;
                    }
                } catch (IllegalStateException unavailable) {
                    if (!"LSP service API 102 unavailable".equals(unavailable.getMessage())) throw unavailable;
                }
                if (target == null || service() == null) Thread.sleep(100);
            } while ((target == null || service() == null) && SystemClock.elapsedRealtime() < until);
            check(target != null && service() != null, "Fixture not registered");
            check(read("describe", target).getInt("observationSdk") == 1, "Observation capability missing");
            schema();
            fixture(1);
            compile();
            if (unsupported) {
                Bundle command = command("DEPLOY", target.getString("instance"), id, 1);
                command.putAll(artifact);
                Bundle denied = submit(command);
                check("DEPLOY_FAILED".equals(denied.getString("code")), "Unsafe framework was not rejected: " + denied);
                fixture(2);
                Bundle output = new Bundle();
                output.putString("stream", "INTEGRATION OBSERVATION REJECTION PASS checks=" + checks + "\n");
                return output;
            }
            active = deploy(1);
            fixture(2);
            Thread.sleep(300); // Let asynchronous unbind/onDestroy finish before snapshot, not an install barrier.
            List<JSONObject> rows = events(active);
            for (String label : List.of(
                    "nativeSnapshot",
                    "fast-native",
                    "critical-native",
                    "collect",
                    "report",
                    "render",
                    "json-array",
                    "json-put",
                    "json-get",
                    "ui",
                    "https-metadata",
                    "process-pids",
                    "process-commands",
                    "process-file",
                    "process-lines",
                    "service-create",
                    "service-bind",
                    "service-destroy",
                    "service-connected",
                    "app-binder")) {
                event(rows, label, "ENTER");
                event(rows, label, "RETURN");
                checks++;
            }
            JSONObject nativeResult = event(rows, "nativeSnapshot", "RETURN");
            check(
                    event(rows, "nativeSnapshot", "ENTER")
                                    .getJSONArray("arguments")
                                    .length()
                            == 0,
                    "No-argument JNI fabricated argument 0");
            check(
                    nativeResult.getJSONObject("result").getLong("objectId") > 0
                            && nativeResult.getJSONObject("result").getLong("objectId")
                                    == event(rows, "json-array", "ENTER")
                                            .getJSONArray("arguments")
                                            .getJSONObject(0)
                                            .getLong("objectId"),
                    "JNI -> JSON reference lost");
            check(
                    nativeResult.getLong("window") > 0
                            && nativeResult.getLong("window")
                                    == event(rows, "report", "ENTER").getLong("window"),
                    "Collection window lost");
            check(
                    event(rows, "fail", "THROW").getString("exception").equals("java.lang.IllegalStateException"),
                    "Original exception lost");
            check(
                    event(rows, "process-lines", "RETURN")
                            .getJSONArray("arguments")
                            .getJSONObject(2)
                            .getString("text")
                            .startsWith(target.getInt("uid") + ","),
                    "Output-array snapshot lost");
            check(
                    read("status", identity(active)).getLong("failureCount") == 0,
                    "Original exception marked as observer failure");
            timeline();
            Bundle old = active;
            active = deploy(2);
            drain(old);
            long oldLatest = page(old, 0).getLong("latest");
            fixture(3);
            check(page(old, 0).getLong("latest") == oldLatest, "Retired trace still producing");
            check(!events(active).isEmpty(), "Replacement trace empty");
            Bundle stop = command("STOP", target.getString("instance"), id, 2);
            stop.putString("sessionId", active.getString("sessionId"));
            check("OK".equals(submit(stop).getString("code")), "STOP rejected");
            drain(active);
            long latest = page(active, 0).getLong("latest");
            fixture(4);
            check(page(active, 0).getLong("latest") == latest, "Stopped trace still producing");
            Bundle output = new Bundle();
            output.putString("stream", "INTEGRATION OBSERVATION PASS checks=" + checks + "\n");
            return output;
        } finally {
            if (active != null && target != null) {
                Bundle stop = command("STOP", target.getString("instance"), id, active.getLong("generation"));
                stop.putString("sessionId", active.getString("sessionId"));
                submit(stop);
                drain(active);
            }
            if (artifact != null && ownUpload) {
                String file = artifact.getString("file");
                check(
                        StartupProfile.decode(control.startupProfiles().getString("profiles")).stream()
                                .noneMatch(p -> p.file.equals(file)),
                        "Fixture upload still referenced");
                service().deleteRemoteFile(file);
                check(!Arrays.asList(service().listRemoteFiles()).contains(file), "Upload cleanup unacknowledged");
            }
            if (document != null) library.delete(document);
        }
    }
}
