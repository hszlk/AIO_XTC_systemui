package android.media.projection;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

public interface IMediaProjectionManager extends IInterface {
    IMediaProjection createProjection(
            int uid, String packageName, int type, boolean isPermanentGrant)
            throws RemoteException;

    abstract class Stub extends Binder implements IMediaProjectionManager {
        public static IMediaProjectionManager asInterface(IBinder binder) {
            return null;
        }
    }
}
