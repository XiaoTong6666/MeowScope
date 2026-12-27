package payload;
import io.github.xiaotong6666.meowscope.scriptapi.*;
public final class ThrowingScript implements DynamicScript {
    public void onStart(ScriptContext context) { throw new IllegalStateException("fixture failure"); }
}
