package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.*;

public final class ObservationPage {
    public final List<ObservationEvent> events;
    public final long oldest, latest, dropped, errors;
    public final boolean gap;

    public ObservationPage(
            List<ObservationEvent> events, long oldest, long latest, long dropped, long errors, boolean gap) {
        this.events = Collections.unmodifiableList(new ArrayList<>(events));
        this.oldest = oldest;
        this.latest = latest;
        this.dropped = dropped;
        this.errors = errors;
        this.gap = gap;
    }
}
