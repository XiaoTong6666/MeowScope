package io.github.xiaotong6666.meowscope.scriptapi;
/** A generation- and revision-bound token. Closing a superseded token is harmless. */
public interface ScriptHook extends AutoCloseable {
    String id();

    boolean isActive();

    @Override
    void close();
}
