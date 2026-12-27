package scripts

import android.os.Build
import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript
import io.github.xiaotong6666.meowscope.scriptapi.ScriptContext

class Main : DynamicScript {
    override fun onStart(context: ScriptContext) {
        check(computeAnswer() == 42)
        context.log("Kotlin:42:API${Build.VERSION.SDK_INT}")
        context.onClose { context.log("closed") }
    }

    override fun onStop(context: ScriptContext) {
        context.log("stopped")
    }
}
