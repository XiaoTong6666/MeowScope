package io.github.xiaotong6666.meowscope.runtime;

import io.github.xiaotong6666.meowscope.scriptapi.HookCallback;
import java.lang.reflect.Executable;

/** Managed Java hooks plus access to the original public LSP interface. */
public interface HookBackend {
    default io.github.libxposed.api.XposedInterface lsp() {
        throw new UnsupportedOperationException("LSP API is unavailable");
    }

    interface Handle {
        Handle replace(HookCallback callback);

        void unhook();
    }

    Handle install(Executable executable, String qualifiedId, HookCallback callback);

    default String observationRejectionReason(Executable executable) {
        return null;
    }

    HookBackend UNAVAILABLE = (executable, id, callback) -> {
        throw new IllegalStateException("No LSP Hook backend");
    };
}
