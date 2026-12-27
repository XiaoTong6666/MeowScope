package io.github.xiaotong6666.meowscope.scriptapi;

/** Session-owned, one-shot readiness subscription. Closing prevents a callback not yet admitted. */
public interface ResourceSubscription extends AutoCloseable {
    boolean isPending();

    @Override
    void close();
}
