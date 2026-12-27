package io.github.xiaotong6666.meowscope.runtime;

public final class ReservedLookupFixture {
    public static String unsafe(String value) {
        return "MEOWSCOPE_LOOKUP_RESERVED".concat(value);
    }
}
