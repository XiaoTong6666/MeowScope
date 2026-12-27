package io.github.xiaotong6666.meowscope.secondary;

import android.content.*;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;

final class ProcessProbeBindings {
    private static final Map<String, Connection> connections = new HashMap<>();

    private static final class Connection implements ServiceConnection {
        final CountDownLatch ready = new CountDownLatch(1);
        volatile IBinder binder;

        public void onServiceConnected(ComponentName name, IBinder service) {
            binder = service;
            ready.countDown();
        }

        public void onServiceDisconnected(ComponentName name) {
            binder = null;
        }

        public void onNullBinding(ComponentName name) {
            ready.countDown();
        }

        public void onBindingDied(ComponentName name) {
            binder = null;
            ready.countDown();
        }
    }

    static Bundle connect(Context context, String role, int controllerUid) {
        Class<?> type;
        switch (role) {
            case "ordinary":
                type = ProcessProbeService.class;
                break;
            case "isolated":
                type = IsolatedProcessProbeService.class;
                break;
            case "app-zygote":
                type = ZygoteProcessProbeService.class;
                break;
            case "app-zygote-peer":
                type = ZygotePeerProbeService.class;
                break;
            default:
                throw new IllegalArgumentException("Unknown fixture process role");
        }
        Connection connection;
        synchronized (connections) {
            connection = connections.get(role);
            if (connection == null) {
                connection = new Connection();
                Intent intent = new Intent(context, type).putExtra("controllerUid", controllerUid);
                long identity = android.os.Binder.clearCallingIdentity();
                try {
                    if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
                        throw new IllegalStateException("Fixture bind refused");
                } finally {
                    android.os.Binder.restoreCallingIdentity(identity);
                }
                connections.put(role, connection);
            }
        }
        try {
            if (!connection.ready.await(15, TimeUnit.SECONDS) || connection.binder == null)
                throw new IllegalStateException("Fixture process did not connect");
            Bundle reply = new Bundle();
            reply.putBinder("endpoint", connection.binder);
            return reply;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private ProcessProbeBindings() {}
}
