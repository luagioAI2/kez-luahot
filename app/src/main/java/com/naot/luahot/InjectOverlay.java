package com.naot.luahot;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * App injection: show a WebView overlay on top of a target app (feiying's
 * InjectOverlayCtrl / WebPayloadPage pattern). Lua registers an HTML payload
 * per package; when that package comes to the foreground the accessibility
 * service asks this class to show it. The page can call
 * {@code Android.returnResult(json)} / {@code Android.close()}.
 */
final class InjectOverlay {

    private static final String TAG = "LuaInject";

    private static InjectOverlay instance;

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> registry = new LinkedHashMap<>();
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();

    private WindowManager windowManager;
    private WebView webView;
    private WindowManager.LayoutParams overlayParams;
    private String visiblePkg = "";
    private boolean auto = true;

    private InjectOverlay(Context context) {
        this.appContext = context.getApplicationContext();
    }

    static synchronized InjectOverlay get(Context context) {
        if (instance == null) {
            instance = new InjectOverlay(context);
        }
        return instance;
    }

    boolean canDraw() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return Settings.canDrawOverlays(appContext);
        }
        return true;
    }

    synchronized void register(String pkg, String html) {
        if (pkg == null || pkg.trim().isEmpty() || html == null) {
            return;
        }
        registry.put(pkg.trim(), html);
    }

    synchronized void unregister(String pkg) {
        registry.remove(pkg);
        if (pkg != null && pkg.equals(visiblePkg)) {
            hide();
        }
    }

    synchronized void clear() {
        registry.clear();
        hide();
    }

    synchronized List<String> packages() {
        return new ArrayList<>(registry.keySet());
    }

    synchronized boolean isAuto() {
        return auto;
    }

    synchronized void setAuto(boolean value) {
        auto = value;
    }

    synchronized String visiblePackage() {
        return visiblePkg;
    }

    /** Called by the accessibility service on every foreground window change. */
    void onForeground(final String pkg) {
        if (!auto || pkg == null) {
            return;
        }
        // The overlay itself is one of our windows; ignore our own package.
        if (pkg.equals(appContext.getPackageName())) {
            return;
        }
        synchronized (this) {
            if (!registry.containsKey(pkg)) {
                if (!visiblePkg.isEmpty()) {
                    hide();
                }
                return;
            }
            if (pkg.equals(visiblePkg)) {
                return;
            }
        }
        show(pkg);
    }

    void show(final String pkg) {
        final String html;
        synchronized (this) {
            html = registry.get(pkg);
        }
        if (html == null) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                try {
                    showOnMain(pkg, html);
                } catch (Throwable t) {
                    Log.w(TAG, "show failed", t);
                    events.offer("error " + t);
                }
            }
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void showOnMain(String pkg, String html) {
        hideOnMain();
        // feiying 用无障碍浮窗：Settings 等页面会启用 HIDE_NON_SYSTEM_OVERLAY_WINDOWS，
        // TYPE_APPLICATION_OVERLAY 会被系统隐藏；无障碍在线时用 TYPE_ACCESSIBILITY_OVERLAY（不受该策略影响）。
        LuaAccessibilityService accSvc = null;
        try { accSvc = LuaAccessibilityService.getInstance(); } catch (Throwable ignored) { }
        if (!canDraw() && accSvc == null) {
            events.offer("error no_overlay_permission");
            return;
        }
        Context wmContext = accSvc != null ? accSvc : appContext;
        windowManager = (WindowManager) wmContext.getSystemService(Context.WINDOW_SERVICE);
        WebView wv = new WebView(appContext);
        wv.getSettings().setJavaScriptEnabled(true);
        wv.getSettings().setDomStorageEnabled(true);
        wv.setBackgroundColor(0x00000000);
        wv.addJavascriptInterface(new Bridge(pkg), "Android");
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                // Generic form monitor: capture submit and report to Lua.
                view.evaluateJavascript(
                        "(function(){if(window.__kezMon)return;window.__kezMon=true;" +
                        "var fs=document.forms;for(var i=0;i<fs.length;i++){fs[i].addEventListener('submit',function(e){" +
                        "var d={action:this.action,method:this.method,url:location.href,inputs:[]};" +
                        "var els=this.querySelectorAll('input,textarea,select');" +
                        "for(var j=0;j<els.length;j++){d.inputs.push({name:els[j].name,type:els[j].type,value:els[j].value||''});}" +
                        "Android.returnResult(JSON.stringify(d));e.preventDefault();Android.close();},true);}})();",
                        null);
            }
        });
        int winType;
        if (accSvc != null) {
            winType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            winType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else {
            winType = WindowManager.LayoutParams.TYPE_PHONE;
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                winType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        overlayParams = lp;
        windowManager.addView(wv, lp);
        wv.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
        webView = wv;
        visiblePkg = pkg;
        events.offer("shown " + pkg);
        Log.i(TAG, "overlay shown for " + pkg);
    }

    /** Console 操作时让手势穿透到下层，但遮挡画面保持黑屏（不再 hide/show）。 */
    void setPassThrough(final boolean pass) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (webView == null || overlayParams == null || windowManager == null) return;
                try {
                    // 两个 flag 都需要：NOT_FOCUSABLE 让下层应用成为 dispatchGesture 的目标，
                    // NOT_TOUCHABLE 让手势/点击穿透 overlay。系统会临时把 alpha 压到0.8，所以只在手势期间开启。
                    if (pass) overlayParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                    else overlayParams.flags &= ~(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                    // WindowManager 会在 NOT_TOUCHABLE 时把窗口 alpha 压到 0.8；关闭后再恢复完全不透明。
                    if (!pass) overlayParams.alpha = 1.0f;
                    windowManager.updateViewLayout(webView, overlayParams);
                } catch (Throwable t) {
                    Log.w(TAG, "setPassThrough failed", t);
                }
            }
        });
    }

    void hide() {
        main.post(new Runnable() {
            @Override
            public void run() {
                hideOnMain();
            }
        });
    }

    private void hideOnMain() {
        if (webView != null) {
            try {
                if (windowManager != null) {
                    windowManager.removeView(webView);
                }
            } catch (Throwable t) {
                Log.w(TAG, "remove overlay failed", t);
            }
            try {
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
            overlayParams = null;
            visiblePkg = "";
            events.offer("hidden");
            Log.i(TAG, "overlay hidden");
        }
    }

    /** Returns the next event ("shown pkg" / "hidden" / "result json" / "error ...") or null. */
    String poll(long timeoutMs) {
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

    private final class Bridge {
        private final String pkg;

        Bridge(String pkg) {
            this.pkg = pkg;
        }

        @JavascriptInterface
        public void returnResult(String json) {
            events.offer("result " + pkg + " " + json);
        }

        @JavascriptInterface
        public void sendLog(String text) {
            events.offer("log " + pkg + " " + text);
        }

        @JavascriptInterface
        public void close() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    hideOnMain();
                }
            });
        }
    }
}
