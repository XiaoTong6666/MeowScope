package io.github.xiaotong6666.meowscope.testtarget;

import java.util.concurrent.Callable;

public final class MethodLookupProbe {
    public static volatile Callable<String> bridge;

    public static String a(String value) {
        return "MEOWSCOPE_LOOKUP_UNIQUE_TARGET".concat(value);
    }

    public static String b(String value) {
        return "MEOWSCOPE_LOOKUP_AMBIGUOUS".concat(value);
    }

    public static String c(String value) {
        return "MEOWSCOPE_LOOKUP_AMBIGUOUS".concat(value);
    }

    public static String overload(String value) {
        return value;
    }

    public static String overload(int[] value) {
        return "array:" + value.length;
    }
}
