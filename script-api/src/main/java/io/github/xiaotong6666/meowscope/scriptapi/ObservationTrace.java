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

package io.github.xiaotong6666.meowscope.scriptapi;

import java.lang.reflect.Executable;

/** Bounded Java/JNI method observation. It cannot replace arguments/results or call the original twice. */
public interface ObservationTrace extends AutoCloseable {
    /** Null means this exact executable can be observed. Uses the same policy as observe(). */
    String rejectionReason(Executable executable);

    ScriptHook observe(Executable executable, String id);

    /** Record this method only while the calling thread has a window opened by this trace. */
    default ScriptHook observeInWindow(Executable executable, String id) {
        throw new UnsupportedOperationException("Window-filtered observation unavailable");
    }

    ObservationWindow window(String label);
    /** Reference identity assigned by this trace, not identityHashCode; zero means null/capacity exhausted. */
    long objectId(Object object);

    void note(String label, Object subject, String detail);

    ObservationPage read(long cursor, int limit);

    @Override
    void close();
}
