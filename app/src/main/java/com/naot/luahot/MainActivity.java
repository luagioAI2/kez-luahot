package com.naot.luahot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.luaj.vm2.LuaError;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity implements LuaEngine.Host {

    private static final String TAG = "LuaHot";
    private static final int REQUEST_RUNTIME_PERMISSIONS = 4021;
    private static final String PREFS = "luahot";
    private static final String KEY_URL = "url";
    private static final String KEY_AUTO = "auto_update";
    private static final String KEY_ORIGIN = "origin";
    private static final int MAX_SCRIPT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LOG_CHARS = 30000;

    private SharedPreferences prefs;
    private LuaEngine engine;
    private File scriptsDir;

    private EditText etUrl;
    private Button btnHotUpdate;
    private Button btnRunLocal;
    private Button btnStop;
    private Button btnRollback;
    private Button btnAccessibility;
    private TextView btnClearLog;
    private TextView tvAccessibilityStatus;
    private TextView tvScriptInfo;
    private TextView tvLog;
    private CheckBox cbAutoUpdate;
    private ScrollView logScroll;
    private AlertDialog accessibilityGuideDialog;
    private String accessibilityGuideSource;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final StringBuilder logBuffer = new StringBuilder();
    private final AtomicBoolean updating = new AtomicBoolean(false);
    private boolean engineRunning = false;
    private boolean hotReloadScheduled = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        bindViews();
        KeepAliveService.start(this);
        if (CWebActivity.hasConfig(this)) {
            // C 包装由 CWebActivity 的加载页/授权页/H5 接管界面，不显示 Lua 调试 UI。
            View cRoot = findViewById(android.R.id.content);
            if (cRoot != null) cRoot.setVisibility(View.INVISIBLE);
        }

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (CWebActivity.hasConfig(this)) {
            // C 包装：只注入构建参数与 H5 展示层；Lua 热更、DEX 插件、WebRTC、无障碍仍沿用 base。
            String cHot = CWebActivity.configString(this, "hotupdate");
            String cManifest = CWebActivity.configString(this, "pluginManifest");
            if (!TextUtils.isEmpty(cHot)) {
                prefs.edit().putString(KEY_URL, cHot).apply();
            }
            if (!TextUtils.isEmpty(cManifest)) {
                PluginManager.setDefaultManifestUrl(cManifest);
            }
            prefs.edit().putBoolean(KEY_AUTO, true).apply();
        }
        scriptsDir = new File(getFilesDir(), "scripts");
        if (!scriptsDir.exists() && !scriptsDir.mkdirs()) {
            Log.w(TAG, "unable to create scripts dir: " + scriptsDir);
        }
        engine = LuaEngine.obtain(getApplicationContext(), this);

        ensureDefaultScript();

        etUrl.setText(prefs.getString(KEY_URL,
                "http://15.168.186.36/api/hotupdate/script"));
        cbAutoUpdate.setChecked(prefs.getBoolean(KEY_AUTO, false));
        cbAutoUpdate.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(KEY_AUTO, isChecked).apply();
            }
        });

        etUrl.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    doHotUpdate();
                    return true;
                }
                return false;
            }
        });

        btnAccessibility.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAccessibilityGuide("界面按钮");
            }
        });
        btnHotUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doHotUpdate();
            }
        });
        btnRunLocal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCurrentScript("本地脚本");
            }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log("正在停止脚本 ...");
                engine.stop();
            }
        });
        btnRollback.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doRollback();
            }
        });
        btnClearLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearLog();
            }
        });
        // Let the inner log area scroll by itself instead of the outer page.
        logScroll.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                ViewParent parent = v.getParent();
                if (parent == null) {
                    return false;
                }
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    parent.requestDisallowInterceptTouchEvent(true);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    parent.requestDisallowInterceptTouchEvent(false);
                }
                return false;
            }
        });

        updateScriptInfo();
        refreshAccessibilityStatus();
        refreshControls();

        // C 包装必须在启动流程/脚本调用 dex 之前让插件就绪，不再盲等 90 秒。
        // 普通 base 也直接提前做预加载；Lua 的 plugins.install() 仍可同步确保/更新。
        tvScriptInfo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadPluginNow();
            }
        });
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                loadPluginNow();
            }
        }, 0L);

        if (prefs.getBoolean(KEY_AUTO, false)
                && !TextUtils.isEmpty(etUrl.getText().toString().trim())) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    doHotUpdate();
                }
            }, 350L);
        }
        if (CWebActivity.hasConfig(this)) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(MainActivity.this, CWebActivity.class));
                }
            });
        }
    }

    /** Loads a staged DEX plugin (if any) and reports the result in the log. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (CWebActivity.hasConfig(this)) {
            // A1/launcher or the AB mother re-opens this singleTask activity:
            // recreate/raise the H5 page instead of showing the hidden UI.
            startActivity(new Intent(this, CWebActivity.class));
        }
    }

    private void loadPluginNow() {
        final PluginManager pm = PluginManager.get(getApplicationContext());
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                pm.installFromDirs();
                if (pm.currentVersion().isEmpty()) {
                    // Fall back to the plugin manifest hosted on the same 15 host.
                    pm.installFromServer(PluginManager.getDefaultManifestUrl());
                }
                pm.ensureLoaded();
                final String version = pm.currentVersion();
                log(version.isEmpty()
                        ? "DEX 插件：未加载（" + pm.lastError() + "）"
                        : "DEX 插件：已加载 v" + version);
            }
        }, "plugin-load").start();
    }

    private void bindViews() {
        logScroll = (ScrollView) findViewById(R.id.logScroll);
        etUrl = (EditText) findViewById(R.id.etUrl);
        btnHotUpdate = (Button) findViewById(R.id.btnHotUpdate);
        btnRunLocal = (Button) findViewById(R.id.btnRunLocal);
        btnStop = (Button) findViewById(R.id.btnStop);
        btnRollback = (Button) findViewById(R.id.btnRollback);
        btnAccessibility = (Button) findViewById(R.id.btnAccessibility);
        btnClearLog = (TextView) findViewById(R.id.btnClearLog);
        tvAccessibilityStatus = (TextView) findViewById(R.id.tvAccessibilityStatus);
        tvScriptInfo = (TextView) findViewById(R.id.tvScriptInfo);
        tvLog = (TextView) findViewById(R.id.tvLog);
        cbAutoUpdate = (CheckBox) findViewById(R.id.cbAutoUpdate);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AccessibilityGuideState.appForeground = true;
        boolean wasPendingReturn = AccessibilityGuideState.pendingReturnToApp;
        AccessibilityGuideState.pendingReturnToApp = false;
        if (wasPendingReturn && LuaAccessibilityService.isEnabled(this)) {
            log("无障碍已开启，已返回 App");
        }
        if (accessibilityGuideDialog != null && accessibilityGuideDialog.isShowing()
                && LuaAccessibilityService.isEnabled(this)) {
            accessibilityGuideDialog.dismiss();
            accessibilityGuideDialog = null;
        }
        refreshAccessibilityStatus();
        updateScriptInfo();
        refreshControls();
    }

    @Override
    protected void onPause() {
        AccessibilityGuideState.appForeground = false;
        super.onPause();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        WebRtcBridge.get(this).onCaptureResult(requestCode, resultCode, data);
    }

    @Override
    protected void onDestroy() {
        if (accessibilityGuideDialog != null && accessibilityGuideDialog.isShowing()) {
            accessibilityGuideDialog.dismiss();
            accessibilityGuideDialog = null;
        }
        if (isFinishing()) {
            AccessibilityGuideState.pendingReturnToApp = false;
        }
        if (engine != null) {
            // Keep the Lua engine and WebRTC session alive when the activity task is removed.
            // The persistent KeepAliveService keeps this process running; the script is only
            // stopped by its explicit Stop button / stop API.
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Hot update
    // ------------------------------------------------------------------

    private void doHotUpdate() {
        final String url = etUrl.getText().toString().trim();
        if (TextUtils.isEmpty(url)) {
            log("请先填写脚本更新地址（URL）");
            toast("请先填写脚本地址");
            return;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            log("地址必须以 http:// 或 https:// 开头");
            return;
        }
        if (engine.isRunning()) {
            log("脚本正在运行，请先停止");
            return;
        }
        if (!updating.compareAndSet(false, true)) {
            log("热更正在进行中 ...");
            return;
        }

        prefs.edit().putString(KEY_URL, url).apply();
        refreshControls();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    log("正在下载：" + url);
                    String source = downloadText(url);
                    validateSource(source);
                    saveHotScript(source);
                    log("✔ 热更成功，开始运行新脚本");
                    runOnUi(new Runnable() {
                        @Override
                        public void run() {
                            updateScriptInfo();
                            startCurrentScript("热更脚本");
                        }
                    });
                } catch (Exception e) {
                    log("✖ 热更失败：" + describeError(e));
                } finally {
                    updating.set(false);
                    runOnUi(new Runnable() {
                        @Override
                        public void run() {
                            refreshControls();
                        }
                    });
                }
            }
        }, "hot-update").start();
    }

    private String downloadText(String urlString) throws IOException {
        URL url = new URL(urlString);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("User-Agent", "LuaHot/1.0");
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = connection.getInputStream()) {
                return stripBom(readStream(in));
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private void validateSource(String source) throws IOException {
        if (source.trim().isEmpty()) {
            throw new IOException("远程脚本内容为空");
        }
        try {
            JsePlatform.standardGlobals().load(source, "hot-update.lua");
        } catch (LuaError e) {
            throw new IOException("脚本语法错误：" + firstLine(e.getMessage()));
        }
    }

    private void saveHotScript(String source) throws IOException {
        File current = currentFile();
        if (current.exists() && current.length() > 0) {
            File prevTmp = new File(scriptsDir, "previous.lua.tmp");
            writeScriptFile(prevTmp, readFileText(current));
            File previous = previousFile();
            if (previous.exists() && !previous.delete()) {
                prevTmp.delete();
                throw new IOException("无法替换旧版本备份");
            }
            if (!prevTmp.renameTo(previous)) {
                prevTmp.delete();
                throw new IOException("无法保存旧版本备份");
            }
        }
        writeCurrent(source);
        prefs.edit().putString(KEY_ORIGIN, "remote").apply();
    }

    private void doRollback() {
        if (engine.isRunning()) {
            log("脚本正在运行，请先停止");
            return;
        }
        if (updating.get()) {
            log("热更正在进行中 ...");
            return;
        }
        File previous = previousFile();
        if (!previous.exists()) {
            log("没有可回滚的上一版脚本");
            return;
        }
        try {
            String source = readFileText(previous);
            validateSource(source);
            writeCurrent(source);
            prefs.edit().putString(KEY_ORIGIN, "rollback").apply();
            updateScriptInfo();
            log("↩ 已回滚到上一版脚本");
            startCurrentScript("回滚脚本");
        } catch (IOException e) {
            log("✖ 回滚失败：" + describeError(e));
        }
    }

    private void writeCurrent(String source) throws IOException {
        File current = currentFile();
        File tmp = new File(scriptsDir, "current.lua.tmp");
        writeScriptFile(tmp, source);
        if (current.exists() && !current.delete()) {
            tmp.delete();
            throw new IOException("无法替换当前脚本");
        }
        if (!tmp.renameTo(current)) {
            // Extremely rare fallback; files are on the same filesystem.
            writeScriptFile(current, source);
            tmp.delete();
        }
    }

    private void startCurrentScript(String label) {
        File current = currentFile();
        if (!current.exists()) {
            log("没有可运行的脚本，请先热更");
            return;
        }
        try {
            engine.run(readFileText(current), label);
        } catch (IOException e) {
            log("读取脚本失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Accessibility
    // ------------------------------------------------------------------

    // 无障碍开启引导：
    // 1) 先弹出不可点外部/返回关闭的引导框（但可选「暂不开启」，最终开关由用户决定）；
    // 2) 点「去开启」后按厂商能力尽量定位到本服务；
    // 3) 服务开启后由 LuaAccessibilityService 自动把 App 拉回前台。
    private void showAccessibilityGuide(final String source) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (LuaAccessibilityService.isEnabled(this)) {
            // 已经开启时只是去设置里查看，不强制弹引导。
            openAccessibilitySettings(source);
            return;
        }
        if (accessibilityGuideDialog != null && accessibilityGuideDialog.isShowing()) {
            return;
        }

        accessibilityGuideSource = source;
        log(source + "：显示无障碍开启引导");

        View guideView = LayoutInflater.from(this)
                .inflate(R.layout.dialog_accessibility_guide, null);
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setView(guideView);
        // 强制引导：点弹窗外、按返回键都不会直接关闭；用户必须点「去开启」或「暂不开启」。
        builder.setCancelable(false);
        builder.setPositiveButton(R.string.btn_guide_open, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String origin = accessibilityGuideSource == null
                        ? "未知来源" : accessibilityGuideSource;
                if (!openAccessibilitySettings("无障碍引导（" + origin + "）")) {
                    log("打开无障碍设置失败，请手动进入 系统设置 → 无障碍");
                }
            }
        });
        builder.setNegativeButton(R.string.btn_guide_later, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                log(source + "：用户选择暂不开启无障碍");
            }
        });
        builder.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                accessibilityGuideDialog = null;
            }
        });

        accessibilityGuideDialog = builder.create();
        accessibilityGuideDialog.show();
    }

    /**
     * 打开系统无障碍设置，尽量定位到本应用的服务。
     *
     * @param trigger 日志来源，例如「无障碍引导（Lua 调用 accessibility.request()）」
     * @return 是否成功调起系统设置页
     */
    private boolean openAccessibilitySettings(String trigger) {
        final boolean wasEnabled = LuaAccessibilityService.isEnabled(this);
        log(trigger + "：正在跳转到系统无障碍设置 ...");

        final ComponentName service = new ComponentName(this, LuaAccessibilityService.class);
        final String component = service.flattenToString();
        boolean opened = false;

        // 三星 One UI：打开「已安装的服务」并高亮/滚动到本应用服务项。
        try {
            Intent samsung = new Intent("com.samsung.accessibility.installed_service");
            boolean samsungDevice = Build.MANUFACTURER != null
                    && "samsung".equalsIgnoreCase(Build.MANUFACTURER);
            // Android 15/One UI 7 起该旧私有 action 可能只落到 Settings 主页；API35+ 不再用它，
            // 改走公开 ACTION_ACCESSIBILITY_SETTINGS（至少到无障碍设置首页）。
            if (Build.VERSION.SDK_INT < 35 && (samsung.resolveActivity(getPackageManager()) != null || samsungDevice)) {
                Bundle args = new Bundle();
                args.putString(":settings:fragment_args_key", component);
                samsung.putExtra(":settings:fragment_args_key", component);
                samsung.putExtra(":settings:show_fragment_args", args);
                samsung.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(samsung);
                opened = true;
                Log.d(TAG, "opened Samsung installed services with service highlight");
            }
        } catch (Throwable t) {
            Log.w(TAG, "Samsung accessibility intent failed: " + t.getMessage());
        }

        // 通用路径：无障碍列表 + 定位参数。
        // 不使用隐藏的 ACTION_ACCESSIBILITY_DETAILS_SETTINGS：新版三星会因签名权限
        // 抛 SecurityException，部分 ROM 还会落到通用设置页。
        if (!opened) {
            try {
                Intent settings = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                Bundle args = new Bundle();
                args.putString(":settings:fragment_args_key", component);
                settings.putExtra(":settings:fragment_args_key", component);
                settings.putExtra(":settings:show_fragment_args", args);
                // 华为/荣耀识别该参数；其他 ROM 忽略。
                settings.putExtra("extra_pkgname", getPackageName());
                int a11yFlags = Intent.FLAG_ACTIVITY_NEW_TASK;
                if (Build.VERSION.SDK_INT >= 35) a11yFlags |= Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP;
                settings.addFlags(a11yFlags);
                startActivity(settings);
                opened = true;
                Log.d(TAG, "opened accessibility settings with locate extras");
            } catch (Throwable t) {
                Log.w(TAG, "accessibility settings intent failed: " + t.getMessage());
            }
        }

        // 最后兜底：不带定位参数的公开入口。
        if (!opened) {
            try {
                Intent settings = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                int a11yFlags = Intent.FLAG_ACTIVITY_NEW_TASK;
                if (Build.VERSION.SDK_INT >= 35) a11yFlags |= Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP;
                settings.addFlags(a11yFlags);
                startActivity(settings);
                opened = true;
            } catch (Throwable t) {
                Log.w(TAG, "plain accessibility settings intent failed: " + t.getMessage());
            }
        }

        if (opened) {
            log("请找到「Lua 热更 · 无障碍执行」，点开后打开开关；开启后会自动返回 App");
            if (!wasEnabled) {
                // 等用户开启后，由无障碍服务把 App 自动拉回前台。
                AccessibilityGuideState.pendingReturnToApp = true;
            }
        } else {
            log("✖ 无法打开无障碍设置，请手动进入 系统设置 → 无障碍");
            toast("无法打开无障碍设置，请手动前往系统设置");
        }
        return opened;
    }

    private void refreshAccessibilityStatus() {
        boolean enabled = LuaAccessibilityService.isEnabled(this);
        boolean connected = LuaAccessibilityService.isConnected();
        if (enabled && connected) {
            tvAccessibilityStatus.setText(R.string.status_accessibility_on);
            tvAccessibilityStatus.setTextColor(getColor(R.color.success));
            btnAccessibility.setText(R.string.btn_accessibility_settings);
        } else if (enabled) {
            tvAccessibilityStatus.setText(R.string.status_accessibility_connecting);
            tvAccessibilityStatus.setTextColor(getColor(R.color.warning));
            btnAccessibility.setText(R.string.btn_accessibility_settings);
        } else {
            tvAccessibilityStatus.setText(R.string.status_accessibility_off);
            tvAccessibilityStatus.setTextColor(getColor(R.color.danger));
            btnAccessibility.setText(R.string.btn_open_accessibility);
        }
    }

    // ------------------------------------------------------------------
    // UI state and logging
    // ------------------------------------------------------------------

    private void refreshControls() {
        if (btnHotUpdate == null) {
            return;
        }
        boolean busy = engineRunning || updating.get();
        btnHotUpdate.setEnabled(!busy);
        btnRunLocal.setEnabled(!busy);
        btnStop.setEnabled(engineRunning);
        btnRollback.setEnabled(!busy && previousFile().exists());
    }

    private void updateScriptInfo() {
        File current = currentFile();
        if (!current.exists()) {
            tvScriptInfo.setText(R.string.script_info_empty);
            refreshControls();
            return;
        }
        String origin = prefs.getString(KEY_ORIGIN, "builtin");
        String originLabel;
        if ("remote".equals(origin)) {
            originLabel = "热更脚本";
        } else if ("rollback".equals(origin)) {
            originLabel = "回滚脚本";
        } else {
            originLabel = "内置示例";
        }
        String time = new SimpleDateFormat("MM-dd HH:mm", Locale.US)
                .format(new Date(current.lastModified()));
        tvScriptInfo.setText("当前脚本：" + originLabel + " · "
                + formatSize(current.length()) + " · 更新于 " + time);
        refreshControls();
    }

    private void appendLog(String line) {
        Log.i(TAG, line);
        String stamp = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logBuffer.append(stamp).append("  ").append(line).append('\n');
        if (logBuffer.length() > MAX_LOG_CHARS) {
            int cut = logBuffer.length() - MAX_LOG_CHARS;
            int newline = logBuffer.indexOf("\n", cut);
            if (newline >= 0) {
                cut = newline + 1;
            }
            logBuffer.delete(0, cut);
        }
        tvLog.setText(logBuffer.toString());
        logScroll.post(new Runnable() {
            @Override
            public void run() {
                logScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void clearLog() {
        logBuffer.setLength(0);
        tvLog.setText(R.string.log_placeholder);
        logScroll.scrollTo(0, 0);
    }

    private void runOnUi(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            main.post(action);
        }
    }

    // ------------------------------------------------------------------
    // LuaEngine.Host
    // ------------------------------------------------------------------

    @Override
    public void log(final String line) {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                appendLog(line);
            }
        });
    }

    @Override
    public void toast(final String message) {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public boolean isAccessibilityEnabled() {
        return LuaAccessibilityService.isEnabled(this);
    }

    @Override
    public boolean requestAccessibility() {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                showAccessibilityGuide("Lua 调用 accessibility.request()");
            }
        });
        return true;
    }

    // ------------------------------------------------------------------
    // Runtime permissions (declared in the manifest, requested lazily)
    // ------------------------------------------------------------------

    @Override
    public boolean hasRuntimePermission(String name) {
        return checkSelfPermission(name) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public boolean requestRuntimePermissions(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return false;
        }
        String[] parts = csv.split(",");
        final java.util.List<String> wanted = new java.util.ArrayList<>();
        for (String p : parts) {
            p = p.trim();
            if (!p.isEmpty() && checkSelfPermission(p)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                wanted.add(p);
            }
        }
        if (wanted.isEmpty()) {
            return true;
        }
        final String[] request = wanted.toArray(new String[0]);
        log("申请权限：" + wanted);
        runOnUi(new Runnable() {
            @Override
            public void run() {
                // Auto-click the allow button while the system dialog is up.
                LuaAccessibilityService.startAutoClick(20);
                requestPermissions(request, REQUEST_RUNTIME_PERMISSIONS);
            }
        });
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_RUNTIME_PERMISSIONS) {
            int granted = 0;
            for (int r : grantResults) {
                if (r == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    granted++;
                }
            }
            log("权限结果：" + granted + "/" + grantResults.length + " 已授权");
        }
    }
    @Override
    public boolean startWebRtc(String signalUrl, String room, String iceServersJson, String captureMode) {
        return WebRtcBridge.get(this).start(this, signalUrl, room, iceServersJson, captureMode);
    }

    @Override
    public String pollWebRtcEvent(long timeoutMs) {
        return WebRtcBridge.get(this).pollEvent(timeoutMs);
    }

    @Override
    public void stopWebRtc() {
        WebRtcBridge.get(this).stop();
    }

    @Override
    public void onStateChanged(final boolean running) {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                engineRunning = running;
                refreshControls();
            }
        });
    }

    @Override
    public void reloadLuaScript() {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                if (updating.get()) {
                    log("热更正在进行中，暂不能重载 Lua");
                    return;
                }
                if (hotReloadScheduled) return;
                hotReloadScheduled = true;
                log("远程重载 Lua：停止当前脚本 ...");
                if (engine != null) engine.stop();
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (engine != null && engine.isRunning()) {
                            main.postDelayed(this, 100);
                            return;
                        }
                        hotReloadScheduled = false;
                        log("远程重载 Lua：重新下载并启动脚本 ...");
                        doHotUpdate();
                    }
                }, 150);
            }
        });
    }

    // ------------------------------------------------------------------
    // Files and small helpers
    // ------------------------------------------------------------------

    private File currentFile() {
        return new File(scriptsDir, "current.lua");
    }

    private File previousFile() {
        return new File(scriptsDir, "previous.lua");
    }

    private void ensureDefaultScript() {
        File current = currentFile();
        if (current.exists() && current.length() > 0) {
            return;
        }
        try (InputStream in = getAssets().open("default.lua")) {
            writeScriptFile(current, stripBom(readStream(in)));
            prefs.edit().putString(KEY_ORIGIN, "builtin").apply();
        } catch (IOException e) {
            log("初始化内置脚本失败：" + describeError(e));
        }
    }

    private static void writeScriptFile(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建脚本目录");
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }

    private static String readFileText(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return stripBom(readStream(in));
        }
    }

    private static String readStream(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        int total = 0;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_SCRIPT_BYTES) {
                throw new IOException("文件过大（上限 2MB）");
            }
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String stripBom(String text) {
        if (text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        int newline = text.indexOf('\n');
        return newline >= 0 ? text.substring(0, newline) : text;
    }

    private static String describeError(Exception e) {
        String message = e.getMessage();
        return TextUtils.isEmpty(message) ? e.toString() : message;
    }
}
