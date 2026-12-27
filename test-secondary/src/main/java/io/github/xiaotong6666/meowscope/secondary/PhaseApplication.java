package io.github.xiaotong6666.meowscope.secondary;

import android.app.Application;
import android.content.Context;

public final class PhaseApplication extends Application {
    public PhaseApplication() {
        PhaseProbe.mark("application-constructor");
        SyscallProbe.early();
        System.loadLibrary("meowscope_startup_fixture");
        PhaseProbe.jni();
    }

    @Override
    protected void attachBaseContext(Context context) {
        PhaseProbe.mark("attach");
        super.attachBaseContext(context);
    }

    @Override
    public void onCreate() {
        PhaseProbe.mark("application-create");
        super.onCreate();
    }
}
