package payload;
import io.github.xiaotong6666.meowscope.scriptapi.*;
public final class ControlScript implements DynamicScript {
    public void onStart(ScriptContext context) throws Exception {
        if (context.scriptId().equals("deployment-block")) {
            Class<?> probe=context.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
            ((java.util.concurrent.CountDownLatch)probe.getField("startEntered").get(null)).countDown();
            ((java.util.concurrent.CountDownLatch)probe.getField("startRelease").get(null)).await();
        }
        context.onClose(() -> context.log("DEPLOYMENT_RESOURCE_CLOSED"));
        if (context.scriptId().equals("deployment-explosive")) throw new ExplosiveException();
        if (context.scriptId().equals("deployment-bundle")) {
            context.hook(android.os.Bundle.class.getMethod("getString",String.class),"bundle",chain ->
                "code".equals(chain.arguments().get(0))?"USER_BUNDLE_HOOK":chain.proceed());
            return;
        }
        if(context.scriptId().equals("deployment-fail") && context.generation()==2) {
            Class<?> probe=context.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe");
            if(Boolean.TRUE.equals(probe.getField("delayFailure").get(null))) {
                ((java.util.concurrent.CountDownLatch)probe.getField("startEntered").get(null)).countDown();
                ((java.util.concurrent.CountDownLatch)probe.getField("startRelease").get(null)).await();
            }
            throw new IllegalStateException("DEPLOYMENT intentional start failure");
        }
        context.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(),"value",chain -> "g"+context.generation()+"["+chain.proceed()+"]");
        context.log("DEPLOYMENT_ENTRY_STARTED");
    }
    private static final class ExplosiveException extends Exception {
        @Override public String toString() { throw new AssertionError("Script exception diagnostics executed"); }
        @Override public String getMessage() { throw new AssertionError("Script exception message executed"); }
    }
    public void onStop(ScriptContext context) { context.log("DEPLOYMENT_STOP"); }
}
