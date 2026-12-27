package io.github.xiaotong6666.meowscope.runtime;

import io.github.xiaotong6666.meowscope.scriptapi.HookChain;
import java.lang.reflect.Executable;
import java.util.List;

final class ScopedHookChain implements HookChain {
    private final HookChain delegate;
    private final Thread thread = Thread.currentThread();
    private boolean live = true;
    private boolean proceeded;

    ScopedHookChain(HookChain delegate) {
        this.delegate = delegate;
    }

    void finish() {
        live = false;
    }

    private void check() {
        if (Thread.currentThread() != thread || !live)
            throw new IllegalStateException("Hook chain is outside its call/thread");
    }

    private void proceeding() {
        try (RuntimeScope.Internal ignored = RuntimeScope.internal()) {
            check();
            if (proceeded) throw new IllegalStateException("Chain already proceeded");
            proceeded = true;
        }
    }

    public Executable executable() {
        check();
        return delegate.executable();
    }

    public Object thisObject() {
        check();
        return delegate.thisObject();
    }

    public List<Object> arguments() {
        check();
        return delegate.arguments();
    }

    public Object proceed() throws Throwable {
        proceeding();
        return delegate.proceed();
    }

    public Object proceed(Object[] arguments) throws Throwable {
        proceeding();
        return delegate.proceed(arguments);
    }

    public Object proceedWith(Object receiver, Object[] arguments) throws Throwable {
        proceeding();
        return delegate.proceedWith(receiver, arguments);
    }
}
