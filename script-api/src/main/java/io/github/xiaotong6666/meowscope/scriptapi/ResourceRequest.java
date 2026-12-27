package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.Objects;

/** A readiness dependency, independent of whether a script was deployed live or at startup. */
public final class ResourceRequest {
    public enum Kind {
        APPLICATION,
        CLASS,
        LIBRARY
    }

    public final Kind kind;
    public final String name;

    private ResourceRequest(Kind kind, String name) {
        this.kind = kind;
        this.name = name;
    }

    /** Value is the target Application Context, exposed as Object to keep the SDK Android-independent. */
    public static ResourceRequest application() {
        return new ResourceRequest(Kind.APPLICATION, "");
    }

    /** Value is a Class resolved without initialization through the target ClassLoader. */
    public static ResourceRequest classNamed(String name) {
        Objects.requireNonNull(name);
        if (name.length() > 255 || !name.matches("[A-Za-z_$][A-Za-z0-9_$.]*"))
            throw new IllegalArgumentException("Invalid class name");
        return new ResourceRequest(Kind.CLASS, name);
    }

    /** Value is the requested basename; readiness does not promise constructor/first-call interception. */
    public static ResourceRequest library(String name) {
        Objects.requireNonNull(name);
        if (name.length() > 160 || !name.matches("lib[A-Za-z0-9_.+-]+\\.so"))
            throw new IllegalArgumentException("Invalid library basename");
        return new ResourceRequest(Kind.LIBRARY, name);
    }
}
