package android.media.projection;

import android.content.Context;
import android.hardware.display.VirtualDisplay;
import android.os.Handler;
import android.view.Surface;

public final class MediaProjection {
    public MediaProjection(Context context, IMediaProjection impl) {
    }

    public void registerCallback(Callback callback, Handler handler) {
    }

    public void unregisterCallback(Callback callback) {
    }

    public VirtualDisplay createVirtualDisplay(
            String name,
            int width,
            int height,
            int densityDpi,
            int flags,
            Surface surface,
            VirtualDisplay.Callback callback,
            Handler handler) {
        return null;
    }

    public void stop() {
    }

    public abstract static class Callback {
        public void onStop() {
        }
    }
}
