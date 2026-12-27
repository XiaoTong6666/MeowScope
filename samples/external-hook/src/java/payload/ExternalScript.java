package payload;
import io.github.xiaotong6666.meowscope.scriptapi.*;
/** Built separately and deliberately never embedded in the controller APK. */
public final class ExternalScript implements DynamicScript {
    public void onStart(ScriptContext context) throws Exception {
        context.onClose(() -> context.log("DEPLOYMENT_EXTERNAL_CLOSED"));
        context.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_DEPLOYMENT_TARGET").build(),"external-value",chain -> "external-v"+context.generation()+"{"+chain.proceed()+"}");
        context.log("DEPLOYMENT_EXTERNAL_ENTRY");
    }
    public void onStop(ScriptContext context) { context.log("DEPLOYMENT_EXTERNAL_STOP"); }
}
