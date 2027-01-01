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

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class CommandFieldsTest {
    private static final String INSTANCE = "12345678-1234-1234-1234-123456789abc";
    private static final String REQUEST = "87654321-4321-4321-4321-cba987654321";
    private static final String DIGEST = String.join("", Collections.nCopies(64, "a"));

    private Map<String, Object> common(String action) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("protocol", 1);
        fields.put("action", action);
        fields.put("instance", INSTANCE);
        fields.put("scriptId", "script-1");
        fields.put("generation", 1L);
        fields.put("requestId", REQUEST);
        fields.put("deadline", 16000L);
        return fields;
    }

    private Map<String, Object> deploy() {
        Map<String, Object> fields = common("DEPLOY");
        fields.put("file", "artifact-" + DIGEST + ".dexs");
        fields.put("sha256", DIGEST);
        fields.put("size", 1);
        fields.put("sdk", 1);
        return fields;
    }

    private Map<String, Object> stop() {
        Map<String, Object> fields = common("STOP");
        fields.put("sessionId", REQUEST);
        return fields;
    }

    private void rejected(Map<String, Object> fields, long now) {
        try {
            CommandFields.validate(fields, now);
            fail("Accepted invalid command: " + fields);
        } catch (IllegalArgumentException expected) {
        }
    }

    private void replacementRejected(String field, Object value) {
        Map<String, Object> fields = deploy();
        fields.put(field, value);
        rejected(fields, 1000);
    }

    @Test
    public void bothCommandsAcceptOnlyTheirCompleteWireShape() {
        CommandFields.validate(deploy(), 1000);
        CommandFields.validate(stop(), 1000);
        for (String field : deploy().keySet()) {
            Map<String, Object> fields = deploy();
            fields.remove(field);
            rejected(fields, 1000);
        }
        for (String field : stop().keySet()) {
            Map<String, Object> fields = stop();
            fields.remove(field);
            rejected(fields, 1000);
        }
        Map<String, Object> wrongAction = stop();
        wrongAction.put("file", "artifact-" + DIGEST + ".dexs");
        rejected(wrongAction, 1000);
        Map<String, Object> irrelevant = deploy();
        irrelevant.put("sessionId", REQUEST);
        rejected(irrelevant, 1000);
    }

    @Test
    public void numericWireTypesMustMatchInsteadOfUsingBundleGetterFallbacks() {
        replacementRejected("generation", 1);
        replacementRejected("deadline", 16000);
        replacementRejected("protocol", 1L);
        replacementRejected("size", 1L);
        replacementRejected("sdk", 1L);
        replacementRejected("action", 1);
        replacementRejected("instance", 1L);
    }

    @Test
    public void onlyPrimitiveProtocolValuesAndKnownFieldsAreAccepted() {
        for (Object invalid : Arrays.asList(null, true, 1.0, new byte[] {1}, new HashMap<>(), new Object())) {
            replacementRejected("size", invalid);
        }
        Map<String, Object> fields = deploy();
        fields.put("unknown", "hello");
        rejected(fields, 1000);
        fields.put("another", "value");
        rejected(fields, 1000);
        rejected(null, 1000);
    }

    @Test
    public void deadlineBoundsIncludeBothEdgesWithoutLongOverflow() {
        Map<String, Object> fields = deploy();
        fields.put("deadline", 1000L);
        CommandFields.validate(fields, 1000);
        fields.put("deadline", 31000L);
        CommandFields.validate(fields, 1000);
        fields.put("deadline", 999L);
        rejected(fields, 1000);
        fields.put("deadline", 31001L);
        rejected(fields, 1000);
        fields.put("deadline", Long.MAX_VALUE);
        CommandFields.validate(fields, Long.MAX_VALUE - 1000);
        rejected(fields, Long.MAX_VALUE - 30001);
        fields.put("deadline", Long.MIN_VALUE);
        rejected(fields, Long.MAX_VALUE - 1);
        rejected(deploy(), -1);
    }

    @Test
    public void generationAndArtifactBoundsAreExact() {
        replacementRejected("generation", 0L);
        replacementRejected("generation", -1L);
        replacementRejected("size", 0);
        replacementRejected("size", ControlProtocol.MAX_UPLOAD + 1);
        replacementRejected("sdk", 2);
        replacementRejected("protocol", 2);
        Map<String, Object> fields = deploy();
        fields.put("size", ControlProtocol.MAX_UPLOAD);
        fields.put("generation", Long.MAX_VALUE);
        CommandFields.validate(fields, 1000);
    }

    @Test
    public void sourceNameIsBoundToDigestAndCannotEscapeRemoteDirectory() {
        replacementRejected("file", "../" + DIGEST);
        replacementRejected("file", "artifact-" + DIGEST + ".dexs/other");
        replacementRejected("file", "artifact-" + String.join("", Collections.nCopies(64, "b")) + ".dexs");
        replacementRejected("sha256", DIGEST.toUpperCase(Locale.ROOT));
        replacementRejected("sha256", DIGEST.substring(1));
        replacementRejected("sha256", String.join("", Collections.nCopies(64, "x")));
    }

    @Test
    public void identifiersAndStringLimitsRejectAmbiguousOrOversizedValues() {
        replacementRejected("instance", INSTANCE.toUpperCase(Locale.ROOT));
        replacementRejected("requestId", "not-a-token");
        replacementRejected("scriptId", "script:id");
        replacementRejected("scriptId", String.join("", Collections.nCopies(81, "x")));
        replacementRejected("action", "deploy");
        replacementRejected("action", String.join("", Collections.nCopies(161, "x")));
        Map<String, Object> fields = stop();
        fields.put("sessionId", "");
        rejected(fields, 1000);
    }

    @Test
    public void canonicalFingerprintIgnoresInsertionOrderButDetectsChanges() {
        Map<String, Object> original = deploy();
        Map<String, Object> reordered = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(original.keySet());
        Collections.reverse(keys);
        for (String key : keys) reordered.put(key, original.get(key));
        assertEquals(CommandFields.fingerprint(original), CommandFields.fingerprint(reordered));
        for (String key : original.keySet()) {
            Map<String, Object> changed = new LinkedHashMap<>(original);
            changed.put(key, original.get(key).toString() + "x");
            assertNotEquals(
                    "Missed changed field " + key,
                    CommandFields.fingerprint(original),
                    CommandFields.fingerprint(changed));
        }
    }

    @Test
    public void fingerprintHasNoTypeOrDelimiterCollisions() {
        Map<String, Object> integer = Collections.singletonMap("value", 1);
        Map<String, Object> longValue = Collections.singletonMap("value", 1L);
        Map<String, Object> string = Collections.singletonMap("value", "1");
        assertNotEquals(CommandFields.fingerprint(integer), CommandFields.fingerprint(longValue));
        assertNotEquals(CommandFields.fingerprint(integer), CommandFields.fingerprint(string));
        Map<String, Object> embedded = Collections.singletonMap("a", "x\nb=y");
        Map<String, Object> split = new LinkedHashMap<>();
        split.put("a", "x");
        split.put("b", "y");
        assertNotEquals(CommandFields.fingerprint(embedded), CommandFields.fingerprint(split));
    }
}
