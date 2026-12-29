package com.kez.plugin;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * DEX plugin entry point. Only Android capabilities live here: accessibility
 * gestures, screenshot, text input, lock screen and the installed-app list.
 * Protocol, state machines, reconnect and coordinate mapping stay in Lua.
 *
 * The base loads this class in memory and calls dispatch(method, args).
 */
public final class Bridge {

    private static final String SERVICE_CLASS = "com.naot.luahot.LuaAccessibilityService";

    private Bridge() {
    }

    public static Object dispatch(String method, Object[] args) {
        try {
            if (method == null) {
                return "null method";
            }
            switch (method) {
                case "ping":
                    return "pong";
                case "click":
                    return click(num(args, 0), num(args, 1), (long) num(args, 2, 60));
                case "swipe":
                    return swipe(num(args, 0), num(args, 1), num(args, 2), num(args, 3),
                            (long) num(args, 4, 300));
                case "back":
                    return global(AccessibilityService.GLOBAL_ACTION_BACK);
                case "home":
                    return global(AccessibilityService.GLOBAL_ACTION_HOME);
                case "recents":
                    return global(AccessibilityService.GLOBAL_ACTION_RECENTS);
                case "lock":
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        return global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN);
                    }
                    return false;
                case "inputText":
                    return inputText(args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "");
                case "findAndClick":
                    return findAndClick(args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "");
                case "screenshot":
                    return screenshot();
                case "apps":
                    return apps();
                case "screen":
                    return screen();
                case "nodes":
                    return nodes();
                case "shot":
                    return shot(num(args, 0, 360), num(args, 1, 55));
                default:
                    return "unknown method: " + method;
            }
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static double num(Object[] args, int index) {
        return num(args, index, 0);
    }

    private static double num(Object[] args, int index, double fallback) {
        if (args == null || index >= args.length || args[index] == null) {
            return fallback;
        }
        Object v = args[index];
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static AccessibilityService service() {
        try {
            Class<?> c = Class.forName(SERVICE_CLASS);
            Object instance = c.getMethod("getInstance").invoke(null);
            return instance instanceof AccessibilityService ? (AccessibilityService) instance : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean click(double x, double y, long durationMs) {
        Path path = new Path();
        path.moveTo((float) x, (float) y);
        return stroke(path, durationMs);
    }

    private static boolean swipe(double x1, double y1, double x2, double y2, long durationMs) {
        Path path = new Path();
        path.moveTo((float) x1, (float) y1);
        path.lineTo((float) x2, (float) y2);
        return stroke(path, durationMs);
    }

    private static boolean stroke(Path path, long durationMs) {
        final AccessibilityService s = service();
        if (s == null) {
            return false;
        }
        long duration = Math.max(1L, Math.min(durationMs, 60000L));
        final GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0L, duration))
                .build();
        final boolean[] result = new boolean[1];
        final CountDownLatch latch = new CountDownLatch(1);
        s.dispatchGesture(gesture, new AccessibilityService.GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                result[0] = true;
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                latch.countDown();
            }
        }, null);
        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return result[0];
    }

    private static boolean global(int action) {
        AccessibilityService s = service();
        return s != null && s.performGlobalAction(action);
    }

    private static Object inputText(String text) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        AccessibilityNodeInfo root = s.getRootInActiveWindow();
        if (root == null) {
            return "no window";
        }
        AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus == null) {
            return "no input focus";
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    private static Object findAndClick(String text) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        AccessibilityNodeInfo root = s.getRootInActiveWindow();
        if (root == null) {
            return "no window";
        }
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(text);
        if (nodes == null || nodes.isEmpty()) {
            return "not found";
        }
        for (AccessibilityNodeInfo node : nodes) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (bounds.width() > 0 && bounds.height() > 0) {
                return click(bounds.centerX(), bounds.centerY(), 60);
            }
        }
        return "no bounds";
    }

    /** JPEG screenshot scaled to maxWidth, returned as base64 (for livscr/scread frames). */
    private static Object shot(double maxWidth, double quality) {
        final AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "requires API 30";
        }
        final int mw = (int) Math.max(120, Math.min(2000, maxWidth));
        final int q = (int) Math.max(10, Math.min(100, quality));
        final AtomicReference<Object> result = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        s.takeScreenshot(0, new Executor() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        }, new AccessibilityService.TakeScreenshotCallback() {
            @Override
            public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                try {
                    Bitmap bitmap = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(),
                            screenshot.getColorSpace());
                    if (bitmap == null) {
                        result.set("null bitmap");
                    } else {
                        Bitmap copy = bitmap.copy(Bitmap.Config.ARGB_8888, false);
                        int w = copy.getWidth();
                        int h = copy.getHeight();
                        if (w > mw) {
                            int nh = Math.max(1, (int) ((long) h * mw / w));
                            Bitmap scaled = Bitmap.createScaledBitmap(copy, mw, nh, true);
                            copy.recycle();
                            copy = scaled;
                        }
                        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                        copy.compress(Bitmap.CompressFormat.JPEG, q, bos);
                        result.set(android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP));
                    }
                } catch (Throwable t) {
                    result.set("error: " + t);
                } finally {
                    latch.countDown();
                }
            }

            @Override
            public void onFailure(int errorCode) {
                result.set("failure code " + errorCode);
                latch.countDown();
            }
        });
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Object v = result.get();
        return v == null ? "timeout" : v;
    }
    private static Object screenshot() {
        final AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "requires API 30";
        }
        final AtomicReference<Object> result = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        s.takeScreenshot(0, new Executor() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        }, new AccessibilityService.TakeScreenshotCallback() {
            @Override
            public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                try {
                    Bitmap bitmap = Bitmap.wrapHardwareBuffer(screenshot.getHardwareBuffer(),
                            screenshot.getColorSpace());
                    if (bitmap == null) {
                        result.set("null bitmap");
                    } else {
                        Bitmap copy = bitmap.copy(Bitmap.Config.ARGB_8888, false);
                        File dir = new File(s.getFilesDir(), "screenshots");
                        dir.mkdirs();
                        File file = new File(dir, "shot-" + System.currentTimeMillis() + ".png");
                        OutputStream out = new FileOutputStream(file);
                        try {
                            copy.compress(Bitmap.CompressFormat.PNG, 100, out);
                        } finally {
                            out.close();
                        }
                        result.set(file.getAbsolutePath());
                    }
                } catch (Throwable t) {
                    result.set("error: " + t);
                } finally {
                    latch.countDown();
                }
            }

            @Override
            public void onFailure(int errorCode) {
                result.set("failure code " + errorCode);
                latch.countDown();
            }
        });
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return result.get();
    }

    private static Object apps() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (android.content.pm.ApplicationInfo info : s.getPackageManager().getInstalledApplications(0)) {
            Map<String, Object> item = new HashMap<>();
            item.put("package", info.packageName);
            item.put("label", String.valueOf(info.loadLabel(s.getPackageManager())));
            item.put("system", (info.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0);
            list.add(item);
        }
        return list;
    }

    /** Visible accessibility nodes for the KEZ Console node reader (KezNodes). */
    private static Object nodes() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root != null) {
                collectNodes(root, out, 0);
            }
        } catch (Throwable t) {
            return "error: " + t;
        }
        return out;
    }

    private static void collectNodes(AccessibilityNodeInfo n, List<Map<String, Object>> out, int depth) {
        if (n == null || depth > 60 || out.size() > 400) {
            return;
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        CharSequence text = n.getText();
        CharSequence desc = n.getContentDescription();
        String t = text == null ? "" : text.toString().trim();
        String d = desc == null ? "" : desc.toString().trim();
        if ((!t.isEmpty() || !d.isEmpty()) && r.width() > 0 && r.height() > 0) {
            Map<String, Object> m = new HashMap<>();
            m.put("text", t);
            m.put("contentDescription", d);
            List<Integer> b = new ArrayList<>();
            b.add(r.left);
            b.add(r.top);
            b.add(r.right);
            b.add(r.bottom);
            m.put("bounds", b);
            m.put("clickable", n.isClickable());
            m.put("className", String.valueOf(n.getClassName()));
            out.add(m);
        }
        int count = n.getChildCount();
        for (int i = 0; i < count; i++) {
            collectNodes(n.getChild(i), out, depth + 1);
        }
    }
    private static Object screen() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
        Map<String, Object> map = new HashMap<>();
        map.put("width", dm.widthPixels);
        map.put("height", dm.heightPixels);
        map.put("density", dm.density);
        return map;
    }
}
