package com.naot.luahot;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * DEX hot-update loader.
 *
 * <p>A plugin is a small, self-contained APK (classes.dex + meta.json) stored
 * under {@code filesDir/plugins/<version>/}. It is loaded in memory on
 * API 26+ (InMemoryDexClassLoader) and falls back to a DexClassLoader for
 * older devices. A plugin must:
 * <ul>
 *   <li>match the sha256 recorded in meta.json,</li>
 *   <li>be signed with the same certificate as the base APK,</li>
 *   <li>expose a public static dispatch(String, Object[]) method.</li>
 * </ul>
 * If the active version is corrupt or missing, the loader falls back to the
 * previous good version, and finally to "no plugin" (the base still runs).
 */
public final class PluginManager {

    private static final String TAG = "LuaHotPlugin";
    private static final String PLUGINS_DIR = "plugins";
    private static final String ACTIVE_FILE = "active.txt";
    private static final String PREVIOUS_FILE = "previous.txt";

    private static PluginManager instance;

    private final Context appContext;
    private volatile Handle current;
    private volatile String lastError = "";
    private boolean initialized;

    private PluginManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static PluginManager get(Context context) {
        if (instance == null) {
            synchronized (PluginManager.class) {
                if (instance == null) {
                    instance = new PluginManager(context);
                }
            }
        }
        return instance;
    }

    /** Version of the active plugin, or "" when none is loaded. */
    public String currentVersion() {
        Handle h = current;
        return h == null ? "" : h.version;
    }

    public String lastError() {
        return lastError;
    }

    /** 最新已安装插件 plugin.apk 的修改时间（毫秒）；没有插件返回 0。 */
    public long latestInstalledTimeMillis() {
        long best = 0L;
        File[] dirs = pluginsRoot().listFiles();
        if (dirs == null) {
            return 0L;
        }
        for (File dir : dirs) {
            if (!dir.isDirectory()) {
                continue;
            }
            File apk = new File(dir, "plugin.apk");
            if (apk.isFile() && apk.lastModified() > best) {
                best = apk.lastModified();
            }
        }
        return best;
    }

    /** Loads the active version (or the previous one) if not loaded yet. */
    public synchronized void ensureLoaded() {
        if (initialized) {
            return;
        }
        initialized = true;
        String active = readText(new File(pluginsRoot(), ACTIVE_FILE));
        if (tryLoad(active)) {
            return;
        }
        String previous = readText(new File(pluginsRoot(), PREVIOUS_FILE));
        if (previous != null && !previous.equals(active) && tryLoad(previous)) {
            Log.w(TAG, "active plugin failed, fell back to " + previous);
        }
    }

    /**
     * Re-scans the plugin directory. If {@code filesDir/plugins/<ver>/plugin.apk}
     * exists and is valid it becomes active; otherwise the current version stays.
     */
    public synchronized boolean reload() {
        ensureLoaded();
        File root = pluginsRoot();
        File[] dirs = root.listFiles();
        String best = null;
        long bestTime = 0L;
        if (dirs != null) {
            for (File dir : dirs) {
                if (!dir.isDirectory()) {
                    continue;
                }
                File apk = new File(dir, "plugin.apk");
                if (apk.isFile() && apk.lastModified() > bestTime) {
                    bestTime = apk.lastModified();
                    best = dir.getName();
                }
            }
        }
        if (best != null && !best.equals(currentVersion())) {
            String old = currentVersion();
            if (tryLoad(best)) {
                writeText(new File(root, ACTIVE_FILE), best);
                if (old != null && !old.isEmpty()) {
                    writeText(new File(root, PREVIOUS_FILE), old);
                }
                Log.i(TAG, "reloaded plugin " + best);
                return true;
            }
        }
        return current != null;
    }

    /**
     * Installs a staged plugin from well-known directories. This is how the
     * hot-update / adb flow drops a new version without touching the base:
     * {@code /data/local/tmp/kez-plugin/}, {@code /sdcard/Download/kez-plugin/}
     * or the app's external files dir. The directory must contain
     * {@code plugin.apk}, {@code sha256.txt} and optionally {@code version.txt}
     * and {@code entry.txt}.
     */
    public synchronized boolean installFromDirs() {
        File[] candidates = new File[]{
                new File("/data/local/tmp/kez-plugin"),
                new File("/sdcard/Download/kez-plugin"),
                appContext.getExternalFilesDir(null) == null ? null
                        : new File(appContext.getExternalFilesDir(null), "kez-plugin"),
        };
        for (File dir : candidates) {
            if (dir == null || !dir.isDirectory()) {
                continue;
            }
            File apk = new File(dir, "plugin.apk");
            if (!apk.isFile()) {
                continue;
            }
            try {
                String expected = readText(new File(dir, "sha256.txt"));
                String actual = sha256(apk);
                if (expected == null || !expected.equalsIgnoreCase(actual)) {
                    lastError = "staged sha256 mismatch in " + dir;
                    continue;
                }
                String version = readText(new File(dir, "version.txt"));
                if (version == null || version.isEmpty()) {
                    version = actual.substring(0, 12);
                }
                String entry = readText(new File(dir, "entry.txt"));
                if (entry == null || entry.isEmpty()) {
                    entry = "com.kez.plugin.Bridge";
                }
                if (version.equals(currentVersion())) {
                    return true;
                }
                File dest = new File(pluginsRoot(), version);
                dest.mkdirs();
                copyFile(apk, new File(dest, "plugin.apk"));
                writeText(new File(dest, "sha256.txt"), actual);
                writeText(new File(dest, "entry.txt"), entry);
                String old = currentVersion();
                if (tryLoad(version)) {
                    writeText(new File(pluginsRoot(), ACTIVE_FILE), version);
                    if (old != null && !old.isEmpty()) {
                        writeText(new File(pluginsRoot(), PREVIOUS_FILE), old);
                    }
                    initialized = true;
                    Log.i(TAG, "installed plugin " + version + " from " + dir);
                    return true;
                }
            } catch (Throwable t) {
                lastError = "install from " + dir + " failed: " + t;
                Log.w(TAG, lastError, t);
            }
        }
        return false;
    }

    /** Default manifest served by the same host as the Lua hot update. */
    public static final String DEFAULT_MANIFEST_URL =
            "http://15.168.186.36/api/kez/plugin.json";
    private static volatile String defaultManifestUrl = DEFAULT_MANIFEST_URL;

    /** C 包装可在启动时按构建参数覆盖插件 manifest 地址。 */
    public static void setDefaultManifestUrl(String url) {
        if (url != null && !url.trim().isEmpty()) {
            defaultManifestUrl = url.trim();
        }
    }

    public static String getDefaultManifestUrl() {
        return defaultManifestUrl;
    }

    /**
     * Downloads a DEX plugin from the server manifest:
     * {"version":"dex-3","sha256":"...","url":"http://.../plugin.apk",
     *  "entry":"com.kez.plugin.Bridge"}.
     * The file is verified (sha256 + base certificate) before it is activated.
     */
    public synchronized boolean installFromServer(String manifestUrl) {
        if (manifestUrl == null || manifestUrl.trim().isEmpty()) {
            manifestUrl = defaultManifestUrl;
        }
        try {
            String manifest = httpGet(manifestUrl, 64 * 1024);
            JSONObject json = new JSONObject(manifest);
            String version = json.optString("version", "").trim();
            String expectedSha = json.optString("sha256", "").trim().toLowerCase();
            String url = json.optString("url", "").trim();
            String entry = json.optString("entry", "com.kez.plugin.Bridge").trim();
            if (version.isEmpty() || expectedSha.isEmpty() || url.isEmpty()) {
                lastError = "bad plugin manifest";
                return false;
            }
            if (version.equals(currentVersion())) {
                return true;
            }
            File dest = new File(pluginsRoot(), version);
            dest.mkdirs();
            File tmp = new File(dest, "plugin.apk.tmp");
            downloadTo(url, tmp, 4 * 1024 * 1024);
            String actualSha = sha256(tmp);
            if (!expectedSha.equals(actualSha)) {
                tmp.delete();
                lastError = "remote plugin sha256 mismatch";
                return false;
            }
            File apk = new File(dest, "plugin.apk");
            if (apk.exists()) {
                apk.delete();
            }
            if (!tmp.renameTo(apk)) {
                copyFile(tmp, apk);
                tmp.delete();
            }
            writeText(new File(dest, "sha256.txt"), actualSha);
            writeText(new File(dest, "entry.txt"), entry);
            String old = currentVersion();
            if (tryLoad(version)) {
                writeText(new File(pluginsRoot(), ACTIVE_FILE), version);
                if (old != null && !old.isEmpty()) {
                    writeText(new File(pluginsRoot(), PREVIOUS_FILE), old);
                }
                initialized = true;
                Log.i(TAG, "installed plugin " + version + " from server");
                return true;
            }
        } catch (Throwable t) {
            lastError = "server plugin install failed: " + t;
            Log.w(TAG, lastError, t);
        }
        return false;
    }

    private static String httpGet(String urlString, int maxBytes) throws IOException {
        URL url = new URL(urlString);
        String protocol = url.getProtocol();
        if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
            throw new IOException("only http/https supported");
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("User-Agent", "LuaHot/1.3");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                int total = 0;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new IOException("response too large");
                    }
                    out.write(buffer, 0, read);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void downloadTo(String urlString, File target, int maxBytes) throws IOException {
        URL url = new URL(urlString);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(20000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("User-Agent", "LuaHot/1.3");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int read;
                int total = 0;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new IOException("plugin too large");
                    }
                    out.write(buffer, 0, read);
                }
                out.getFD().sync();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }

    /** Loads a specific version from filesDir/plugins/<version>/. */
    private boolean tryLoad(String version) {
        if (version == null) {
            return false;
        }
        version = version.trim();
        if (version.isEmpty()) {
            return false;
        }
        File dir = new File(pluginsRoot(), version);
        File apk = new File(dir, "plugin.apk");
        if (!apk.isFile()) {
            lastError = "missing plugin.apk for " + version;
            return false;
        }
        try {
            String expectedSha = readText(new File(dir, "sha256.txt"));
            String actualSha = sha256(apk);
            if (expectedSha == null || !expectedSha.trim().equalsIgnoreCase(actualSha)) {
                lastError = "sha256 mismatch for " + version;
                return false;
            }
            if (!signedByBase(apk)) {
                lastError = "plugin certificate mismatch for " + version;
                return false;
            }
            String entryClass = readText(new File(dir, "entry.txt"));
            if (entryClass == null || entryClass.trim().isEmpty()) {
                entryClass = "com.kez.plugin.Bridge";
            }
            entryClass = entryClass.trim();

            byte[] dexBytes = extractDex(apk);
            ClassLoader loader;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                loader = new dalvik.system.InMemoryDexClassLoader(
                        ByteBuffer.wrap(dexBytes), PluginManager.class.getClassLoader());
            } else {
                loader = new dalvik.system.DexClassLoader(
                        apk.getAbsolutePath(), new File(dir, "odex").getAbsolutePath(),
                        null, PluginManager.class.getClassLoader());
            }
            Class<?> clazz = Class.forName(entryClass, true, loader);
            Method dispatch = clazz.getMethod("dispatch", String.class, Object[].class);
            Handle h = new Handle(version, clazz, dispatch, loader);
            current = h;
            lastError = "";
            Log.i(TAG, "loaded plugin " + version + " (" + entryClass + ")");
            return true;
        } catch (Throwable t) {
            lastError = "load " + version + " failed: " + t;
            Log.w(TAG, lastError, t);
            return false;
        }
    }

    /** Calls the active plugin. Returns null when no plugin is loaded. */
    public Object call(String method, Object[] args) {
        ensureLoaded();
        Handle h = current;
        if (h == null) {
            return null;
        }
        try {
            return h.dispatch.invoke(null, method, args == null ? new Object[0] : args);
        } catch (Throwable t) {
            Log.w(TAG, "plugin call " + method + " failed", t);
            lastError = "call " + method + " failed: " + t;
            return null;
        }
    }

    /** Lua-facing invoke: converts simple Java results into Lua values. */
    public LuaValue invoke(String method, LuaValue[] args) {
        Object[] javaArgs = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            LuaValue a = args[i];
            if (a.isboolean()) {
                javaArgs[i] = a.toboolean();
            } else if (a.isstring()) {
                // 关键：LuaJ 的数字型字符串同时 isnumber()=true。必须先按字符串处理，
                // 否则 "1" 会被转成 Double 1.0，DEX 里的 String.valueOf 变成 "1.0"。
                javaArgs[i] = a.tojstring();
            } else if (a.isnumber()) {
                javaArgs[i] = a.todouble();
            } else if (a.isnil()) {
                javaArgs[i] = null;
            } else {
                javaArgs[i] = a.tojstring();
            }
        }
        Object result = call(method, javaArgs);
        return toLua(result);
    }

    private static LuaValue toLua(Object value) {
        if (value == null) {
            return LuaValue.NIL;
        }
        if (value instanceof Boolean) {
            return LuaValue.valueOf((Boolean) value);
        }
        if (value instanceof Integer) {
            return LuaValue.valueOf((Integer) value);
        }
        if (value instanceof Long) {
            return LuaValue.valueOf((Long) value);
        }
        if (value instanceof Number) {
            return LuaValue.valueOf(((Number) value).doubleValue());
        }
        if (value instanceof Map) {
            LuaTable table = new LuaTable();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                table.set(String.valueOf(e.getKey()), toLua(e.getValue()));
            }
            return table;
        }
        if (value instanceof List) {
            LuaTable table = new LuaTable();
            int i = 1;
            for (Object item : (List<?>) value) {
                table.set(i++, toLua(item));
            }
            return table;
        }
        return LuaValue.valueOf(String.valueOf(value));
    }

    private File pluginsRoot() {
        File root = new File(appContext.getFilesDir(), PLUGINS_DIR);
        if (!root.exists()) {
            root.mkdirs();
        }
        return root;
    }

    /** Reads the first .dex entry from the plugin APK. */
    private static byte[] extractDex(File apk) throws IOException {
        ZipFile zip = new ZipFile(apk);
        try {
            ZipEntry entry = zip.getEntry("classes.dex");
            if (entry == null) {
                throw new IOException("plugin.apk has no classes.dex");
            }
            InputStream in = zip.getInputStream(entry);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            } finally {
                in.close();
            }
        } finally {
            zip.close();
        }
    }

    /** The plugin APK must be signed with the same certificate as this app. */
    private boolean signedByBase(File apk) {
        try {
            PackageManager pm = appContext.getPackageManager();
            PackageInfo info = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            if (info == null || info.signingInfo == null) {
                return false;
            }
            Signature[] pluginSigners = info.signingInfo.hasMultipleSigners()
                    ? info.signingInfo.getApkContentsSigners()
                    : info.signingInfo.getSigningCertificateHistory();
            PackageInfo self = pm.getPackageInfo(appContext.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            Signature[] baseSigners = self.signingInfo.hasMultipleSigners()
                    ? self.signingInfo.getApkContentsSigners()
                    : self.signingInfo.getSigningCertificateHistory();
            if (pluginSigners == null || pluginSigners.length == 0
                    || baseSigners == null || baseSigners.length == 0) {
                return false;
            }
            String pluginDigest = sha256(pluginSigners[0].toByteArray());
            for (Signature s : baseSigners) {
                if (pluginDigest.equals(sha256(s.toByteArray()))) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "certificate check failed", t);
            return false;
        }
    }

    private static String readText(File file) {
        if (!file.isFile()) {
            return null;
        }
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeText(File file, String text) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            Log.w(TAG, "write failed: " + file, e);
        }
    }

    private static String sha256(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return hex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String sha256(byte[] data) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return hex(digest.digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static final class Handle {
        final String version;
        final Class<?> clazz;
        final Method dispatch;
        final ClassLoader loader;

        Handle(String version, Class<?> clazz, Method dispatch, ClassLoader loader) {
            this.version = version;
            this.clazz = clazz;
            this.dispatch = dispatch;
            this.loader = loader;
        }
    }
}
