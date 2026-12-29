package com.naot.luahot;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-wide bridge between the Lua engine (Activity-owned) and the
 * MediaProjection foreground service that owns the WebRTC session.
 *
 * All application-level gesture/interaction logic stays in the Lua script. This
 * class only transports raw control lines and session state events, requests the
 * system capture permission, and starts/stops the service.
 */
final class WebRtcBridge {

    static final int REQUEST_MEDIA_PROJECTION = 7311;

    private static final String TAG = "LuaWebRtc";
    private static volatile WebRtcBridge instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final AtomicBoolean active = new AtomicBoolean(false);

    private volatile String signalUrl;
    private volatile String room;
    private volatile String iceServersJson;

    private WebRtcBridge(Context context) {
        this.appContext = context.getApplicationContext();
    }

    static WebRtcBridge get(Context context) {
        if (instance == null) {
            synchronized (WebRtcBridge.class) {
                if (instance == null) {
                    instance = new WebRtcBridge(context);
                }
            }
        }
        return instance;
    }

    /**
     * Starts the capture permission flow. Returns true if the request was
     * accepted; the actual permission result and session state arrive as events
     * from {@link #pollEvent(long)}.
     */
    boolean start(final Activity activity, String url, String roomArg, String iceJson, String captureMode) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.w(TAG, "start: activity unavailable");
            return false;
        }
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        if (roomArg == null || roomArg.trim().isEmpty()) {
            return false;
        }
        if (!active.compareAndSet(false, true)) {
            emit("error", "WebRTC 会话已在进行中");
            return false;
        }

        events.clear();
        signalUrl = url.trim();
        room = roomArg.trim();
        iceServersJson = iceJson == null ? "" : iceJson.trim();
        final boolean singleApp = captureMode != null && captureMode.trim().equalsIgnoreCase("single");
        emit("state", singleApp ? "requesting_permission_single" : "requesting_permission_entire");
        emit("state", "requesting_permission");

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!active.get()) {
                    return;
                }
                try {
                    if (activity.isFinishing() || activity.isDestroyed()) {
                        failStart("界面已关闭");
                        return;
                    }
                    MediaProjectionManager manager = (MediaProjectionManager) activity
                            .getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                    if (manager == null) {
                        failStart("MediaProjectionManager 不可用");
                        return;
                    }
                    // Auto-click the MediaProjection consent dialog (feiying-style).
                    LuaAccessibilityService.startAutoClick(25);
                    Intent captureIntent;
                    if (android.os.Build.VERSION.SDK_INT >= 34) {
                        // API 34+: choose entire display or a single app.
                        android.media.projection.MediaProjectionConfig cfg = singleApp
                                ? android.media.projection.MediaProjectionConfig.createConfigForUserChoice()
                                : android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay();
                        captureIntent = manager.createScreenCaptureIntent(cfg);
                    } else {
                        captureIntent = manager.createScreenCaptureIntent();
                    }
                    activity.startActivityForResult(captureIntent, REQUEST_MEDIA_PROJECTION);
                } catch (Throwable t) {
                    failStart("无法请求屏幕共享权限: " + t.getMessage());
                }
            }
        });
        return true;
    }

    /** Called from MainActivity.onActivityResult. */
    void onCaptureResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_MEDIA_PROJECTION || !active.get()) {
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            active.set(false);
            emit("error", "用户取消或拒绝了屏幕共享授权");
            return;
        }

        emit("state", "permission_granted");
        Intent service = new Intent(appContext, WebRtcShareService.class);
        service.setAction(WebRtcShareService.ACTION_START);
        service.putExtra(WebRtcShareService.EXTRA_RESULT_DATA, data);
        service.putExtra(WebRtcShareService.EXTRA_SIGNAL_URL, signalUrl);
        service.putExtra(WebRtcShareService.EXTRA_ROOM, room);
        service.putExtra(WebRtcShareService.EXTRA_ICE_SERVERS, iceServersJson);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(service);
            } else {
                appContext.startService(service);
            }
        } catch (Throwable t) {
            active.set(false);
            emit("error", "启动屏幕共享服务失败: " + t.getMessage());
        }
    }

    /** Blocks for at most timeoutMs and returns "type value", or null. */
    String pollEvent(long timeoutMs) {
        try {
            if (timeoutMs <= 0) {
                return events.poll();
            }
            return events.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Stops the session/service. Safe to call from any thread and multiple times. */
    void stop() {
        boolean wasActive = active.getAndSet(false);
        if (wasActive) {
            try {
                appContext.stopService(new Intent(appContext, WebRtcShareService.class));
            } catch (Throwable t) {
                Log.w(TAG, "stop service failed", t);
            }
            emit("state", "stopped");
        }
    }

    /** Used by the service after a fatal session error. */
    void markInactiveFromService() {
        active.set(false);
    }

    void emit(String type, String value) {
        events.offer(type + " " + (value == null ? "" : value));
    }

    private void failStart(String message) {
        active.set(false);
        emit("error", message);
    }
}
