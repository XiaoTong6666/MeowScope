package scripts

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext

class Main : DynamicScript {
    override fun onStart(context: ScriptContext) {
        check(context.target().packageName() == "io.github.xiaotong6666.meowscope.secondary")
        val method = context.findClass("io.github.xiaotong6666.meowscope.secondary.Probe")
            .getDeclaredMethod("value", String::class.java)
        context.hook(method, "mcp-value") { chain -> "mcp-kotlin{${chain.proceed()}}" }
        context.log("MCP_KOTLIN_STARTED")
    }

    override fun onStop(context: ScriptContext) {
        context.log("MCP_KOTLIN_STOPPED")
    }
}
