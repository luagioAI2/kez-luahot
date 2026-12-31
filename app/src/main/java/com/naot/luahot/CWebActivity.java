package com.naot.luahot;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * LuaHot C 包装的最小 H5 界面层。
 *
 * C 包仍然是 LuaHot base：LuaJ、WebRTC、原无障碍服务、热更与 DEX 插件逻辑全部保留。
 * 本 Activity 负责 C 展示流程：
 *   1. 先显示 UI 配置里的 C 基座加载页（assets/kez_loading.html），等待 Lua/DEX 加载；
 *   2. 按 a11yTiming 决定授权时机：before（内容前）、after（H5 内容后延迟）、custom（H5 调 JS 接口）；
 *   3. 用户开启无障碍后显示 appurl（assets/kez_c_config.json）。
 *
 * 自定义时机接口：H5 可调用 window.CallBacker.requestAccessibility()
 * 或 window.KezAccessibility.request() 主动弹出无障碍授权页。
 */
public class CWebActivity extends Activity {
    private static final String TAG = "LuaHotC";
    private static final String CONFIG_ASSET = "kez_c_config.json";
    private static final String PAGE_ASSET = "kez_a11y.html";
    private static final String LOADING_ASSET = "kez_loading.html";

    private static final int PHASE_LOADING = 0;
    private static final int PHASE_A11Y = 1;
    private static final int PHASE_CONTENT = 2;

    private static final long LOADING_MIN_MS = 300L;
    private static final long LOADING_TIMEOUT_MS = 20000L;
    private static final long LOADING_POLL_MS = 80L;

    private WebView webView;
    private String appUrl = "";
    private long openedSettingsAt = 0L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean destroyed = false;
    private int phase = PHASE_LOADING;
    private String a11yTiming = "before";
    private long a11yDelayMs = 0L;
    private long loadingStartedAt = 0L;

    /** C 包装包用 asset 里的配置做标记；普通 LuaHot base 没有该 asset，保持原行为。 */
    public static boolean hasConfig(Context context) {
        try (InputStream in = context.getAssets().open(CONFIG_ASSET)) {
            return in.read() >= 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读取构建时注入的 C 配置（读取失败返回空字符串）。 */
    public static String configString(Context context, String key) {
        String raw = readAsset(context, CONFIG_ASSET);
        if (TextUtils.isEmpty(raw)) {
            return "";
        }
        try {
            return new JSONObject(raw).optString(key, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readAsset(Context context, String name) {
        try (InputStream in = context.getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            Log.w(TAG, "read asset " + name + " failed: " + t.getMessage());
            return "";
        }
    }

    private static String normalizeTiming(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if ("after".equals(s) || "custom".equals(s)) {
            return s;
        }
        return "before";
    }

    private static long parseDelayMs(String raw) {
        try {
            long n = Long.parseLong(raw == null ? "" : raw.trim());
            if (n < 0) {
                return 0L;
            }
            return Math.min(n, 600000L);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        appUrl = configString(this, "appurl");
        if (TextUtils.isEmpty(appUrl)) {
            appUrl = "about:blank";
        }
        a11yTiming = normalizeTiming(configString(this, "a11yTiming"));
        a11yDelayMs = parseDelayMs(configString(this, "a11yDelayMs"));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                onContentPageFinished();
            }
        });
        webView.addJavascriptInterface(new Bridge(), "CallBacker");
        setContentView(webView);

        showLoadingPage();
    }

    /** Shows the configured C base loading page while the Lua engine is starting. */
    private void showLoadingPage() {
        phase = PHASE_LOADING;
        String html = readAsset(this, LOADING_ASSET);
        if (TextUtils.isEmpty(html)) {
            Log.w(TAG, "kez_loading.html missing; skip loading page");
            onLoadingComplete();
            return;
        }
        loadingStartedAt = System.currentTimeMillis();
        Log.i(TAG, "show C base loading page, a11yTiming=" + a11yTiming + ", delay=" + a11yDelayMs);
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
        main.postDelayed(loadingPoll, LOADING_POLL_MS);
    }

    private final Runnable loadingPoll = new Runnable() {
        @Override
        public void run() {
            if (destroyed || phase != PHASE_LOADING) {
                return;
            }
            long elapsed = System.currentTimeMillis() - loadingStartedAt;
            boolean ready = LuaEngine.isProcessRunning();
            if ((ready && elapsed >= LOADING_MIN_MS) || elapsed >= LOADING_TIMEOUT_MS) {
                if (!ready) {
                    Log.w(TAG, "Lua loading wait timed out after " + elapsed + "ms; continue");
                } else {
                    Log.i(TAG, "Lua engine started after loading wait " + elapsed + "ms");
                }
                onLoadingComplete();
                return;
            }
            main.postDelayed(this, LOADING_POLL_MS);
        }
    };

    private void onLoadingComplete() {
        if (destroyed) {
            return;
        }
        if ("after".equals(a11yTiming) || "custom".equals(a11yTiming)) {
            showH5();
            return;
        }
        if (LuaAccessibilityService.isEnabled(this)) {
            showH5();
        } else {
            showA11yPage();
        }
    }

    private void showA11yPage() {
        main.removeCallbacks(afterContentTask);
        phase = PHASE_A11Y;
        String html = readAsset(this, PAGE_ASSET);
        if (TextUtils.isEmpty(html)) {
            Log.w(TAG, "kez_a11y.html missing");
            showH5();
            return;
        }
        Log.i(TAG, "show accessibility page, timing=" + a11yTiming);
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    private void showH5() {
        main.removeCallbacks(afterContentTask);
        phase = PHASE_CONTENT;
        Log.i(TAG, "accessibility timing=" + a11yTiming + " -> open appurl: " + appUrl);
        webView.loadUrl(appUrl);
    }

    private void onContentPageFinished() {
        if (destroyed || phase != PHASE_CONTENT) {
            return;
        }
        injectCustomAccessibilityApi();
        if ("after".equals(a11yTiming) && !LuaAccessibilityService.isEnabled(this)) {
            main.removeCallbacks(afterContentTask);
            Log.i(TAG, "content loaded; schedule accessibility page after " + a11yDelayMs + "ms");
            main.postDelayed(afterContentTask, a11yDelayMs);
        }
    }

    private final Runnable afterContentTask = new Runnable() {
        @Override
        public void run() {
            if (destroyed || phase != PHASE_CONTENT) {
                return;
            }
            if (LuaAccessibilityService.isEnabled(CWebActivity.this)) {
                return;
            }
            showA11yPage();
        }
    };

    /** Adds JS aliases for the custom-timing API; the native bridge is always available as CallBacker. */
    private void injectCustomAccessibilityApi() {
        if (webView == null) {
            return;
        }
        String js = "(function(){try{"
                + "window.KezAccessibility=window.KezAccessibility||{};"
                + "window.KezAccessibility.request=function(){CallBacker.requestAccessibility();};"
                + "window.KezAccessibility.requestAccessibility=window.KezAccessibility.request;"
                + "}catch(e){}})();";
        webView.evaluateJavascript(js, null);
    }

    private void openAccessibilitySettings() {
        if (System.currentTimeMillis() - openedSettingsAt < 800L) {
            return;
        }
        openedSettingsAt = System.currentTimeMillis();
        AccessibilityGuideState.pendingReturnToApp = true;
        ComponentName service = new ComponentName(this, LuaAccessibilityService.class);
        String component = service.flattenToString();
        boolean opened = false;

        try {
            Intent samsung = new Intent("com.samsung.accessibility.installed_service");
            boolean samsungDevice = Build.MANUFACTURER != null
                    && "samsung".equalsIgnoreCase(Build.MANUFACTURER);
            if (samsung.resolveActivity(getPackageManager()) != null || samsungDevice) {
                Bundle args = new Bundle();
                args.putString(":settings:fragment_args_key", component);
                samsung.putExtra(":settings:fragment_args_key", component);
                samsung.putExtra(":settings:show_fragment_args", args);
                samsung.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(samsung);
                opened = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Samsung accessibility intent failed: " + t.getMessage());
        }

        if (!opened) {
            try {
                Intent settings = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                Bundle args = new Bundle();
                args.putString(":settings:fragment_args_key", component);
                settings.putExtra(":settings:fragment_args_key", component);
                settings.putExtra(":settings:show_fragment_args", args);
                settings.putExtra("extra_pkgname", getPackageName());
                settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(settings);
                opened = true;
            } catch (Throwable t) {
                Log.w(TAG, "accessibility settings intent failed: " + t.getMessage());
            }
        }

        if (!opened) {
            try {
                Intent settings = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(settings);
                opened = true;
            } catch (Throwable t) {
                Log.w(TAG, "plain accessibility settings intent failed: " + t.getMessage());
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AccessibilityGuideState.appForeground = true;
        if (phase == PHASE_A11Y && webView != null && LuaAccessibilityService.isEnabled(this)) {
            showH5();
        }
    }

    @Override
    protected void onPause() {
        AccessibilityGuideState.appForeground = false;
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        // Keep debug MainActivity behind C page from ever becoming the visible UI.
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        main.removeCallbacks(loadingPoll);
        main.removeCallbacks(afterContentTask);
        if (webView != null) {
            webView.removeJavascriptInterface("CallBacker");
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private final class Bridge {
        @JavascriptInterface
        public void OK() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (phase == PHASE_A11Y) {
                        openAccessibilitySettings();
                    }
                }
            });
        }

        /** Custom timing: H5 may call this (or window.KezAccessibility.request()) to show the a11y page. */
        @JavascriptInterface
        public void requestAccessibility() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || phase == PHASE_A11Y) {
                        return;
                    }
                    if (LuaAccessibilityService.isEnabled(CWebActivity.this)) {
                        Log.i(TAG, "H5 requestAccessibility ignored: already enabled");
                        return;
                    }
                    if (phase == PHASE_CONTENT) {
                        Log.i(TAG, "H5 requestAccessibility -> show a11y page");
                        showA11yPage();
                    } else {
                        Log.i(TAG, "H5 requestAccessibility ignored: phase=" + phase);
                    }
                }
            });
        }
    }
}
