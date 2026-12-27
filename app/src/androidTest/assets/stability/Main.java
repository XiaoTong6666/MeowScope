package scripts;
import io.github.xiaotong6666.meowscope.scriptapi.*;
public final class Main implements DynamicScript {
    private Class<?> probe;
    private void event(String name) {
        try { probe.getMethod(name).invoke(null); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    private void hold(String kind) {
        try { probe.getMethod("hold", String.class).invoke(null, kind); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    public void onStart(ScriptContext c) throws Exception {
        probe = c.findClass("io.github.xiaotong6666.meowscope.secondary.StabilityProbe");
        probe.getMethod("register", ClassLoader.class).invoke(null, getClass().getClassLoader());
        c.onClose(() -> event("closed"));
        boolean hold = c.generation() == 1 && (Boolean)probe.getMethod("armed").invoke(null);
        if (hold) {
            c.execute(() -> hold("task"));
            c.execute(() -> event("queued"));
        }
        c.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(), "value", chain -> {
            String argument = (String)chain.arguments().get(0);
            if (argument.equals("throw")) throw new ScriptFailure();
            if (hold && argument.equals("hold")) hold("callback");
            return "g" + c.generation() + "[" + chain.proceed() + "]";
        });
        if (c.generation() == 9) throw new ScriptFailure();
    }
    public void onStop(ScriptContext c) { event("stopped"); }
    public static final class ScriptFailure extends RuntimeException {
        public String getMessage() { throw new AssertionError("Unsafe script diagnostics"); }
        public String toString() { throw new AssertionError("Unsafe script diagnostics"); }
    }
}
