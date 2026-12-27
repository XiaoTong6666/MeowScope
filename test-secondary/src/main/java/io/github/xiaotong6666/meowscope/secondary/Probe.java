package io.github.xiaotong6666.meowscope.secondary;
/** Separate APK/UID/loader. No meowscope runtime, script API, SDK or handshake bridge dependency. */
public final class Probe {
    public static String value(String input) {
        return "MEOWSCOPE_DEPLOYMENT_TARGET".concat(input);
    }
}
