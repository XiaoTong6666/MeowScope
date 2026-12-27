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
