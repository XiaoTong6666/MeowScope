package io.github.xiaotong6666.meowscope.testtarget;

public final class LspTestApplication extends android.app.Application {
    public LspTestApplication() {
        LspApiProbe.applicationConstructed = true;
    }
}
