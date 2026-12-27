package io.github.xiaotong6666.meowscope.testtarget;

import java.util.concurrent.Callable;

public final class DeploymentProbe {
    public static volatile boolean delayFailure;
    public static volatile java.util.concurrent.CountDownLatch
            startEntered = new java.util.concurrent.CountDownLatch(1),
            startRelease = new java.util.concurrent.CountDownLatch(1);
    public static volatile Callable<Boolean> unauthorized;

    public static String value(String input) {
        return "MEOWSCOPE_DEPLOYMENT_TARGET".concat(input);
    }
}
