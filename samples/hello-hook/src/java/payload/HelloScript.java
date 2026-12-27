package payload;
import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
public final class HelloScript implements DynamicScript {
    public void onStart(ScriptContext context) throws Exception {
        String expected = "io.github.xiaotong6666.meowscope.testtarget";
        if (!expected.equals(context.target().packageName())) throw new IllegalStateException("Wrong target package");
        Class<?> probe = context.findClass(expected + ".RuntimeProbe");
        if (probe.getClassLoader() != context.target().classLoader()) throw new IllegalStateException("Wrong target ClassLoader");
        context.log("HELLO_RUNTIME package=" + context.target().packageName() + " loader=" + probe.getClassLoader());
        probe.getMethod("record", String.class, String.class).invoke(null, context.sessionId(), context.target().processName());
    }
}
