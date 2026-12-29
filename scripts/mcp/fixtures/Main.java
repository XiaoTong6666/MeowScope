package scripts;

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext;

public final class Main implements DynamicScript {
    @Override
    public void onStart(ScriptContext context) throws Exception {
        if (!context.target().packageName().equals("io.github.xiaotong6666.meowscope.secondary")) {
            throw new IllegalArgumentException("Secondary fixture only");
        }
        var method = context.findClass("io.github.xiaotong6666.meowscope.secondary.Probe")
                .getDeclaredMethod("value", String.class);
        context.hook(method, "mcp-value", chain -> "mcp-java{" + chain.proceed() + "}");
        context.observations().observe(method, "mcp-observer");
        context.log("MCP_JAVA_STARTED");
    }

    @Override
    public void onStop(ScriptContext context) {
        context.log("MCP_JAVA_STOPPED");
    }
}
