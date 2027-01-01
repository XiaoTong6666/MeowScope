/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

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
