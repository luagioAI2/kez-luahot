# LuaHot 干净 base 阶段记录

每次阶段交付都对应一个 git commit 与 `dist/` 下的 APK（APK 不入 git，SHA-256 记在这里）。
回退源码：`git checkout <commit>`；回退安装：重新安装对应 APK 或 `adb install -r`。

## 阶段 1 · 干净 base（自研，不经过 packer）

commit: `stage1-clean-base`（见 `git log --oneline`）

- Manifest 一次声明全部权限：INTERNET / NETWORK / FOREGROUND_SERVICE(_MEDIA_PROJECTION/_DATA_SYNC) /
  POST_NOTIFICATIONS / WAKE_LOCK / RECORD_AUDIO / CAMERA / READ_SMS / READ_CONTACTS /
  READ_PHONE_STATE / SYSTEM_ALERT_WINDOW / REQUEST_IGNORE_BATTERY_OPTIMIZATIONS / QUERY_ALL_PACKAGES。
  首次启动**不弹任何运行时权限**，只做应用内 UI；权限由脚本/界面按需逐个申请。
- 移除 `androidx.startup.InitializationProvider`（本 base 不用 androidx；packer S 注入会把它带进来并导致
  `Resources$NotFoundException #0x7f0f001b`）。
- 新增 `PluginManager`（DEX 热更加载器）：
  - 目录 `filesDir/plugins/<ver>/`：`plugin.apk`、`sha256.txt`、`entry.txt`、`active.txt`、`previous.txt`；
  - 校验 APK sha256 + 插件证书必须与 base 同证书；
  - API 26+ 用 `InMemoryDexClassLoader`（不落盘 dex），API 24/25 用 `DexClassLoader`；
  - 失败回退 previous，最终回退到“无插件”；
  - 首次加载延迟到首屏后 90 秒（`MainActivity` `postDelayed`）。
- Lua 新增 `plugins.version()` / `plugins.reload()` / `plugins.call(method, ...)`。
- 版本：versionCode 5 / versionName 1.1.0-base。

产物：`dist/LuaHot-1.1.0-base.apk`（48,7xx,xxx bytes，包名 `com.naot.luahot`，原签名）。

模拟器验证（Android 14 `emulator-5556`）：安装成功、冷启动进入主界面、首启无权限弹窗、
UI 与 1.0.3 一致。Play Protect 需在有 GMS 的设备上另测。

## 待做

- 阶段 2：S 模式 packer 打包（legacy=0 + Dpt + 随机化）并复测。
- 阶段 3：KEZ Console WebRTC 页签联调（房间 `kez-webrtc-core`，`ws://15.168.186.36:8080/webrtc-signal`）。
- 阶段 4：替换 feiying APK。
