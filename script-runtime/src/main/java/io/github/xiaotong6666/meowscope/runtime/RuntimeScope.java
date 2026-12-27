package io.github.xiaotong6666.meowscope.runtime;

/** Thread-confined runtime suppression. Its bootstrap primitives are protected by HookTargetPolicy. */
public final class RuntimeScope {
    private static final class State {
        int internal;
        int owners;
        Frame frames;
    }

    private static final ThreadLocal<State> LOCAL = ThreadLocal.withInitial(State::new);

    public static final class Internal implements AutoCloseable {
        private final State state;
        private final int previous;
        private final Thread thread = Thread.currentThread();
        private boolean closed;

        private Internal(State state) {
            this.state = state;
            previous = state.internal;
            state.internal++;
            state.owners++;
        }

        @Override
        public void close() {
            if (Thread.currentThread() != thread)
                throw new IllegalStateException("Runtime scope belongs to another thread");
            if (!closed) {
                state.internal = previous;
                state.owners--;
                release(state);
                closed = true;
            }
        }
    }

    static final class Frame implements AutoCloseable {
        final State state;
        final String key;
        final Frame previous;

        Frame(State state, String key) {
            this.state = state;
            this.key = key;
            previous = state.frames;
            state.frames = this;
        }

        @Override
        public void close() {
            state.frames = previous;
            release(state);
        }
    }

    @FunctionalInterface
    interface UserCall<T> {
        T run() throws Throwable;
    }

    public static Internal internal() {
        return new Internal(LOCAL.get());
    }

    static boolean suppressed(String key) {
        State state = LOCAL.get();
        try {
            if (state.internal != 0) return true;
            for (Frame frame = state.frames; frame != null; frame = frame.previous)
                if (frame.key.equals(key)) return true;
            return false;
        } finally {
            release(state);
        }
    }

    static Frame callback(String key) {
        return new Frame(LOCAL.get(), key);
    }

    static <T> T user(UserCall<T> call) throws Throwable {
        State state = LOCAL.get();
        int previous = state.internal;
        state.owners++;
        state.internal = 0;
        try {
            return call.run();
        } finally {
            state.internal = previous;
            state.owners--;
            release(state);
        }
    }

    private static void release(State state) {
        if (state.owners == 0 && state.frames == null) LOCAL.remove();
    }

    private RuntimeScope() {}
}
