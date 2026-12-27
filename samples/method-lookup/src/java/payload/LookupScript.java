package payload;
import io.github.xiaotong6666.meowscope.scriptapi.*;
public final class LookupScript implements DynamicScript {
    public void onStart(ScriptContext context) throws Exception {
        if (context.scriptId().equals("main")) {
            context.hookUnique(MethodQuery.dex().usingStrings("MEOWSCOPE_LOOKUP_UNIQUE_TARGET").build(), "located",
                chain -> "g" + context.generation() + "[" + chain.proceed() + "]");
        }
        context.log("LOOKUP_LOOKUP_STARTED");
    }
}
