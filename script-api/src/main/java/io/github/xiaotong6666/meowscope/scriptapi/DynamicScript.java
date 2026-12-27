package io.github.xiaotong6666.meowscope.scriptapi;

public interface DynamicScript {
    void onStart(ScriptContext context) throws Exception;

    default void onStop(ScriptContext context) throws Exception {}
}
