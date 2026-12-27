package io.github.xiaotong6666.meowscope.scriptapi;

@FunctionalInterface
public interface HookCallback {
    Object intercept(HookChain chain) throws Throwable;
}
