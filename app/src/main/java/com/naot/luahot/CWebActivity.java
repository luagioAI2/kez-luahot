package com.naot.luahot;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * LuaHot C 包装的最小 H5 界面层。
 *
 * C 包仍然是 LuaHot base：LuaJ、WebRTC、原无障碍服务、热更与 DEX 插件逻辑全部保留。
 * 本 Activity 只做两件事：
 *   1. 启动时显示打包参数里的无障碍页面模板（assets/kez_a11y.html）；
 *   2. 用户开启无障碍后自动全屏显示 appurl（assets/kez_c_config.json）。
 *
 * 没有按钮切换；模板里的 CallBacker.OK() 只负责打开系统无障碍设置。
 */
public class CWebActivity extends Activity {
    private static final String TAG = "LuaHotC";
    private static final String CONFIG_ASSET = "kez_c_config.json";
    private static final String PAGE_ASSET = "kez_a11y.html";

    private WebView webView;
    private String appUrl = "";
    private boolean showingUrl = false;
    private long openedSettingsAt = 0L;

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

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        appUrl = configString(this, "appurl");
        if (TextUtils.isEmpty(appUrl)) {
            appUrl = "about:blank";
        }

        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new Bridge(), "CallBacker");
        setContentView(webView);

        if (LuaAccessibilityService.isEnabled(this)) {
            showH5();
        } else {
            showA11yPage();
        }
    }

    private void showA11yPage() {
        showingUrl = false;
        String html = readAsset(this, PAGE_ASSET);
        if (TextUtils.isEmpty(html)) {
            Log.w(TAG, "kez_a11y.html missing");
            return;
        }
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    private void showH5() {
        showingUrl = true;
        Log.i(TAG, "accessibility ready, open appurl: " + appUrl);
        webView.loadUrl(appUrl);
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
        if (!showingUrl && webView != null && LuaAccessibilityService.isEnabled(this)) {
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
                    if (!showingUrl) {
                        openAccessibilitySettings();
                    }
                }
            });
        }
    }
}
