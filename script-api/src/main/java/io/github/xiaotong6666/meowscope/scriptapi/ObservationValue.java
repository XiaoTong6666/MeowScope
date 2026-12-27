package io.github.xiaotong6666.meowscope.scriptapi;

/** Immutable bounded summary. No target object, Class, Throwable or borrowed native pointer is retained. */
public final class ObservationValue {
    public final String type, text;
    public final long objectId;
    public final int length;
    public final boolean truncated;

    public ObservationValue(String type, String text, long objectId, int length, boolean truncated) {
        this.type = type;
        this.text = text;
        this.objectId = objectId;
        this.length = length;
        this.truncated = truncated;
    }
}
