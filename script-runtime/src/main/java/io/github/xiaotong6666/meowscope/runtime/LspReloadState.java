package io.github.xiaotong6666.meowscope.runtime;

import android.os.Bundle;
import java.util.*;

/** Bounded diagnostic for old-generation references, including script loaders below the module loader. */
public final class LspReloadState {
    private LspReloadState() {}

    public static void validate(Object state, ClassLoader retiringLoader) {
        scan(state, retiringLoader, new IdentityHashMap<>(), 0);
    }

    private static void scan(Object value, ClassLoader retiring, IdentityHashMap<Object, Boolean> seen, int depth) {
        if (value == null || seen.put(value, Boolean.TRUE) != null) return;
        if (depth > 32 || seen.size() > 4096)
            throw new IllegalArgumentException("Reload state exceeds inspection bounds");
        Class<?> type = value instanceof Class<?> represented ? represented : value.getClass();
        while (type.isArray()) type = type.getComponentType();
        ClassLoader loader = value instanceof ClassLoader declared ? declared : type.getClassLoader();
        for (; loader != null; loader = loader.getParent())
            if (loader == retiring) throw new IllegalArgumentException("Reload state retains a retiring ClassLoader");
        if (value instanceof Object[] array) {
            for (Object item : array) scan(item, retiring, seen, depth + 1);
        } else if (value instanceof Bundle bundle) {
            for (String key : bundle.keySet()) scan(bundle.get(key), retiring, seen, depth + 1);
        } else if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                scan(entry.getKey(), retiring, seen, depth + 1);
                scan(entry.getValue(), retiring, seen, depth + 1);
            }
        } else if (value instanceof Collection<?> collection) {
            for (Object item : collection) scan(item, retiring, seen, depth + 1);
        }
    }
}
