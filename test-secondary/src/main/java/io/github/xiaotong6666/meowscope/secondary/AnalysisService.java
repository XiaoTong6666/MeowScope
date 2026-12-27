package io.github.xiaotong6666.meowscope.secondary;

import android.app.Service;
import android.content.Intent;
import android.os.*;

/** App-owned service and Binder implementation; framework Binder/Parcel remain untouched. */
public final class AnalysisService extends Service {
    public static final class ProbeBinder extends Binder {
        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
            data.enforceInterface("meowscope.fixture.analysis");
            int input = data.readInt();
            reply.writeNoException();
            reply.writeInt(input + 7);
            return true;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return new ProbeBinder();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
    }
}
