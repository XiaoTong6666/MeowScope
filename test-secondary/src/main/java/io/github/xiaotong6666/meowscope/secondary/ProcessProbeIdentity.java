package io.github.xiaotong6666.meowscope.secondary;

/** Kept separate so API 27 processes never resolve the API 29 ZygotePreload interface. */
final class ProcessProbeIdentity {
    static int preloadPid, preloadUid;
    static long preloadStartTicks;

    private ProcessProbeIdentity() {}
}
