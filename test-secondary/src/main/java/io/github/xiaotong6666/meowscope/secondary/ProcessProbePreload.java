package io.github.xiaotong6666.meowscope.secondary;

import android.app.ZygotePreload;
import android.content.pm.ApplicationInfo;

/** No workers or IPC are started in the parent. Children expose these inherited preload facts. */
@android.annotation.TargetApi(29)
public final class ProcessProbePreload implements ZygotePreload {
    @Override
    public void doPreload(ApplicationInfo info) {
        ProcessProbeIdentity.preloadPid = android.os.Process.myPid();
        ProcessProbeIdentity.preloadUid = android.os.Process.myUid();
        try (java.io.BufferedReader input = new java.io.BufferedReader(new java.io.FileReader("/proc/self/stat"))) {
            String stat = input.readLine();
            ProcessProbeIdentity.preloadStartTicks =
                    Long.parseLong(stat.substring(stat.lastIndexOf(") ") + 2).split(" ")[19]);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Parent fixture birth identity unavailable", failure);
        }
    }
}
