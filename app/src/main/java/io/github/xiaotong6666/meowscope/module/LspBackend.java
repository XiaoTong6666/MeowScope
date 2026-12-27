package io.github.xiaotong6666.meowscope.module;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.xiaotong6666.meowscope.runtime.HookBackend;
import io.github.xiaotong6666.meowscope.scriptapi.*;
import java.lang.reflect.Executable;
import java.util.List;

/** API 102 passthrough: never re-run the original as an exception fallback. */
public final class LspBackend implements HookBackend {
    private final XposedModule module;

    public LspBackend(XposedModule module) {
        this.module = module;
    }

    @Override
    public XposedInterface lsp() {
        return module;
    }

    @Override
    public String observationRejectionReason(Executable executable) {
        if (java.lang.reflect.Modifier.isNative(executable.getModifiers())) {
            io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost.initialize(
                    module.getModuleApplicationInfo().nativeLibraryDir);
            if (!io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost.nativeBackupFrames())
                return "Native method observation requires the LSP native-backup-frame extension";
        }
        return null;
    }

    public Handle install(Executable executable, String id, HookCallback callback) {
        return new LspHandle(module.hook(executable)
                .setId(id)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept(adapt(callback)));
    }

    private static XposedInterface.Hooker adapt(HookCallback callback) {
        return chain -> callback.intercept(new HookChain() {
            public Executable executable() {
                return chain.getExecutable();
            }

            public Object thisObject() {
                return chain.getThisObject();
            }

            public List<Object> arguments() {
                return chain.getArgs();
            }

            public Object proceed() throws Throwable {
                return chain.proceed();
            }

            public Object proceed(Object[] args) throws Throwable {
                return chain.proceed(args);
            }

            public Object proceedWith(Object receiver, Object[] args) throws Throwable {
                return chain.proceedWith(receiver, args);
            }
        });
    }

    private static final class LspHandle implements Handle {
        private final XposedInterface.HookHandle handle;

        LspHandle(XposedInterface.HookHandle handle) {
            this.handle = handle;
        }

        public Handle replace(HookCallback callback) {
            return new LspHandle(handle.replaceHook(adapt(callback)));
        }

        public void unhook() {
            handle.unhook();
        }
    }
}
