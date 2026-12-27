package io.github.xiaotong6666.meowscope.scriptapi;

import java.lang.reflect.Executable;

/** Bounded Java/JNI method observation. It cannot replace arguments/results or call the original twice. */
public interface ObservationTrace extends AutoCloseable {
    /** Null means this exact executable can be observed. Uses the same policy as observe(). */
    String rejectionReason(Executable executable);

    ScriptHook observe(Executable executable, String id);

    /** Record this method only while the calling thread has a window opened by this trace. */
    default ScriptHook observeInWindow(Executable executable, String id) {
        throw new UnsupportedOperationException("Window-filtered observation unavailable");
    }

    ObservationWindow window(String label);
    /** Reference identity assigned by this trace, not identityHashCode; zero means null/capacity exhausted. */
    long objectId(Object object);

    void note(String label, Object subject, String detail);

    ObservationPage read(long cursor, int limit);

    @Override
    void close();
}
