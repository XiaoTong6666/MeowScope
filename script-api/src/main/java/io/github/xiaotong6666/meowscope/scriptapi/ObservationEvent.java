package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.*;

/** System.nanoTime is MONOTONIC on Android; it is not wall time or the kernel trace clock. */
public final class ObservationEvent {
    public final long sequence, nanos, durationNanos, callId, parentCallId, windowId, javaThreadId;
    public final int tid;
    public final String kind, label, exceptionType;
    public final ObservationValue receiver, result;
    public final List<ObservationValue> arguments;
    public final boolean argumentsTruncated;

    public ObservationEvent(
            long sequence,
            long nanos,
            long durationNanos,
            long callId,
            long parentCallId,
            long windowId,
            long javaThreadId,
            int tid,
            String kind,
            String label,
            String exceptionType,
            ObservationValue receiver,
            ObservationValue result,
            List<ObservationValue> arguments,
            boolean argumentsTruncated) {
        this.sequence = sequence;
        this.nanos = nanos;
        this.durationNanos = durationNanos;
        this.callId = callId;
        this.parentCallId = parentCallId;
        this.windowId = windowId;
        this.javaThreadId = javaThreadId;
        this.tid = tid;
        this.kind = kind;
        this.label = label;
        this.exceptionType = exceptionType;
        this.receiver = receiver;
        this.result = result;
        this.arguments = Collections.unmodifiableList(new ArrayList<>(arguments));
        this.argumentsTruncated = argumentsTruncated;
    }
}
