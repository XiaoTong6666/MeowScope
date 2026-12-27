package io.github.xiaotong6666.meowscope.testtarget;

public final class RuntimeProbe {
    public static volatile String session;
    public static volatile String process;
    public static volatile String lspSession;

    public static void record(String sessionId, String processName) {
        process = processName;
        session = sessionId;
    }

    public static void markLsp(String sessionId) {
        lspSession = sessionId;
    }

    private RuntimeProbe() {}
}
