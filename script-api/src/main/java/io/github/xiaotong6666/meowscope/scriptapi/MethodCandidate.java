package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.*;

/** Detached metadata only: no MethodData, Bridge, native token, Class, Method or ClassLoader. */
public final class MethodCandidate {
    private final String descriptor, declaringClass, name, returnType, rejection;
    private final List<String> parameters;
    private final int modifiers;
    private final LookupSource source;

    public MethodCandidate(
            String descriptor,
            String declaringClass,
            String name,
            List<String> parameters,
            String returnType,
            int modifiers,
            LookupSource source,
            String rejection) {
        this.descriptor = Objects.requireNonNull(descriptor);
        this.declaringClass = Objects.requireNonNull(declaringClass);
        this.name = Objects.requireNonNull(name);
        this.parameters = Collections.unmodifiableList(new ArrayList<>(parameters));
        this.returnType = Objects.requireNonNull(returnType);
        this.modifiers = modifiers;
        this.source = Objects.requireNonNull(source);
        this.rejection = rejection;
    }

    public String descriptor() {
        return descriptor;
    }

    public String declaringClass() {
        return declaringClass;
    }

    public String name() {
        return name;
    }

    public List<String> parameters() {
        return parameters;
    }

    public String returnType() {
        return returnType;
    }

    public int modifiers() {
        return modifiers;
    }

    public LookupSource source() {
        return source;
    }

    public String rejectionReason() {
        return rejection;
    }
}
