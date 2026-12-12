package android.media.projection;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;

public interface IMediaProjection extends IInterface {
    abstract class Stub extends Binder implements IMediaProjection {
        public static IMediaProjection asInterface(IBinder binder) {
            return null;
        }
    }
}
