package io.github.xiaotong6666.meowscope.scriptapi;

/** Thread-confined nesting scope. Close in finally/on the opening thread. Session stop also revokes it. */
public interface ObservationWindow extends AutoCloseable {
    long id();

    @Override
    void close();
}
