package payload;

import io.github.libxposed.api.XposedInterface;
import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;
import java.lang.reflect.Method;

public final class NativeScript implements DynamicScript {
    static { System.loadLibrary("meowscope_lsp_fixture"); }
    private static native int nativeReady();
    private static native int nativeStop();
    private static native int nativeRestored();

    public void onStart(ScriptContext context) throws Exception {
        try { verify(context); }
        catch (Exception | Error failure) { android.util.Log.e("meowscope-integration-fixture", "LSP fixture start", failure); throw failure; }
    }

    private void verify(ScriptContext context) throws Exception {
        if (nativeReady() != 2) throw new IllegalStateException("Real LSP native_init/JNI/load callback missing");
        JavaApiChecks.verify(context);
        XposedInterface lsp = context.lsp();
        if (lsp.getApiVersion() < 102 || lsp.getFrameworkName().isEmpty()) throw new IllegalStateException("LSP Java API unavailable");
        Method method = context.findClass("io.github.xiaotong6666.meowscope.testtarget.DeploymentProbe").getDeclaredMethod("value", String.class);
        var first = lsp.hook(method).setPriority(73).setId("meowscope-integration-raw")
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(chain -> chain.proceed(new Object[]{"first"}) + ":raw");
        var handle = first.replaceHook(chain -> chain.proceed() + ":lsp");
        context.onClose(handle::unhook);
        if (!"meowscope-integration-raw".equals(handle.getId()) || !method.equals(handle.getExecutable())) throw new IllegalStateException("LSP handle metadata");
        // Diagnose an upstream framework packaging defect without disguising it as API success.
        try {
            var invoker = lsp.getInvoker(method);
            if (!"MEOWSCOPE_DEPLOYMENT_TARGETx".equals(invoker.setType(XposedInterface.Invoker.Type.ORIGIN).invoke(null,"x"))) throw new IllegalStateException("Original invoker");
            if (!"MEOWSCOPE_DEPLOYMENT_TARGETx:lsp".equals(invoker.setType(XposedInterface.Invoker.Type.Chain.FULL).invoke(null,"x"))) throw new IllegalStateException("Chain invoker");
            context.log("LSP_INVOKER_PASS");
        } catch (NoClassDefFoundError brokenFramework) {
            if (brokenFramework.getMessage() == null || !brokenFramework.getMessage().contains("RecordTag")) throw brokenFramework;
            context.log("LSP_INVOKER_BLOCKED_FRAMEWORK_RECORD_TAG");
        }
        if (lsp.getModuleApplicationInfo() == null || lsp.listRemoteFiles() == null
                || lsp.getRemotePreferences("native").getAll() == null) throw new IllegalStateException("LSP module resources");
        context.onClose(() -> {
            int result = nativeStop();
            context.log("LSP_NATIVE_UNHOOK_RETURN=" + result);
            if (nativeRestored() != 1) throw new IllegalStateException("LSP native function was not restored: " + result);
        });
        context.log("LSP_NATIVE_READY api=" + nativeReady() + " java=" + lsp.getApiVersion());
    }
}
