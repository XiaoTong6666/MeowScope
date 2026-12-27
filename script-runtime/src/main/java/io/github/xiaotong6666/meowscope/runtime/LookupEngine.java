package io.github.xiaotong6666.meowscope.runtime;

import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.Method;

public interface LookupEngine {
    MethodSearchResult find(MethodQuery query, ScriptTarget target) throws LookupException;

    Method resolve(MethodCandidate candidate, ScriptTarget target) throws LookupException;

    LookupEngine UNAVAILABLE = new LookupEngine() {
        public MethodSearchResult find(MethodQuery query, ScriptTarget target) throws LookupException {
            throw new LookupException(LookupException.Code.SOURCE_UNAVAILABLE, "No lookup engine configured");
        }

        public Method resolve(MethodCandidate candidate, ScriptTarget target) throws LookupException {
            throw new LookupException(LookupException.Code.SOURCE_UNAVAILABLE, "No lookup engine configured");
        }
    };
}
