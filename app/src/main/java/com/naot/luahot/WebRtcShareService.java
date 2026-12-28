package com.naot.luahot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Foreground service required for MediaProjection screen capture on modern
 * Android. It owns the WebRTC session while the user switches to the game.
 */
public class WebRtcShareService extends Service {

    static final String ACTION_START = "com.naot.luahot.action.START_SCREEN_SHARE";
    static final String EXTRA_RESULT_DATA = "media_projection_result_data";
    static final String EXTRA_SIGNAL_URL = "webrtc_signal_url";
    static final String EXTRA_ROOM = "webrtc_room";
    static final String EXTRA_ICE_SERVERS = "webrtc_ice_servers";

    private static final String TAG = "LuaWebRtc";
    private static final String CHANNEL_ID = "luahot_screen_share";
    private static final int NOTIFICATION_ID = 7311;

    private WebRtcBridge bridge;
    private WebRtcSession session;

    @Override
    public void onCreate() {
        super.onCreate();
        bridge = WebRtcBridge.get(this);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed", t);
            bridge.emit("error", "启动屏幕共享前台服务失败: " + t.getMessage());
            bridge.markInactiveFromService();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent == null || !ACTION_START.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (session != null) {
            return START_NOT_STICKY;
        }

        Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        String signalUrl = intent.getStringExtra(EXTRA_SIGNAL_URL);
        String room = intent.getStringExtra(EXTRA_ROOM);
        String iceServersJson = intent.getStringExtra(EXTRA_ICE_SERVERS);
        if (resultData == null || signalUrl == null || room == null) {
            failService("缺少屏幕共享授权或信令参数");
            return START_NOT_STICKY;
        }

        bridge.emit("state", "service_started");
        try {
            session = new WebRtcSession(this, resultData, signalUrl, room, iceServersJson, bridge,
                    new WebRtcSession.Listener() {
                        @Override
                        public void onSessionFatal() {
                            bridge.markInactiveFromService();
                            stopSelf();
                        }
                    });
            session.start();
        } catch (Throwable t) {
            Log.e(TAG, "create/start WebRTC session failed", t);
            failService("启动 WebRTC 失败: " + t.getMessage());
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        bridge.markInactiveFromService();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (session != null) {
            try {
                session.close();
            } catch (Throwable t) {
                Log.w(TAG, "close session failed", t);
            }
            session = null;
        }
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void failService(String message) {
        bridge.emit("error", message);
        bridge.markInactiveFromService();
        stopSelf();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.webrtc_share_channel),
                        NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        builder.setSmallIcon(R.drawable.ic_stat_screen)
                .setContentTitle(getString(R.string.webrtc_share_title))
                .setContentText(getString(R.string.webrtc_share_text))
                .setOngoing(true)
                .setContentIntent(contentIntent);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setCategory(Notification.CATEGORY_SERVICE);
        }
        return builder.build();
    }
}
