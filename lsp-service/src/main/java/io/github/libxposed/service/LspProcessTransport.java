package io.github.libxposed.service;

import android.os.IBinder;

/** Transport for optional LSP extensions; the standard service SDK and its transaction IDs remain unchanged. */
public final class LspProcessTransport {
    private LspProcessTransport() {}

    public static IBinder binder(XposedService service) {
        return service.asInterface().asBinder();
    }
}
