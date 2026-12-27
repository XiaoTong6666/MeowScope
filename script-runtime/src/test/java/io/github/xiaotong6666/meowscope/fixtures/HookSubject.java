package io.github.xiaotong6666.meowscope.fixtures;

public final class HookSubject {
    public static String value(String arg) {
        return "original:" + arg;
    }

    public static String extra(String arg) {
        return "extra:" + arg;
    }
}
