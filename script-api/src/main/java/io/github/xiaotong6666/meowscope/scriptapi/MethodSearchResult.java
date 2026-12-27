package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.*;

public final class MethodSearchResult {
    public enum Status {
        NOT_FOUND,
        AMBIGUOUS,
        UNSUPPORTED_TARGET,
        UNIQUE
    }

    private final List<MethodCandidate> candidates;
    private final List<LookupSource> sources;
    private final Status status;

    public MethodSearchResult(List<MethodCandidate> candidates, List<LookupSource> sources) {
        this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
        this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
        for (MethodCandidate candidate : this.candidates) Objects.requireNonNull(candidate);
        for (LookupSource source : this.sources) Objects.requireNonNull(source);
        status = this.candidates.isEmpty()
                ? Status.NOT_FOUND
                : this.candidates.size() > 1
                        ? Status.AMBIGUOUS
                        : this.candidates.get(0).rejectionReason() != null ? Status.UNSUPPORTED_TARGET : Status.UNIQUE;
    }

    public Status status() {
        return status;
    }

    public int candidateCount() {
        return candidates.size();
    }

    public List<MethodCandidate> candidates() {
        return candidates;
    }

    public List<LookupSource> sources() {
        return sources;
    }

    public MethodCandidate requireUnique() throws LookupException {
        if (status != Status.UNIQUE)
            throw new LookupException(
                    LookupException.Code.valueOf(status.name()),
                    "Lookup is " + status + "; candidates=" + candidates.size());
        return candidates.get(0);
    }
}
