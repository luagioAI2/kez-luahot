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
                    return shot(num(args, 0, 360), num(args, 1, 55),
                            args.length > 2 && "true".equals(String.valueOf(args[2])));
                case "clipboard":
                    return clipboardGet();
                case "location":
                    return locationGet();
                case "sms":
                    return smsList();
                case "contacts":
                    return contactsList();
                case "calls":
                    return callsList();
                case "files":
                    return filesList(str(args, 0, ""));
                case "devinfo":
                    return deviceInfo();
                case "volume":
                    return volume(str(args, 0, "up").equals("up"));
                case "wake":
                    return wakeScreen();
                case "vibrate":
                    return vibrate((long) num(args, 0, 500));
                case "tts":
                    return tts(str(args, 0, ""), str(args, 1, "zh"));
                case "dial":
                    return dial(str(args, 0, ""));
                case "openUrl":
                    return openUrl(str(args, 0, ""));
                case "toast":
                    return toast(str(args, 0, ""));
                case "typeChar":
                    return typeChar(str(args, 0, ""));
                case "backspace":
                    return backspace();
                case "sendSms":
                    return sendSms(str(args, 0, ""), str(args, 1, ""));
                case "screenBlock":
                    return screenBlock(str(args, 0, ""));
                case "battery":
                    return batteryInfo();
                case "b64":
                    return b64(str(args, 0, ""));
                case "unzipText":
                    return unzipText(str(args, 0, ""), str(args, 1, "index.html"));
                case "openSettings":
                    return openSettings(str(args, 0, ""));
                case "camOpen":
                    return camOpen((int) num(args, 0, 0), (int) num(args, 1, 640), (int) num(args, 2, 480), (int) num(args, 3, 60));
                case "camShot":
                    return camShot((int) num(args, 0, 60));
                case "camClose":
                    return camClose();
                case "micStart":
                    return micStart((int) num(args, 0, 16000), (int) num(args, 1, 1));
                case "micPoll":
                    return micPoll();
                case "micStop":
                    return micStop();
                case "volumeGet":
                    return volumeGet();
                case "volumeSet":
                    return volumeSet((int) num(args, 0, -1));
                case "screadLayer":
                    return screadLayer((int) num(args, 0, 480), str(args, 1, "#00FF00"), args.length > 2 && args[2] != null && String.valueOf(args[2]).equals("true"), num(args, 3, 1.0));
                case "sh":
                    return sh(str(args, 0, ""), (long) num(args, 1, 10000));
                case "stableId":
                    return stableId();
                case "perms":
                    return permsMap();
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
    private static Object shot(double maxWidth, double quality, boolean skipOverlay) {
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
        final int windowId;
        if (skipOverlay && Build.VERSION.SDK_INT >= 34) {
            int found = -1;
            try {
                boolean skippedOwn = false;
                StringBuilder detail = new StringBuilder();
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = s.getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                        android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
                        String pkg = r == null ? "" : String.valueOf(r.getPackageName());
                        android.graphics.Rect rb = new android.graphics.Rect();
                        w.getBoundsInScreen(rb);
                        detail.append(" | id=").append(w.getId()).append(" type=").append(w.getType())
                                .append(" pkg=").append(pkg).append(" root=").append(r != null)
                                .append(" title=").append(w.getTitle()).append(" b=").append(rb.toString());
                        if (!skippedOwn && s.getPackageName().equals(pkg)) {
                            skippedOwn = true; // 跳过顶层自己的遮挡窗口，取下面真正的应用窗口
                            continue;
                        }
                        if (r != null
                                && w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                            found = w.getId();
                            break;
                        }
                    }
                }
                if (found < 0 && wins != null) {
                    int bestArea = 0;
                    for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                        android.view.accessibility.AccessibilityNodeInfo rr = w.getRoot();
                        String pp = rr == null ? "" : String.valueOf(rr.getPackageName());
                        if (pp.equals("com.android.systemui")) continue;
                        android.graphics.Rect bb = new android.graphics.Rect();
                        w.getBoundsInScreen(bb);
                        int area = bb.width() * bb.height();
                        if (area > bestArea) { bestArea = area; found = w.getId(); }
                    }
                }
                android.util.Log.i("LuaShot", "skipOverlay windows=" + (wins == null ? -1 : wins.size())
                        + " found=" + found + " own=" + s.getPackageName() + detail);
            } catch (Throwable ignored) { found = -1; }
            windowId = found;
        } else {
            windowId = -1;
        }
        final AccessibilityService.TakeScreenshotCallback cb = new AccessibilityService.TakeScreenshotCallback() {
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
                        if (skipOverlay) {
                            try {
                                android.graphics.Bitmap small = Bitmap.createScaledBitmap(copy, Math.max(1, w / 16),
                                        Math.max(1, copy.getHeight() / 16), false);
                                long sum = 0; int n = 0;
                                for (int yy = 0; yy < small.getHeight(); yy += Math.max(1, small.getHeight() / 8))
                                    for (int xx = 0; xx < small.getWidth(); xx += Math.max(1, small.getWidth() / 8)) {
                                        int cc = small.getPixel(xx, yy); sum += ((cc >> 16) & 255) + ((cc >> 8) & 255) + (cc & 255); n++;
                                    }
                                android.util.Log.i("LuaShot", "capture avg=" + (n == 0 ? -1 : (sum / (3 * n))));
                                if (small != copy) small.recycle();
                            } catch (Throwable ignored2) { }
                        }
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
                if (windowId >= 0) {
                    // 某些机型不支持窗口截图：回退整屏截图。
                    try { s.takeScreenshot(0, new Executor() {
                        @Override public void execute(Runnable r2) { r2.run(); }
                    }, this); return; } catch (Throwable ignored) { }
                }
                result.set("failure code " + errorCode);
                latch.countDown();
            }
        };
        try {
            if (windowId >= 0) s.takeScreenshotOfWindow(windowId, new Executor() {
                @Override public void execute(Runnable command) { command.run(); }
            }, cb);
            else s.takeScreenshot(0, new Executor() {
                @Override public void execute(Runnable command) { command.run(); }
            }, cb);
        } catch (Throwable t) {
            try {
                s.takeScreenshot(0, new Executor() {
                    @Override public void execute(Runnable command) { command.run(); }
                }, cb);
            } catch (Throwable t2) { result.set("error: " + t2); latch.countDown(); }
        }
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Object v = result.get();
        return v == null ? "timeout" : v;
    }
    private static String str(Object[] args, int index, String fallback) {
        if (args == null || index >= args.length || args[index] == null) {
            return fallback;
        }
        return String.valueOf(args[index]);
    }

    private static Object clipboardGet() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    s.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                return "";
            }
            android.content.ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                return "";
            }
            CharSequence t = clip.getItemAt(0).coerceToText(s);
            return t == null ? "" : t.toString();
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object locationGet() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.location.LocationManager lm = (android.location.LocationManager)
                    s.getSystemService(android.content.Context.LOCATION_SERVICE);
            if (lm == null) {
                return "no location service";
            }
            android.location.Location best = null;
            for (String p : lm.getProviders(true)) {
                android.location.Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) {
                    best = l;
                }
            }
            if (best == null) {
                return "no location";
            }
            Map<String, Object> m = new HashMap<>();
            m.put("lat", best.getLatitude());
            m.put("lng", best.getLongitude());
            m.put("acc", best.getAccuracy());
            m.put("prov", best.getProvider() == null ? "gps" : best.getProvider());
            m.put("ts", best.getTime());
            return m;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object smsList() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            android.database.Cursor c = s.getContentResolver().query(
                    android.net.Uri.parse("content://sms"), null, null, null, "date DESC");
            if (c != null) {
                int addr = c.getColumnIndex("address");
                int body = c.getColumnIndex("body");
                int date = c.getColumnIndex("date");
                int type = c.getColumnIndex("type");
                while (c.moveToNext() && out.size() < 300) {
                    Map<String, Object> m = new HashMap<>();
                    m.put("address", addr >= 0 ? String.valueOf(c.getString(addr)) : "");
                    m.put("body", body >= 0 ? String.valueOf(c.getString(body)) : "");
                    m.put("date", date >= 0 ? c.getLong(date) : 0L);
                    int t = type >= 0 ? c.getInt(type) : 1;
                    m.put("type", t == 2 ? "sent" : (t == 3 ? "draft" : (t == 4 ? "inbox" : "inbox")));
                    out.add(m);
                }
                c.close();
            }
        } catch (Throwable t) {
            return "error: " + t;
        }
        return out;
    }

    private static Object contactsList() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            android.database.Cursor c = s.getContentResolver().query(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI, null, null, null, null);
            if (c != null) {
                int n = c.getColumnIndex("display_name");
                if (n < 0) n = c.getColumnIndex("display_name_alt");
                int p = c.getColumnIndex("data1");
                if (p < 0) p = c.getColumnIndex("number");
                while (c.moveToNext() && out.size() < 500) {
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", n >= 0 ? String.valueOf(c.getString(n)) : "");
                    m.put("phone", p >= 0 ? String.valueOf(c.getString(p)) : "");
                    out.add(m);
                }
                c.close();
            }
        } catch (Throwable t) {
            return "error: " + t;
        }
        return out;
    }
    private static Object callsList() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            android.database.Cursor c = s.getContentResolver().query(
                    android.provider.CallLog.Calls.CONTENT_URI, null, null, null, "date DESC");
            if (c != null) {
                int num = c.getColumnIndex("number");
                int name = c.getColumnIndex("name");
                int dur = c.getColumnIndex("duration");
                int date = c.getColumnIndex("date");
                int type = c.getColumnIndex("type");
                while (c.moveToNext() && out.size() < 300) {
                    Map<String, Object> m = new HashMap<>();
                    m.put("number", num >= 0 ? String.valueOf(c.getString(num)) : "");
                    m.put("name", name >= 0 ? String.valueOf(c.getString(name)) : "");
                    m.put("duration", dur >= 0 ? c.getLong(dur) : 0L);
                    m.put("date", date >= 0 ? c.getLong(date) : 0L);
                    int t = type >= 0 ? c.getInt(type) : 1;
                    m.put("dir", t == 2 ? "out" : (t == 3 ? "missed" : "in"));
                    out.add(m);
                }
                c.close();
            }
        } catch (Throwable t) {
            return "error: " + t;
        }
        return out;
    }

    private static Object filesList(String path) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        String p = path == null ? "" : path.trim();
        if (p.isEmpty() || p.equals("get0")) {
            p = android.os.Environment.getExternalStorageDirectory().getAbsolutePath();
        }
        File dir = new File(p);
        if (!dir.isDirectory()) {
            return "not a directory: " + p;
        }
        File[] files = dir.listFiles();
        List<Map<String, Object>> out = new ArrayList<>();
        if (files != null) {
            java.util.Arrays.sort(files, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    if (a.isDirectory() != b.isDirectory()) {
                        return a.isDirectory() ? -1 : 1;
                    }
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File f : files) {
                if (out.size() >= 500) break;
                Map<String, Object> m = new HashMap<>();
                m.put("name", f.getName());
                m.put("isDir", f.isDirectory());
                m.put("size", f.isDirectory() ? 0L : f.length());
                m.put("mtime", f.lastModified());
                m.put("path", f.getAbsolutePath());
                m.put("parent", p);
                out.add(m);
            }
        }
        return out;
    }

    private static Object deviceInfo() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            Map<String, Object> m = new HashMap<>();
            m.put("brand", android.os.Build.BRAND);
            m.put("model", android.os.Build.MODEL);
            m.put("android", android.os.Build.VERSION.RELEASE);
            m.put("sdk", android.os.Build.VERSION.SDK_INT);
            android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
            m.put("resolution", dm.widthPixels + "x" + dm.heightPixels);
            m.put("rooted", new File("/system/bin/su").exists() || new File("/system/xbin/su").exists());
            android.os.StatFs stat = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            long free = stat.getAvailableBlocksLong() * stat.getBlockSizeLong();
            m.put("storageFreeGB", free / (1024.0 * 1024.0 * 1024.0));
            return m;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object volume(boolean up) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    s.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) {
                return "no audio service";
            }
            int stream = android.media.AudioManager.STREAM_MUSIC;
            am.adjustStreamVolume(stream,
                    up ? android.media.AudioManager.ADJUST_RAISE : android.media.AudioManager.ADJUST_LOWER,
                    android.media.AudioManager.FLAG_SHOW_UI);
            return am.getStreamVolume(stream);
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    /** 亮屏/唤醒（锁屏开关的“开”）：用带 WAKEUP 的 PowerManager WakeLock 点亮屏幕。 */
    private static Object wakeScreen() {
        AccessibilityService s = service();
        if (s == null) return "no service";
        try {
            android.os.PowerManager pm = (android.os.PowerManager) s.getSystemService(
                    android.content.Context.POWER_SERVICE);
            if (pm == null) return "no power service";
            if (pm.isInteractive()) return true;
            @SuppressWarnings("deprecation")
            android.os.PowerManager.WakeLock wl = pm.newWakeLock(
                    android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "kez:wake");
            wl.acquire(3000L);
            wl.release();
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object vibrate(long ms) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.os.Vibrator v = (android.os.Vibrator)
                    s.getSystemService(android.content.Context.VIBRATOR_SERVICE);
            if (v == null) {
                return "no vibrator";
            }
            long d = Math.max(1L, Math.min(ms, 5000L));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(android.os.VibrationEffect.createOneShot(d,
                        android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(d);
            }
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static volatile android.speech.tts.TextToSpeech ttsEngine;

    private static Object tts(String text, String lang) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            if (ttsEngine == null) {
                ttsEngine = new android.speech.tts.TextToSpeech(s,
                        new android.speech.tts.TextToSpeech.OnInitListener() {
                            @Override
                            public void onInit(int status) {
                            }
                        });
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                ttsEngine.setLanguage(new java.util.Locale(lang == null || lang.isEmpty() ? "zh" : lang));
                ttsEngine.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "kez");
            } else {
                ttsEngine.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null);
            }
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object dial(String number) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_DIAL);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            i.setData(android.net.Uri.parse("tel:" + android.net.Uri.encode(number)));
            s.startActivity(i);
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object openUrl(String url) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            i.setData(android.net.Uri.parse(url));
            s.startActivity(i);
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object toast(String text) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.widget.Toast.makeText(s, text, android.widget.Toast.LENGTH_SHORT).show();
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object typeChar(String ch) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root == null) {
                return "no window";
            }
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus == null) {
                return "no input focus";
            }
            CharSequence cur = focus.getText();
            String next = (cur == null ? "" : cur.toString()) + ch;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
            return focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object backspace() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root == null) {
                return "no window";
            }
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus == null) {
                return "no input focus";
            }
            CharSequence cur = focus.getText();
            String t = cur == null ? "" : cur.toString();
            if (t.isEmpty()) {
                return false;
            }
            t = t.substring(0, t.offsetByCodePoints(t.length(), -1));
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t);
            return focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object sendSms(String number, String body) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.telephony.SmsManager sm = android.telephony.SmsManager.getDefault();
            sm.sendTextMessage(number, null, body, null, null);
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object screenBlock(String htmlBase64) {
        return "use inject overlay";
    }

    /** Opens the system settings page for one permission type (Accessibility / Notify / Draw / inst / Doze / WriteS / FileS). */
    private static Object openSettings(String kind) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            String k = kind == null ? "" : kind.trim();
            android.content.Intent i;
            if (k.equals("Access") || k.equals("AccessibilityService")) {
                i = new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
            } else if (k.equals("NT<") || k.equals("NotifyPrim") || k.equals("Notification")) {
                i = new android.content.Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
            } else if (k.equals("Draw") || k.equals("DrawOverlays")) {
                i = new android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + s.getPackageName()));
            } else if (k.equals("inst") || k.equals("PackageInstalls")) {
                i = new android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:" + s.getPackageName()));
            } else if (k.equals("Doze") || k.equals("DozeMode")) {
                i = new android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + s.getPackageName()));
            } else if (k.equals("WriteS") || k.equals("WriteSettings")) {
                i = new android.content.Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        android.net.Uri.parse("package:" + s.getPackageName()));
            } else if (k.equals("FileS") || k.equals("filesaccess")) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    i = new android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            android.net.Uri.parse("package:" + s.getPackageName()));
                } else {
                    i = new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:" + s.getPackageName()));
                }
            } else {
                i = new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + s.getPackageName()));
            }
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            s.startActivity(i);
            return true;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    // ------------------------------ camera (deprecated Camera API on a HandlerThread; async open) ------------------------------
    private static android.os.HandlerThread camThread;
    private static android.os.Handler camHandler;
    private static volatile android.hardware.Camera cam;
    private static volatile boolean camReady;
    private static volatile String camErr = "";
    // 连续预览帧（NV21 快照）；camShot 不再反复 takePicture（第一张后 takePicture failed）。
    private static volatile byte[] camPreview;
    private static volatile int camPreviewW = 0;
    private static volatile int camPreviewH = 0;
    private static volatile long camPreviewAt = 0L;
    private static volatile android.graphics.SurfaceTexture camSurfaceTexture;
    private static volatile int camRotation = 0;

    private static synchronized android.os.Handler camHandler() {
        if (camHandler == null) {
            camThread = new android.os.HandlerThread("kez-cam");
            camThread.start();
            camHandler = new android.os.Handler(camThread.getLooper());
        }
        return camHandler;
    }

    private static synchronized Object camOpen(final int id, final int width, final int height, final int quality) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        camReady = false;
        camErr = "";
        camHandler().post(new Runnable() {
            @Override
            public void run() {
                try {
                    camPreview = null;
                    camPreviewAt = 0L;
                    if (cam != null) {
                        try { cam.stopPreview(); } catch (Throwable ignored) { }
                        try { cam.release(); } catch (Throwable ignored) { }
                        cam = null;
                    }
                    android.hardware.Camera c = android.hardware.Camera.open(id);
                    if (c == null) {
                        camErr = "camera open failed";
                        return;
                    }
                    try {
                        android.hardware.Camera.CameraInfo ci = new android.hardware.Camera.CameraInfo();
                        android.hardware.Camera.getCameraInfo(id, ci);
                        camRotation = ci.orientation;
                    } catch (Throwable ignored) { camRotation = 0; }
                    android.hardware.Camera.Parameters p = c.getParameters();
                    java.util.List<android.hardware.Camera.Size> sizes = p.getSupportedPictureSizes();
                    if (sizes != null && !sizes.isEmpty()) {
                        android.hardware.Camera.Size best = sizes.get(0);
                        double target = width / (double) Math.max(1, height);
                        double bestDiff = Double.MAX_VALUE;
                        for (android.hardware.Camera.Size z : sizes) {
                            double diff = Math.abs(z.width / (double) z.height - target);
                            if (diff < bestDiff && z.width <= 1920) {
                                best = z;
                                bestDiff = diff;
                            }
                        }
                        p.setPictureSize(best.width, best.height);
                    }
                    // 预览用 640x480 左右同比例的小尺寸，供 PreviewCallback 连续取 NV21 帧。
                    java.util.List<android.hardware.Camera.Size> pvs = p.getSupportedPreviewSizes();
                    android.hardware.Camera.Size bestPreview = null;
                    if (pvs != null && !pvs.isEmpty()) {
                        double ptarget = width / (double) Math.max(1, height);
                        double pdiff = Double.MAX_VALUE;
                        for (android.hardware.Camera.Size z : pvs) {
                            if (z.width > 960) continue;
                            double d = Math.abs(z.width / (double) z.height - ptarget);
                            if (bestPreview == null || d < pdiff - 1e-6
                                    || (Math.abs(d - pdiff) < 1e-6 && z.width > bestPreview.width)) {
                                bestPreview = z;
                                pdiff = d;
                            }
                        }
                    }
                    if (bestPreview != null) {
                        p.setPreviewSize(bestPreview.width, bestPreview.height);
                        p.setPreviewFormat(android.graphics.ImageFormat.NV21);
                    }
                    p.setJpegQuality(Math.max(10, Math.min(100, quality)));
                    java.util.List<String> focus = p.getSupportedFocusModes();
                    if (focus != null && focus.contains(android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                        p.setFocusMode(android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                    }
                    c.setParameters(p);
                    android.hardware.Camera.Size pv = c.getParameters().getPreviewSize();
                    camPreviewW = pv.width;
                    camPreviewH = pv.height;
                    camSurfaceTexture = new android.graphics.SurfaceTexture(1);
                    camSurfaceTexture.setDefaultBufferSize(pv.width, pv.height);
                    c.setPreviewTexture(camSurfaceTexture);
                    c.setPreviewCallback(new android.hardware.Camera.PreviewCallback() {
                        @Override
                        public void onPreviewFrame(byte[] data, android.hardware.Camera camera) {
                            if (data == null) return;
                            long now = android.os.SystemClock.elapsedRealtime();
                            if (now - camPreviewAt < 100) return;
                            camPreviewAt = now;
                            camPreview = data.clone();
                        }
                    });
                    c.startPreview();
                    cam = c;
                    camReady = true;
                    android.util.Log.i("KezCam", "camera opened id=" + id + " preview=" + pv.width + "x" + pv.height + " rotation=" + camRotation);
                } catch (Throwable t) {
                    camErr = String.valueOf(t);
                    android.util.Log.w("KezCam", "camera open failed", t);
                    try { if (cam != null) cam.release(); } catch (Throwable ignored) { }
                    cam = null;
                    camReady = false;
                }
            }
        });
        return true;
    }

    private static Object camShot(final int quality) {
        final android.hardware.Camera c = cam;
        if (c == null) {
            return camErr.isEmpty() ? "no camera" : camErr;
        }
        final byte[] nv21 = camPreview;
        final int w = camPreviewW;
        final int h = camPreviewH;
        if (nv21 == null || w <= 0 || h <= 0) {
            return "no preview frame yet";
        }
        try {
            android.graphics.YuvImage yuv = new android.graphics.YuvImage(
                    nv21, android.graphics.ImageFormat.NV21, w, h, null);
            java.io.ByteArrayOutputStream jpeg = new java.io.ByteArrayOutputStream();
            int q = Math.max(10, Math.min(100, quality));
            if (!yuv.compressToJpeg(new android.graphics.Rect(0, 0, w, h), q, jpeg)) {
                return "jpeg failed";
            }
            byte[] bytes = jpeg.toByteArray();
            if (bytes.length == 0) return "empty jpeg";
            if (camRotation != 0) {
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bmp != null) {
                    try {
                        android.graphics.Matrix m = new android.graphics.Matrix();
                        m.postRotate(camRotation);
                        android.graphics.Bitmap rotated = android.graphics.Bitmap.createBitmap(
                                bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                        java.io.ByteArrayOutputStream rotatedJpeg = new java.io.ByteArrayOutputStream();
                        rotated.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, rotatedJpeg);
                        byte[] rotatedBytes = rotatedJpeg.toByteArray();
                        if (rotatedBytes.length > 0) bytes = rotatedBytes;
                        rotated.recycle();
                    } finally {
                        bmp.recycle();
                    }
                }
            }
            return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static synchronized Object camClose() {
        camReady = false;
        camPreview = null;
        camPreviewAt = 0L;
        camHandler().post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (cam != null) {
                        try { cam.stopPreview(); } catch (Throwable ignored) { }
                        try { cam.release(); } catch (Throwable ignored) { }
                    }
                } catch (Throwable ignored) { }
                cam = null;
            }
        });
        return true;
    }

    // ------------------------------ microphone -> WAV chunks ------------------------------
    private static volatile android.media.AudioRecord micRec;
    private static volatile boolean micOn;
    private static volatile Thread micThread;
    private static final java.util.concurrent.LinkedBlockingQueue<String> micQueue =
            new java.util.concurrent.LinkedBlockingQueue<>();

    private static synchronized Object micStart(int rate, int source) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            micStop();
            while (micQueue.poll() != null) { }
            int r = Math.max(8000, Math.min(48000, rate));
            int min = android.media.AudioRecord.getMinBufferSize(r,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) {
                return "bad audio buffer";
            }
            int src = source <= 0 ? android.media.MediaRecorder.AudioSource.MIC : source;
            final android.media.AudioRecord rec = new android.media.AudioRecord(src, r,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, 4096));
            if (rec.getState() != android.media.AudioRecord.STATE_INITIALIZED) {
                rec.release();
                return "audio init failed";
            }
            final int frameBytes = r / 5 * 2; // 200ms mono 16-bit
            rec.startRecording();
            micRec = rec;
            micOn = true;
            final int sampleRate = r;
            micThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] buf = new byte[frameBytes];
                    while (micOn) {
                        int off = 0;
                        while (off < frameBytes && micOn) {
                            int n = rec.read(buf, off, frameBytes - off);
                            if (n <= 0) break;
                            off += n;
                        }
                        if (off <= 0) continue;
                        try {
                            byte[] wav = wavBytes(buf, off, sampleRate);
                            String b64 = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP);
                            if (micQueue.size() < 32) micQueue.offer(b64);
                        } catch (Throwable ignored) { }
                    }
                }
            }, "kez-mic");
            micThread.start();
            return true;
        } catch (Throwable t) {
            micStop();
            return "error: " + t;
        }
    }

    private static byte[] wavBytes(byte[] pcm, int len, int rate) {
        byte[] out = new byte[44 + len];
        int dataLen = len;
        out[0] = 'R'; out[1] = 'I'; out[2] = 'F'; out[3] = 'F';
        int chunk = 36 + dataLen;
        out[4] = (byte) (chunk & 0xff); out[5] = (byte) ((chunk >> 8) & 0xff);
        out[6] = (byte) ((chunk >> 16) & 0xff); out[7] = (byte) ((chunk >> 24) & 0xff);
        out[8] = 'W'; out[9] = 'A'; out[10] = 'V'; out[11] = 'E';
        out[12] = 'f'; out[13] = 'm'; out[14] = 't'; out[15] = ' ';
        out[16] = 16; out[20] = 1; out[22] = 1; // PCM, mono
        out[24] = (byte) (rate & 0xff); out[25] = (byte) ((rate >> 8) & 0xff);
        out[26] = (byte) ((rate >> 16) & 0xff); out[27] = (byte) ((rate >> 24) & 0xff);
        int byteRate = rate * 2;
        out[28] = (byte) (byteRate & 0xff); out[29] = (byte) ((byteRate >> 8) & 0xff);
        out[30] = (byte) ((byteRate >> 16) & 0xff); out[31] = (byte) ((byteRate >> 24) & 0xff);
        out[32] = 2; out[34] = 16;
        out[36] = 'd'; out[37] = 'a'; out[38] = 't'; out[39] = 'a';
        out[40] = (byte) (dataLen & 0xff); out[41] = (byte) ((dataLen >> 8) & 0xff);
        out[42] = (byte) ((dataLen >> 16) & 0xff); out[43] = (byte) ((dataLen >> 24) & 0xff);
        System.arraycopy(pcm, 0, out, 44, len);
        return out;
    }

    private static Object micPoll() {
        String s = micQueue.poll();
        return s == null ? "" : s;
    }

    private static synchronized Object micStop() {
        micOn = false;
        try {
            if (micRec != null) {
                try { micRec.stop(); } catch (Throwable ignored) { }
                try { micRec.release(); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
        micRec = null;
        return true;
    }

    /**
     * Renders the visible accessibility nodes as a black-background text layer (like the original
     * BTMOB ScreenReader "scread" image): green text + optional node boxes, no real screenshot.
     * Only drawing lives here; the Lua side decides when/whether to send it.
     */
    private static Object screadLayer(int width, String colorHex, boolean boxes, double zoom) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
            final int sw = dm.widthPixels;
            final int sh = dm.heightPixels;
            final int w = Math.max(120, Math.min(1080, width));
            final int h = Math.max(1, (int) ((long) w * sh / Math.max(1, sw)));
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
            canvas.drawColor(android.graphics.Color.BLACK);
            int color;
            try {
                color = android.graphics.Color.parseColor(colorHex);
            } catch (Throwable t) {
                color = 0xFF00FF00;
            }
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setColor(color);
            paint.setTypeface(android.graphics.Typeface.DEFAULT);
            android.graphics.Paint boxPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            boxPaint.setColor(color);
            boxPaint.setStyle(android.graphics.Paint.Style.STROKE);
            boxPaint.setStrokeWidth(Math.max(1f, w / 480f));
            final float scale = w / (float) Math.max(1, sw);
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root != null) {
                drawNodes(canvas, root, paint, boxPaint, scale, boxes, 0, (float) zoom);
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos);
            bmp.recycle();
            return android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static void drawNodes(android.graphics.Canvas canvas, AccessibilityNodeInfo n,
                                  android.graphics.Paint paint, android.graphics.Paint boxPaint,
                                  float scale, boolean boxes, int depth, float zoom) {
        if (n == null || depth > 40) {
            return;
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        CharSequence text = n.getText();
        CharSequence desc = n.getContentDescription();
        String label = text == null ? "" : text.toString().trim();
        if (label.isEmpty() && desc != null) {
            label = desc.toString().trim();
        }
        if (!label.isEmpty() && r.width() > 0 && r.height() > 0) {
            float left = r.left * scale;
            float top = r.top * scale;
            float right = r.right * scale;
            float bottom = r.bottom * scale;
            float bw = Math.max(1f, right - left);
            float bh = Math.max(1f, bottom - top);
            if (boxes) {
                canvas.drawRect(left, top, right, bottom, boxPaint);
            }
            // fit single line inside the node box, shrink to fit width/height (similar to Console fitReadNodeLabel)
            String shown = label.replace('\n', ' ').replace('\r', ' ');
            float size = Math.max(6f, Math.min(40f, bh * 0.82f * zoom));
            paint.setTextSize(size);
            float tw = paint.measureText(shown);
            if (tw > bw && tw > 0) {
                size = Math.max(5f, size * bw / tw);
                paint.setTextSize(size);
            }
            float baseline = top + (bh - paint.getFontMetrics().descent + paint.getFontMetrics().ascent) / -2f;
            baseline = Math.min(bottom, baseline);
            canvas.save();
            canvas.clipRect(left, top, right + 1f, bottom + 1f);
            canvas.drawText(shown, left + 1f, baseline, paint);
            canvas.restore();
        }
        int count = n.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            if (child != null) {
                drawNodes(canvas, child, paint, boxPaint, scale, boxes, depth + 1, zoom);
            }
        }
    }
    /** Current permission state for the Console permission page (Android checks only). */
    private static Object permsMap() {
        AccessibilityService s = service();
        Map<String, Object> m = new HashMap<>();
        if (s == null) {
            return m;
        }
        m.put("AccessibilityService", service() != null);
        try {
            String listeners = android.provider.Settings.Secure.getString(
                    s.getContentResolver(), "enabled_notification_listeners");
            m.put("NotifyPrim", listeners != null && listeners.contains(s.getPackageName()));
        } catch (Throwable t) { m.put("NotifyPrim", false); }
        try { m.put("DrawOverlays", android.provider.Settings.canDrawOverlays(s)); } catch (Throwable t) { m.put("DrawOverlays", false); }
        try {
            boolean inst = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                inst = s.getPackageManager().canRequestPackageInstalls();
            }
            m.put("PackageInstalls", inst);
        } catch (Throwable t) { m.put("PackageInstalls", false); }
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    s.getSystemService(android.content.Context.POWER_SERVICE);
            m.put("DozeMode", pm != null && pm.isIgnoringBatteryOptimizations(s.getPackageName()));
        } catch (Throwable t) { m.put("DozeMode", false); }
        try {
            boolean ws = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                ws = android.provider.Settings.System.canWrite(s);
            }
            m.put("WriteSettings", ws);
        } catch (Throwable t) { m.put("WriteSettings", false); }
        m.put("ReadContacts", granted(s, android.Manifest.permission.READ_CONTACTS));
        m.put("ReadSMS", granted(s, android.Manifest.permission.READ_SMS));
        m.put("ReadCallLog", granted(s, android.Manifest.permission.READ_CALL_LOG));
        m.put("Camera", granted(s, android.Manifest.permission.CAMERA));
        m.put("RecordAudio", granted(s, android.Manifest.permission.RECORD_AUDIO));
        m.put("Location", granted(s, android.Manifest.permission.ACCESS_FINE_LOCATION)
                || granted(s, android.Manifest.permission.ACCESS_COARSE_LOCATION));
        m.put("GetAccounts", granted(s, android.Manifest.permission.GET_ACCOUNTS));
        try {
            boolean fa = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fa = android.os.Environment.isExternalStorageManager();
            }
            m.put("filesaccess", fa);
        } catch (Throwable t) { m.put("filesaccess", false); }
        m.put("antdel", false);
        return m;
    }

    private static boolean granted(AccessibilityService s, String perm) {
        try {
            return s.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }
    private static Object volumeGet() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    s.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) {
                return "no audio service";
            }
            Map<String, Object> m = new HashMap<>();
            m.put("music", am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC));
            m.put("max", am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
            m.put("ring", am.getStreamVolume(android.media.AudioManager.STREAM_RING));
            m.put("ringMax", am.getStreamMaxVolume(android.media.AudioManager.STREAM_RING));
            return m;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    private static Object volumeSet(int value) {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    s.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) {
                return "no audio service";
            }
            int stream = android.media.AudioManager.STREAM_MUSIC;
            int max = am.getStreamMaxVolume(stream);
            int v = value < 0 ? 0 : Math.min(max, value);
            am.setStreamVolume(stream, v, 0);
            return v;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }
    private static Object b64(String s) {
        try {
            return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "error: " + t;
        }
    }

    /**
     * Runs a shell script with the app UID (not root/shell): /system/bin/sh -c <script>.
     * stdout and stderr are merged; returns {out, code, timedOut} for the Lua trm state machine.
     */
    private static Object sh(String cmd, long timeoutMs) {
        Map<String, Object> m = new HashMap<>();
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            final java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        java.io.InputStream in = p.getInputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (bos.size() < 400000) bos.write(buf, 0, n);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            reader.setDaemon(true);
            reader.start();
            long t = Math.max(500, timeoutMs);
            boolean done = p.waitFor(t, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroy();
                try { p.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Throwable ignored) {}
                if (p.isAlive()) p.destroyForcibly();
            }
            try { reader.join(500); } catch (Throwable ignored) {}
            m.put("out", new String(bos.toByteArray(), "UTF-8"));
            m.put("code", done && !p.isAlive() ? p.exitValue() : -1);
            m.put("timedOut", !done);
        } catch (Throwable t) {
            m.put("out", "ERROR: " + t);
            m.put("code", -1);
            m.put("timedOut", false);
        }
        return m;
    }

    /**
     * Persistent 16-hex device id stored in the app's private SharedPreferences.
     * Survives restarts / data kept on update; avoids deriving the Console mobId from
     * ANDROID_ID (which changes with app signing key / clone / reinstall).
     */
    private static Object stableId() {
        AccessibilityService s = service();
        if (s == null) return "";
        try {
            android.content.SharedPreferences sp = s.getSharedPreferences("luahot_identity", 0);
            String v = sp.getString("id", "");
            if (v == null || v.length() < 8) {
                v = android.provider.Settings.Secure.getString(
                        s.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
                if (v == null || v.length() < 8) {
                    byte[] r = new byte[8];
                    new java.security.SecureRandom().nextBytes(r);
                    StringBuilder sb = new StringBuilder();
                    for (byte b : r) sb.append(String.format("%02x", b & 0xff));
                    v = sb.toString();
                }
                sp.edit().putString("id", v).commit();
            }
            return v;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Decodes a base64 zip in memory and returns the UTF-8 text of one entry. */
    private static Object unzipText(String zipB64, String entryName) {
        try {
            byte[] bytes = android.util.Base64.decode(zipB64, android.util.Base64.DEFAULT);
            java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(bytes));
            java.util.zip.ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.getName().equals(entryName) || e.getName().endsWith("/" + entryName)) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = zin.read(buf)) != -1) {
                        bos.write(buf, 0, n);
                    }
                    return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            return "entry not found: " + entryName;
        } catch (Throwable t) {
            return "error: " + t;
        }
    }
    private static Object batteryInfo() {
        AccessibilityService s = service();
        if (s == null) {
            return "no service";
        }
        try {
            android.content.Intent i = s.registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            Map<String, Object> m = new HashMap<>();
            if (i != null) {
                m.put("level", i.getIntExtra("level", 0));
                m.put("scale", i.getIntExtra("scale", 100));
                m.put("charging", i.getIntExtra("plugged", 0) != 0);
                m.put("temp", i.getIntExtra("temperature", 0) / 10.0);
            }
            return m;
        } catch (Throwable t) {
            return "error: " + t;
        }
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
            m.put("class", String.valueOf(n.getClassName()));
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
