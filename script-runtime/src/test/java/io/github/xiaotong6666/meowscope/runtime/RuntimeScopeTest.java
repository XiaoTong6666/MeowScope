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

package io.github.xiaotong6666.meowscope.runtime;

import static org.junit.Assert.*;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class RuntimeScopeTest {
    @Test
    public void outerScopeSurvivesNestedUserWorkAndReleasesThreadLocalState() throws Throwable {
        var field = RuntimeScope.class.getDeclaredField("LOCAL");
        field.setAccessible(true);
        ThreadLocal<?> local = (ThreadLocal<?>) field.get(null);
        Object owned;
        try (var internal = RuntimeScope.internal()) {
            owned = local.get();
            RuntimeScope.user(() -> {
                try (var nested = RuntimeScope.internal()) {
                    assertTrue(RuntimeScope.suppressed("test"));
                }
                assertFalse(RuntimeScope.suppressed("test"));
                assertSame(owned, local.get());
                return null;
            });
            assertTrue(RuntimeScope.suppressed("test"));
        }
        assertNotSame(owned, local.get());
        local.remove();
    }

    @Test
    public void nestedInternalAndExceptionalUserCallsRestoreScopes() throws Throwable {
        assertFalse(RuntimeScope.suppressed("k"));
        try (var first = RuntimeScope.internal()) {
            assertTrue(RuntimeScope.suppressed("k"));
            try (var second = RuntimeScope.internal()) {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> RuntimeScope.user(() -> {
                            assertFalse(RuntimeScope.suppressed("k"));
                            throw new IllegalArgumentException("fixture");
                        }));
                assertTrue(RuntimeScope.suppressed("k"));
            }
            assertTrue(RuntimeScope.suppressed("k"));
        }
        assertFalse(RuntimeScope.suppressed("k"));
    }

    @Test
    public void activeFramesArePerKeyAndPerThreadAndRetainedAcrossUserBoundary() throws Throwable {
        try (var frame = RuntimeScope.callback("script:one")) {
            assertTrue(RuntimeScope.suppressed("script:one"));
            assertFalse(RuntimeScope.suppressed("script:two"));
            try (var internal = RuntimeScope.internal()) {
                RuntimeScope.user(() -> {
                    assertTrue(RuntimeScope.suppressed("script:one"));
                    assertFalse(RuntimeScope.suppressed("script:two"));
                    return null;
                });
            }
            AtomicBoolean otherThread = new AtomicBoolean(true);
            Thread thread = new Thread(() -> otherThread.set(RuntimeScope.suppressed("script:one")));
            thread.start();
            thread.join(5000);
            assertFalse(thread.isAlive());
            assertFalse(otherThread.get());
        }
        assertFalse(RuntimeScope.suppressed("script:one"));
    }

    @Test
    public void inheritedBootDeclarationIsWhatPolicyValidates() throws Exception {
        class AppThreadLocal extends ThreadLocal<Object> {}
        class AppFile extends java.io.File {
            AppFile() {
                super(".");
            }
        }
        assertEquals(ThreadLocal.class, AppThreadLocal.class.getMethod("get").getDeclaringClass());
        assertNotNull(HookTargetPolicy.rejectionReason(
                AppThreadLocal.class.getMethod("get"), getClass().getClassLoader()));
        assertEquals(java.io.File.class, AppFile.class.getMethod("exists").getDeclaringClass());
        assertNull(HookTargetPolicy.rejectionReason(
                AppFile.class.getMethod("exists"), getClass().getClassLoader()));
    }

    @Test
    public void sharedParentApplicationDeclarationRemainsAvailable() throws Exception {
        var method = io.github.xiaotong6666.meowscope.fixtures.HookSubject.class.getMethod("value", String.class);
        ClassLoader target = new ClassLoader(method.getDeclaringClass().getClassLoader()) {};
        assertNull(HookTargetPolicy.rejectionReason(method, target));
    }

    @Test
    public void runtimePrivateLoaderCannotBeHookedViaUnreservedClassName() throws Exception {
        var method = io.github.xiaotong6666.meowscope.fixtures.HookSubject.class.getMethod("value", String.class);
        ClassLoader isolatedTarget = new ClassLoader(null) {};
        assertTrue(HookTargetPolicy.rejectionReason(method, isolatedTarget).contains("ClassLoader"));
    }
}
