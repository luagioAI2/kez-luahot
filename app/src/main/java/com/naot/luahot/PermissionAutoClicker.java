package com.naot.luahot;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Clicks "Allow" on runtime-permission dialogs and "Start now" on the
 * MediaProjection consent dialog, the same way similar device control apps do: when a
 * window event arrives, walk the accessibility tree, match the system dialog
 * by package + button id suffix / button text, then perform ACTION_CLICK.
 *
 * It is only active inside a short time window opened by the script (or by
 * webrtc.start), so it never clicks unrelated screens.
 */
final class PermissionAutoClicker {

    private static final String TAG = "LuaAutoClick";
    private static final long SCAN_INTERVAL_MS = 200L;
    private static final long CLICK_COOLDOWN_MS = 400L;

    /** Runtime permission dialog packages. */
    private static final String[] PERMISSION_PACKAGES = {
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.settings",
            "com.samsung.android.permissioncontroller",
            "com.miui.packageinstaller",
            "com.lbe.security.miui",
    };

    /** Button view-id suffixes used by AOSP / Google / Samsung / Xiaomi dialogs. */
    private static final String[] ALLOW_ID_SUFFIXES = {
            "/permission_allow_all_button",
            "/permission_allow_always_button",
            "/permission_allow_foreground_only_button",
            "/permission_allow_button",
            "/permission_allow_selected_button",
            "/permission_allow_one_time_button",
            "/permission_allow_more_selected_button",
            "/permission_allow_all_button",
            "/btn_allow",
            "/accept",
            "/grant",
            "/action_positive",
    };

    /** Allow texts (exact match after trim), from feiying's PERMISSION_ALLOW_TEXTS. */
    private static final String[] ALLOW_TEXTS = {
            "仅在使用该应用时允许", "仅在使用中允许", "始终允许", "允许", "允许所有",
            "确定", "确认", "OK", "Allow", "While using the app", "Allow all",
            "Allow only while using the app", "Only this time", "Always allow",
            "允许一次", "本次运行允许", "使用应用时允许",
    };

    /** MediaProjection consent dialog texts. */
    private static final String[] PROJECTION_TEXTS = {
            "立即开始", "开始录制", "开始直播", "开始投屏", "开始",
            "Start now", "Start recording", "Start casting", "Start",
    };

    private final AccessibilityService service;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean enabled = false;
    private volatile long deadline = 0L;
    private long lastClickAt = 0L;
    private int clickCount = 0;
    private int debugTicks = 0;

    private final Runnable scan = new Runnable() {
        @Override
        public void run() {
            if (!enabled) {
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                enabled = false;
                Log.i(TAG, "auto click window expired after " + clickCount + " clicks");
                return;
            }
            try {
                scanOnce();
            } catch (Throwable t) {
                Log.w(TAG, "scan failed", t);
            }
            handler.postDelayed(this, SCAN_INTERVAL_MS);
        }
    };

    PermissionAutoClicker(AccessibilityService service) {
        this.service = service;
    }

    /** Opens the auto-click window for the given number of seconds. */
    void start(long seconds) {
        if (seconds <= 0) {
            seconds = 20;
        }
        enabled = true;
        deadline = System.currentTimeMillis() + seconds * 1000L;
        clickCount = 0;
        handler.removeCallbacks(scan);
        handler.postDelayed(scan, 100L);
        Log.i(TAG, "auto click window " + seconds + "s");
    }

    void stop() {
        enabled = false;
        deadline = 0L;
        handler.removeCallbacks(scan);
    }

    private int eventLogs = 0;

    void onEvent(android.view.accessibility.AccessibilityEvent event) {
        if (enabled) {
            try {
                CharSequence p = event == null ? null : event.getPackageName();
                if (event != null) {
                    AccessibilityNodeInfo src = event.getSource();
                    if (src != null && scanRoot(src)) {
                        return;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "onEvent failed", t);
            }
            handler.removeCallbacks(scan);
            handler.postDelayed(scan, 80L);
        }
    }

    boolean isEnabled() {
        return enabled;
    }

    int clickCount() {
        return clickCount;
    }

    private void scanOnce() {
        // The dialog is a different window than our app, so scan every window.
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = service.getWindows();
        if (windows == null || windows.isEmpty()) {
            AccessibilityNodeInfo only = service.getRootInActiveWindow();
            if (only != null) {
                scanRoot(only);
            }
            return;
        }
        for (android.view.accessibility.AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root != null) {
                if (scanRoot(root)) {
                    return;
                }
            }
        }
    }

    private boolean scanRoot(AccessibilityNodeInfo root) {
        CharSequence pkg = root.getPackageName();
        String packageName = pkg == null ? "" : pkg.toString();

        // 1) Runtime permission dialogs: match the allow button id or text.
        if (isPermissionPackage(packageName)) {
            if (clickByAllowIds(root) || clickByTexts(root, ALLOW_TEXTS, true)) {
                return true;
            }
        }

        // 2) MediaProjection consent dialog: usually SystemUI ("android"/"com.android.systemui").
        if (clickByTexts(root, PROJECTION_TEXTS, false)) {
            return true;
        }
        return false;
    }

    private static boolean isPermissionPackage(String pkg) {
        for (String p : PERMISSION_PACKAGES) {
            if (p.equals(pkg)) {
                return true;
            }
        }
        return pkg.contains("permission") || pkg.contains("packageinstaller");
    }

    private boolean clickByAllowIds(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        for (AccessibilityNodeInfo node : all) {
            String id = node.getViewIdResourceName();
            if (id == null) {
                continue;
            }
            for (String suffix : ALLOW_ID_SUFFIXES) {
                if (id.endsWith(suffix)) {
                    if (click(node, "id " + id)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean clickByTexts(AccessibilityNodeInfo root, String[] texts, boolean permissionOnly) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        for (AccessibilityNodeInfo node : all) {
            CharSequence cs = node.getText();
            if (cs == null) {
                continue;
            }
            String text = cs.toString().trim();
            if (text.isEmpty()) {
                continue;
            }
            for (String want : texts) {
                if (text.equals(want) || text.equalsIgnoreCase(want)) {
                    if (click(node, "text " + text)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean click(AccessibilityNodeInfo node, String why) {
        long now = System.currentTimeMillis();
        if (now - lastClickAt < CLICK_COOLDOWN_MS) {
            return false;
        }
        AccessibilityNodeInfo target = node;
        for (int i = 0; target != null && i < 4; i++) {
            if (target.isClickable()) {
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    lastClickAt = now;
                    clickCount++;
                    Log.i(TAG, "clicked " + why + " (count=" + clickCount + ")");
                    return true;
                }
            }
            target = target.getParent();
        }
        return false;
    }

    private static int countNodes(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 15) return 0;
        int n = 1;
        for (int i = 0; i < node.getChildCount(); i++) n += countNodes(node.getChild(i), depth + 1);
        return n;
    }

    private static void collect(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out, int depth) {
        if (node == null || depth > 18) {
            return;
        }
        out.add(node);
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collect(child, out, depth + 1);
            }
        }
    }
}
