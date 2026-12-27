package io.github.xiaotong6666.meowscope.secondary;

import android.app.AppComponentFactory;
import android.content.pm.ApplicationInfo;

@android.annotation.TargetApi(28)
public final class PhaseFactory extends AppComponentFactory {
    public PhaseFactory() {
        PhaseProbe.mark("factory-constructor");
    }

    @Override
    @android.annotation.TargetApi(29)
    public ClassLoader instantiateClassLoader(ClassLoader loader, ApplicationInfo info) {
        PhaseProbe.mark("factory-loader");
        return super.instantiateClassLoader(loader, info);
    }
}
