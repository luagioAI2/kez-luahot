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
            int cur = am.getStreamVolume(stream);
            int max = am.getStreamMaxVolume(stream);
            int next = Math.max(0, Math.min(max, cur + (up ? 1 : -1)));
            am.setStreamVolume(stream, next, 0);
            return next;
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

    private static Object b64(String s) {
        try {
            return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "error: " + t;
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
