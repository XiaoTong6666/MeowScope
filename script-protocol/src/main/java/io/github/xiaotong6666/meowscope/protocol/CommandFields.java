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

import java.util.*;

/** Android-independent validation of the wire fields, shared by the Bundle adapter and host tests. */
final class CommandFields {
    private static final Set<String> COMMON =
            keys("protocol", "action", "instance", "scriptId", "generation", "requestId", "deadline");
    private static final Set<String> DEPLOY = with(COMMON, "file", "sha256", "size", "sdk");
    private static final Set<String> STOP = with(COMMON, "sessionId");

    static void token(String text) {
        if (text == null || !text.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))
            throw new IllegalArgumentException("Invalid instance/request/session token");
    }

    static void scriptId(String text) {
        if (text == null || !text.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))
            throw new IllegalArgumentException("Invalid script ID");
    }

    static void validate(Map<String, ?> fields, long now) {
        if (fields == null || fields.size() > 12 || now < 0) throw new IllegalArgumentException("Invalid protocol");
        for (Map.Entry<String, ?> entry : fields.entrySet()) {
            Object value = entry.getValue();
            if (entry.getKey() == null
                    || !(value instanceof String || value instanceof Integer || value instanceof Long))
                throw new IllegalArgumentException("Only protocol primitives are accepted");
            if (value instanceof String && ((String) value).length() > 160)
                throw new IllegalArgumentException("Oversized field");
        }
        if (integer(fields, "protocol") != ControlProtocol.VERSION)
            throw new IllegalArgumentException("Invalid protocol");
        String action = string(fields, "action");
        Set<String> expected;
        if ("DEPLOY".equals(action)) expected = DEPLOY;
        else if ("STOP".equals(action)) expected = STOP;
        else throw new IllegalArgumentException("Unsupported action");
        if (!fields.keySet().equals(expected)) throw new IllegalArgumentException("Unexpected/missing command fields");
        token(string(fields, "instance"));
        token(string(fields, "requestId"));
        scriptId(string(fields, "scriptId"));
        if (longValue(fields, "generation") < 1) throw new IllegalArgumentException("Invalid generation");
        long deadline = longValue(fields, "deadline");
        // Comparing a nonnegative difference avoids overflowing now + 30000 near Long.MAX_VALUE.
        if (deadline < now || deadline - now > 30000)
            throw new IllegalArgumentException("Command expired/invalid deadline");
        if ("DEPLOY".equals(action)) {
            String digest = string(fields, "sha256");
            if (!digest.matches("[a-f0-9]{64}")
                    || !ArtifactFile.matches(string(fields, "file"), digest)
                    || integer(fields, "size") < 1
                    || integer(fields, "size") > ControlProtocol.MAX_UPLOAD
                    || integer(fields, "sdk") != 1) throw new IllegalArgumentException("Invalid artifact");
        } else token(string(fields, "sessionId"));
    }

    static String fingerprint(Map<String, ?> fields) {
        StringBuilder result = new StringBuilder();
        for (String key : new TreeSet<>(fields.keySet())) {
            Object value = fields.get(key);
            String type;
            if (value instanceof String) type = "s";
            else if (value instanceof Integer) type = "i";
            else if (value instanceof Long) type = "l";
            else throw new IllegalArgumentException("Only protocol primitives are accepted");
            String text = value.toString();
            result.append(key.length())
                    .append(':')
                    .append(key)
                    .append(type)
                    .append(text.length())
                    .append(':')
                    .append(text);
        }
        return result.toString();
    }

    private static String string(Map<String, ?> fields, String key) {
        Object value = fields.get(key);
        if (!(value instanceof String)) throw new IllegalArgumentException("Invalid string field: " + key);
        return (String) value;
    }

    private static int integer(Map<String, ?> fields, String key) {
        Object value = fields.get(key);
        if (!(value instanceof Integer)) throw new IllegalArgumentException("Invalid integer field: " + key);
        return (Integer) value;
    }

    private static long longValue(Map<String, ?> fields, String key) {
        Object value = fields.get(key);
        if (!(value instanceof Long)) throw new IllegalArgumentException("Invalid long field: " + key);
        return (Long) value;
    }

    private static Set<String> keys(String... keys) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(keys)));
    }

    private static Set<String> with(Set<String> common, String... added) {
        Set<String> keys = new HashSet<>(common);
        Collections.addAll(keys, added);
        return Collections.unmodifiableSet(keys);
    }

    private CommandFields() {}
}
