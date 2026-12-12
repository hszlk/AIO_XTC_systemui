package com.android.systemui.qs;

/**
 * Process-internal bridge between the notification listener service
 * ({@code com.xtc.statusbar.XtcNotificationListenerService}) and the
 * now-playing card controller.
 *
 * The listener lives in the com.xtc.statusbar package (same APK / same process),
 * the UI lives in com.android.systemui.qs; a tiny static bridge keeps the two
 * decoupled and avoids exporting anything.
 *
 * Keep the notification key, not the RemoteViews and artwork. Ask the
 * connected listener for current content when the panel opens again.
 */
public final class NowPlayingBridge {

    public interface Listener {
        void onMediaNotification(Object notification, String key);

        void onMediaNotificationRemoved(String key);
    }

    private static Listener sListener;
    private static android.service.notification.NotificationListenerService sService;
    private static boolean sDiscover;
    private static String sLastKey;

    private NowPlayingBridge() {
    }

    public static void setListener(Listener listener) {
        sListener = listener;
    }

    public static void connected(android.service.notification.NotificationListenerService service) {
        sService = service;
        sDiscover = true;
        replay();
    }

    public static void disconnected(android.service.notification.NotificationListenerService service) {
        if (sService != service) return;
        sService = null;
        String key = sLastKey;
        sLastKey = null;
        if (sListener != null && key != null) sListener.onMediaNotificationRemoved(key);
    }

    public static void onNotificationPosted(Object notification, String key) {
        sLastKey = key;
        sDiscover = false;
        Listener l = sListener;
        if (l != null) {
            l.onMediaNotification(notification, key);
        }
    }

    public static void onNotificationRemoved(String key) {
        if (key != null && key.equals(sLastKey)) {
            sLastKey = null;
        }
        Listener l = sListener;
        if (l != null) {
            l.onMediaNotificationRemoved(key);
        }
    }

    public static void replay() {
        Listener l = sListener;
        if (l == null || sService == null || (sLastKey == null && !sDiscover)) return;
        try {
            android.service.notification.StatusBarNotification[] active = sLastKey == null
                    ? sService.getActiveNotifications()
                    : sService.getActiveNotifications(new String[]{sLastKey});
            if (active == null) return;
            sDiscover = false;
            android.service.notification.StatusBarNotification best = null;
            for (android.service.notification.StatusBarNotification item : active) {
                android.os.Bundle ex = item.getNotification().extras;
                if (ex != null && (ex.containsKey("android.mediaSession") || ex.containsKey("SONG_NAME"))
                        && (best == null || item.getPostTime() >= best.getPostTime())) best = item;
            }
            if (best != null) onNotificationPosted(best.getNotification(), best.getKey());
            else if (sLastKey != null) onNotificationRemoved(sLastKey);
        } catch (SecurityException | IllegalStateException ignored) {
            // The service can disconnect between the lifecycle callback and the query.
        }
    }
}
