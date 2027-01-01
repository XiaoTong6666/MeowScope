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

import java.util.*;
import org.junit.Test;

public class LspReloadStateTest {
    @Test
    public void neutralNestedStateAndCyclesDoNotNeedModuleObjects() {
        List<Object> state = new ArrayList<>();
        state.add(Map.of("proof", new Object[] {"text", 42L, new byte[] {1, 2}}));
        state.add(state);
        LspReloadState.validate(state, getClass().getClassLoader());
    }

    @Test
    public void deeplyNestedOldObjectsAndClassTokensAreRejected() {
        for (Object old : List.of(this, getClass(), getClass().getClassLoader(), new LspReloadStateTest[0]))
            assertThrows(
                    IllegalArgumentException.class,
                    () -> LspReloadState.validate(
                            Map.of("state", List.of(new Object[] {old})),
                            getClass().getClassLoader()));
    }

    @Test
    public void stateGraphInspectionHasFiniteBounds() {
        Object state = "end";
        for (int i = 0; i < 40; i++) state = new Object[] {state};
        Object nested = state;
        assertThrows(
                IllegalArgumentException.class,
                () -> LspReloadState.validate(nested, getClass().getClassLoader()));
    }
}
