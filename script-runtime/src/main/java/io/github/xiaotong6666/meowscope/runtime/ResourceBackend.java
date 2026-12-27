package io.github.xiaotong6666.meowscope.runtime;

import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.util.function.Consumer;

/** Trusted process resource producer. Its callbacks only offer data; the session admits user execution. */
public interface ResourceBackend {
    AutoCloseable subscribe(ScriptTarget target, ResourceRequest request, Consumer<Object> ready);

    ResourceBackend UNAVAILABLE = (target, request, ready) -> {
        throw new UnsupportedOperationException("Resource backend unavailable");
    };
}
