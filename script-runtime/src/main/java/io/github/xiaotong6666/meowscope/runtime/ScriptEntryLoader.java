package io.github.xiaotong6666.meowscope.runtime;

import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import java.lang.reflect.Modifier;

public final class ScriptEntryLoader {
    public DynamicScript load(ClassLoader loader, String name) throws Exception {
        if (name == null || !name.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
            throw new IllegalArgumentException("Invalid entry class");
        Class<?> entry = Class.forName(name, false, loader);
        if (entry.getClassLoader() != loader
                || !DynamicScript.class.isAssignableFrom(entry)
                || !Modifier.isPublic(entry.getModifiers())
                || Modifier.isAbstract(entry.getModifiers()))
            throw new IllegalArgumentException("Entry must be a public script supplied by this DEX");
        return (DynamicScript) entry.getConstructor().newInstance();
    }
}
