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

package io.github.xiaotong6666.meowscope.protocol;

import android.os.Bundle;
import android.os.SystemClock;
import java.util.*;

/** Versioned primitive-only messages; no script or framework objects cross this boundary. */
public final class ControlProtocol {
    public static final int VERSION = 1, MAX_UPLOAD = 8 * 1024 * 1024, MAX_TARGETS = 64, MAX_REQUESTS = 128;
    public static final long PROCESS_EXIT_TIMEOUT_MS = 5000;
    public static final String MODULE = "io.github.xiaotong6666.meowscope";
    public static final String AUTHORITY = MODULE + ".control";
    public static final String GROUP = "meowscope-control-v1";

    public static Bundle reply(String code, String message) {
        Bundle result = new Bundle();
        result.putInt("protocol", VERSION);
        result.putString("code", code);
        result.putString("message", message == null ? "" : message.substring(0, Math.min(1024, message.length())));
        return result;
    }

    public static void token(String text) {
        CommandFields.token(text);
    }

    public static void scriptId(String text) {
        CommandFields.scriptId(text);
    }

    public static Bundle command(String action, String instance, String id, long generation) {
        Bundle command = new Bundle();
        command.putInt("protocol", VERSION);
        command.putString("action", action);
        command.putString("instance", instance);
        command.putString("scriptId", id);
        command.putLong("generation", generation);
        command.putString("requestId", UUID.randomUUID().toString());
        command.putLong("deadline", SystemClock.elapsedRealtime() + 15000);
        return command;
    }

    public static void validate(Bundle bundle, long now) {
        CommandFields.validate(snapshot(bundle), now);
    }

    public static String fingerprint(Bundle bundle) {
        return CommandFields.fingerprint(snapshot(bundle));
    }

    private static Map<String, Object> snapshot(Bundle bundle) {
        if (bundle == null || bundle.size() > 12) throw new IllegalArgumentException("Invalid protocol");
        Map<String, Object> fields = new HashMap<>();
        for (String key : bundle.keySet()) fields.put(key, bundle.get(key));
        return fields;
    }

    private ControlProtocol() {}
}
