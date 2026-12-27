package io.github.xiaotong6666.meowscope.runtime;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;

/** Validate before returning to the framework, whose mismatch diagnostics may themselves use hooked APIs. */
final class HookResults {
    static Object validate(Executable executable, Object value) {
        if (!(executable instanceof Method)) return null;
        Class<?> type = ((Method) executable).getReturnType();
        if (type == void.class) return null;
        Class<?> expected = type;
        if (type == boolean.class) expected = Boolean.class;
        else if (type == byte.class) expected = Byte.class;
        else if (type == short.class) expected = Short.class;
        else if (type == char.class) expected = Character.class;
        else if (type == int.class) expected = Integer.class;
        else if (type == long.class) expected = Long.class;
        else if (type == float.class) expected = Float.class;
        else if (type == double.class) expected = Double.class;
        if (value == null ? type.isPrimitive() : !expected.isInstance(value))
            throw new IllegalArgumentException("Hook returned incompatible value for " + executable);
        return value;
    }

    private HookResults() {}
}
