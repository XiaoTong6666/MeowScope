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

package io.github.xiaotong6666.meowscope.fixtures;

import static org.junit.Assert.*;

import io.github.xiaotong6666.meowscope.lookup.*;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.Modifier;
import java.util.*;
import org.junit.Test;

public class ReflectionLookupTest {
    public static final class Subject {
        public static String value(String value) {
            return value;
        }

        public static String value(int[] value) {
            return "array";
        }

        public String instance() {
            return "instance";
        }
    }

    private final DexKitLookupEngine engine = new DexKitLookupEngine(new DexKitNativeLoader(null));
    private final ScriptTarget target =
            new ScriptTarget("fixture", "fixture", getClass().getClassLoader());

    @Test
    public void exactOverloadAndResolutionNeedNoNativeBridge() throws Exception {
        var result = engine.find(
                MethodQuery.reflection(Subject.class.getName())
                        .name("value")
                        .parameters("int[]")
                        .returns("java.lang.String")
                        .requireModifiers(Modifier.PUBLIC | Modifier.STATIC)
                        .build(),
                target);
        assertEquals(MethodSearchResult.Status.UNIQUE, result.status());
        assertEquals(int[].class, engine.resolve(result.requireUnique(), target).getParameterTypes()[0]);
        assertEquals("EzXHelper", result.requireUnique().source().engine());
        assertEquals(0, engine.diagnostics().opened);
        assertNull(engine.diagnostics().nativeLibrary);
    }

    @Test
    public void zeroAmbiguityAndPolicyAreExplicit() throws Exception {
        assertEquals(
                MethodSearchResult.Status.NOT_FOUND,
                engine.find(MethodQuery.reflection("fixture.Absent").build(), target)
                        .status());
        var many = engine.find(
                MethodQuery.reflection(Subject.class.getName()).name("value").build(), target);
        assertEquals(2, many.candidateCount());
        try {
            many.requireUnique();
            fail();
        } catch (LookupException e) {
            assertEquals(LookupException.Code.AMBIGUOUS, e.code());
        }
        var denied = engine.find(
                MethodQuery.reflection("java.lang.ThreadLocal")
                        .name("get")
                        .parameters()
                        .build(),
                target);
        assertEquals(MethodSearchResult.Status.UNSUPPORTED_TARGET, denied.status());
        assertNotNull(denied.candidates().get(0).rejectionReason());
    }

    @Test
    public void resultLimitNeverBecomesFalseUnique() throws Exception {
        try {
            engine.find(
                    MethodQuery.reflection(Subject.class.getName())
                            .name("value")
                            .limit(1)
                            .build(),
                    target);
            fail();
        } catch (LookupException e) {
            assertEquals(LookupException.Code.RESULT_LIMIT, e.code());
        }
    }

    @Test
    public void forbiddenModifiersAreApplied() throws Exception {
        var result = engine.find(
                MethodQuery.reflection(Subject.class.getName())
                        .forbidModifiers(Modifier.STATIC)
                        .build(),
                target);
        assertEquals("instance", result.requireUnique().name());
    }

    @Test
    public void explicitTargetLoaderDoesNotFallbackToModule() throws Exception {
        var isolated = new ScriptTarget("fixture", "fixture", new ClassLoader(null) {});
        assertEquals(
                MethodSearchResult.Status.NOT_FOUND,
                engine.find(MethodQuery.reflection(Subject.class.getName()).build(), isolated)
                        .status());
    }

    @Test
    public void unavailableSourcesFailBeforeNativeLoad() throws Exception {
        for (var input : Arrays.asList(
                target,
                new ScriptTarget(
                        "fixture", "fixture", getClass().getClassLoader(), Collections.singletonList("/absent.apk")))) {
            try {
                engine.find(MethodQuery.dex().build(), input);
                fail();
            } catch (LookupException e) {
                assertEquals(LookupException.Code.SOURCE_UNAVAILABLE, e.code());
            }
        }
        assertNull(engine.diagnostics().nativeLibrary);
    }

    @Test
    public void queryAndMetadataAreDefensivelyCopied() throws Exception {
        String[] params = {"java.lang.String"};
        var builder = MethodQuery.reflection(Subject.class.getName()).parameters(params);
        MethodQuery q = builder.build();
        params[0] = "int";
        builder.parameters("int");
        assertEquals(Collections.singletonList("java.lang.String"), q.parameters());
        var result = engine.find(
                MethodQuery.reflection(Subject.class.getName()).name("instance").build(), target);
        try {
            result.candidates().clear();
            fail();
        } catch (UnsupportedOperationException expected) {
        }
        try {
            result.sources().clear();
            fail();
        } catch (UnsupportedOperationException expected) {
        }
        try {
            result.requireUnique().parameters().add("int");
            fail();
        } catch (UnsupportedOperationException expected) {
        }
    }

    @Test
    public void invalidQueryCombinationsFailEarly() {
        for (Runnable action : Arrays.<Runnable>asList(
                () -> MethodQuery.dex().declaringClass("a.B").packagePrefix("a").build(),
                () -> MethodQuery.reflection("a.B").usingStrings("marker").build(),
                () -> MethodQuery.dex().limit(0),
                () -> MethodQuery.dex().parameters("void"),
                () -> MethodQuery.dex().returns("void[]"),
                () -> MethodQuery.dex()
                        .requireModifiers(Modifier.STATIC)
                        .forbidModifiers(Modifier.STATIC)
                        .build())) {
            try {
                action.run();
                fail();
            } catch (IllegalArgumentException expected) {
            }
        }
    }
}
