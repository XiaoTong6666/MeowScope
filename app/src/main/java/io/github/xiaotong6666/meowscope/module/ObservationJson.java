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

import io.github.xiaotong6666.meowscope.runtime.ScriptSession;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import org.json.*;

final class ObservationJson {
    private static JSONObject value(ObservationValue value) throws JSONException {
        return new JSONObject()
                .put("type", value.type)
                .put("text", value.text)
                .put("objectId", value.objectId)
                .put("length", value.length)
                .put("truncated", value.truncated);
    }

    static String encode(String instance, ScriptSession session, ObservationEvent event) throws JSONException {
        JSONObject row = new JSONObject()
                .put("schema", 1)
                .put("source", "java-boundary")
                .put("clock", "monotonic")
                .put("instance", instance)
                .put("pid", android.os.Process.myPid())
                .put("uid", android.os.Process.myUid())
                .put("tid", event.tid)
                .put("javaThread", event.javaThreadId)
                .put("role", session.target().role())
                .put("package", session.target().packageName())
                .put("process", session.target().processName())
                .put("session", session.sessionId())
                .put("script", session.scriptId())
                .put("generation", session.generation())
                .put("activation", session.activationSource())
                .put("profileRevision", session.profileRevision())
                .put("sequence", event.sequence)
                .put("nanos", event.nanos)
                .put("durationNanos", event.durationNanos)
                .put("call", event.callId)
                .put("parent", event.parentCallId)
                .put("window", event.windowId)
                .put("kind", event.kind)
                .put("label", event.label)
                .put("exception", event.exceptionType)
                .put("receiver", value(event.receiver))
                .put("result", value(event.result))
                .put("argumentsTruncated", event.argumentsTruncated);
        JSONArray arguments = new JSONArray();
        for (ObservationValue argument : event.arguments) arguments.put(value(argument));
        row.put("arguments", arguments);
        String encoded = row.toString();
        if (encoded.length() > 8192) {
            row.remove("arguments");
            row.remove("receiver");
            row.remove("result");
            row.put("payloadTruncated", true);
            encoded = row.toString();
        }
        return encoded;
    }

    private ObservationJson() {}
}
