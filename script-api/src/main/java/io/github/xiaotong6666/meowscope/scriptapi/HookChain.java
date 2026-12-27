package io.github.xiaotong6666.meowscope.scriptapi;

import java.lang.reflect.Executable;
import java.util.List;

/** Call-scoped, thread-confined. Each chain may proceed at most once, including exceptional returns. */
public interface HookChain {
    Executable executable();

    Object thisObject();

    List<Object> arguments();

    Object proceed() throws Throwable;

    Object proceed(Object[] arguments) throws Throwable;

    Object proceedWith(Object receiver, Object[] arguments) throws Throwable;
}
