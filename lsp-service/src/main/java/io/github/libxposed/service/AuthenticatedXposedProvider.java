package io.github.libxposed.service;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;

/** Restricts the SDK's SendBinder entry to the platform/root transport, before caching any Binder. */
public final class AuthenticatedXposedProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        RemotePreferences.shouldNotifyCleared = true;
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (uid != 0 && uid != 1000) throw new SecurityException("Framework delivery only");
        if (!IXposedService.SEND_BINDER.equals(method) || extras == null)
            throw new IllegalArgumentException("Invalid framework delivery");
        IBinder binder = extras.getBinder("binder");
        if (binder == null) throw new IllegalArgumentException("Missing framework Binder");
        XposedServiceHelper.onBinderReceived(binder);
        return new Bundle();
    }

    @Override
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        return null;
    }

    @Override
    public String getType(Uri u) {
        return null;
    }

    @Override
    public Uri insert(Uri u, ContentValues v) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri u, String s, String[] a) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri u, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
