package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.Objects;

/** Diagnostic source snapshot. File metadata is not an authenticity guarantee. */
public final class LookupSource {
    private final String engine, version, location;
    private final long size, modified;

    public LookupSource(String engine, String version, String location, long size, long modified) {
        this.engine = Objects.requireNonNull(engine);
        this.version = Objects.requireNonNull(version);
        this.location = Objects.requireNonNull(location);
        this.size = size;
        this.modified = modified;
    }

    public String engine() {
        return engine;
    }

    public String version() {
        return version;
    }

    public String location() {
        return location;
    }

    public long size() {
        return size;
    }

    public long modified() {
        return modified;
    }
}
