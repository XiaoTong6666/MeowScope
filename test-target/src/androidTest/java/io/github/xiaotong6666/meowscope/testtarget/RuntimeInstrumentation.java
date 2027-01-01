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

package io.github.xiaotong6666.meowscope.testtarget;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.util.Log;
import io.github.xiaotong6666.meowscope.runtime.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.util.*;

public final class RuntimeInstrumentation extends Instrumentation {
    private boolean runtimeOnly;
    private boolean lifecycle;
    private boolean lookup;

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        lookup = "lookup".equals(args.getString("mode"));
        lifecycle = "hook-lifecycle".equals(args.getString("mode"));
        runtimeOnly = "runtime".equals(args.getString("mode"));
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            if (lookup) {
                if (MethodLookupProbe.bridge == null)
                    throw new AssertionError("LSP module did not provide LOOKUP bridge");
                result.putString("stream", MethodLookupProbe.bridge.call() + "\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (lifecycle) {
                if (HookLifecycleProbe.bridge == null)
                    throw new AssertionError("LSP module did not provide HOOK_LIFECYCLE test bridge");
                HookLifecycleProbe.prepareSystem(getTargetContext());
                try {
                    result.putString("stream", HookLifecycleProbe.bridge.call() + "\n");
                } finally {
                    HookLifecycleProbe.finishSystem();
                }
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (runtimeOnly) {
                List<String> logs = new ArrayList<>();
                ScriptTarget target = new ScriptTarget(
                        getTargetContext().getPackageName(),
                        getTargetContext().getApplicationInfo().processName,
                        getTargetContext().getClassLoader());
                ScriptSession session = FixtureBootstrap.start(
                        getTargetContext().getAssets().open("hello-runtime.dexs"), target, line -> {
                            logs.add(line);
                            Log.i("meowscope-RUNTIME", line);
                        });
                if (session.state() != ScriptSession.State.ACTIVE
                        || !session.sessionId().equals(RuntimeProbe.session))
                    throw new AssertionError("Entry did not execute in target ClassLoader");
                if (logs.stream()
                        .noneMatch(line ->
                                line.contains("HELLO_RUNTIME") && line.contains("session=" + session.sessionId())))
                    throw new AssertionError("Missing session log");
                if (session.scriptClassLoader().loadClass(DynamicScript.class.getName()) != DynamicScript.class)
                    throw new AssertionError("SDK identity split");
                try {
                    session.start("payload.HelloScript", new java.nio.ByteBuffer[0]);
                    throw new AssertionError("Duplicate start accepted");
                } catch (IllegalStateException expected) {
                }
                try (var input = getTargetContext().getAssets().open("hello-runtime.dexs")) {
                    var bundle = new io.github.xiaotong6666.meowscope.bundle.DexsBundleReader()
                            .read(input, io.github.xiaotong6666.meowscope.bundle.DexsBundleReader.LOCAL_FIXTURE);
                    for (String entry :
                            new String[] {"payload.ThrowingScript", "payload.NotAScript", "payload.MissingScript"}) {
                        ScriptSession failed = new ScriptSession("negative", 1, 1, target, logs::add);
                        try {
                            failed.start(entry, bundle.buffers());
                            throw new AssertionError("Bad entry accepted: " + entry);
                        } catch (Exception expected) {
                        }
                        if (!failed.awaitStopped(5000)) throw new AssertionError("Failed entry did not drain");
                        if (failed.state() != ScriptSession.State.FAILED
                                || failed.failure() == null
                                || failed.scriptClassLoader() != null)
                            throw new AssertionError("Failure retained active state/loader");
                    }
                }
                try {
                    new ScriptSession("bad/id", 1, 1, target, logs::add);
                    throw new AssertionError("Bad ID accepted");
                } catch (IllegalArgumentException expected) {
                }
                try {
                    new ScriptSession("negative", 1, 2, target, logs::add);
                    throw new AssertionError("Bad SDK accepted");
                } catch (IllegalArgumentException expected) {
                }
                result.putString("sessionId", session.sessionId());
            } else {
                if (RuntimeProbe.lspSession == null || !RuntimeProbe.lspSession.equals(RuntimeProbe.session))
                    throw new AssertionError(
                            "LSP module did not execute fixture; enable module and target scope, restart target");
                result.putString("sessionId", RuntimeProbe.lspSession);
            }
            result.putString(
                    "stream",
                    "RUNTIME PASS mode=" + (runtimeOnly ? "runtime" : "lsp") + " session="
                            + result.getString("sessionId") + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString(
                    "stream",
                    (lookup ? "LOOKUP FAIL " : lifecycle ? "HOOK_LIFECYCLE FAIL " : "RUNTIME FAIL ")
                            + Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
