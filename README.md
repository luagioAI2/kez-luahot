# Lua 热更（Android）

一个可以**远程热更 Lua 脚本**的 Android 演示 App，内置无障碍服务。
脚本运行在 [LuaJ](https://github.com/luaj/luaj)（纯 Java 实现，Lua 5.2 语法）上，热更下来的 Lua 可以直接调用 `accessibility.request()` 跳转到本应用的无障碍设置页，申请开启无障碍权限。

- 安装包：[dist/LuaHot-1.0.3.apk](dist/LuaHot-1.0.3.apk)
- 最低系统：Android 7.0（API 24）
- 目标系统：Android 14（API 34）
- 包名：`com.naot.luahot`

![界面预览](docs/screenshot.png)

## 快速使用

1. 安装 APK 并打开 App。
2. 点击「开启无障碍权限」，或在 Lua 中调用 `accessibility.request()`。App 会弹出开启引导；
   点「去开启」后进入系统无障碍设置（三星 One UI 会自动定位并高亮「已安装的服务」中的本应用），
   打开 **Lua 热更 · 无障碍执行** 的开关后会自动返回 App。
3. 把一份 Lua 脚本放到任意可访问的 HTTP/HTTPS 静态服务器，例如 [`samples/main.lua`](samples/main.lua)。
4. 在 App 的「脚本更新地址（URL）」填入脚本地址，点击「热更并运行」。
5. App 会：下载脚本 → 校验语法 → 替换本地脚本（保留上一版用于回滚）→ 立即运行。
6. 勾选「启动时自动热更并运行」后，以后每次打开 App 都会自动拉取并执行最新脚本。

> 远程地址返回的就是一份完整的 Lua 源码（UTF-8，最大 2 MB）。
> 不需要服务器端 SDK，任何静态文件服务器（Nginx、对象存储、GitHub Raw 等）都可以。

### 无障碍开启引导（1.0.2）

![无障碍开启引导](docs/accessibility-guide.png)

- 无障碍未开启时，点击「开启无障碍权限」或 Lua 调用 `accessibility.request()` 都会先弹出引导框。
  引导框不能用返回键或点外部关闭，但提供「暂不开启」；最终开关由用户自己在系统设置里决定。
- 点「去开启」后优先使用三星 One UI 的 `com.samsung.accessibility.installed_service`
  打开「已安装的服务」并高亮本应用；失败或其他机型回退到系统无障碍列表（带定位参数）。
- 用户打开本应用的无障碍开关后，App 会自动回到前台；Lua 脚本随后继续执行。
- 引导框画在 App 内，系统设置页上的定位由三星自带的高亮完成。不申请「显示在其他应用的上层」：
  实测 Android 设置页会启用 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`，第三方悬浮窗即使获得权限也会在系统设置页
  被强制隐藏（`dumpsys window` 中 `mForceHideNonSystemOverlayWindow=true`、`isVisible=false`），
  所以无法在无障碍开关页上覆盖悬浮标记。

### 没有服务器时本地验证热更

```bash
# 在项目根目录启动一个静态服务器
python -m http.server 8765

# 让模拟器/真机的 127.0.0.1:8765 转发到电脑
adb reverse tcp:8765 tcp:8765
```

然后在 App 里填写 `http://127.0.0.1:8765/samples/main.lua`，点击「热更并运行」。

### WebRTC 屏幕共享（1.0.3）

[`samples/webrtc-console.lua`](samples/webrtc-console.lua) 演示设备端申请 MediaProjection 录屏，通过 WebRTC 把屏幕推给控制台，并从 DataChannel 接收原始输入事件。

- native 只负责 MediaProjection、WebRTC/SDP/ICE、信令 WebSocket、DataChannel 和会话状态；点按/滑动判定、坐标换算、无障碍执行都在 Lua。
- 新增前台服务 `WebRtcShareService`（manifest 中 `foregroundServiceType="mediaProjection"`）。顺序是：系统录屏授权 → 服务 `startForeground()` → `ScreenCapturerAndroid.startCapture()`。
- 设备是 WebRTC offerer，控制台是 answerer；信令路径为 `ws://<host>:8080/webrtc-signal`。加入房间协议为 `{"type":"join","room":"...","role":"device"|"agent"}`；信令服务端在 `tf-platform-api` 的 WS 节点上。
- DataChannel 名称为 `control`，当前只传文本：`down/move/up/cancel <x> <y> <ms>`。坐标是相对视频内容的 0..1；示例 Lua 根据移动距离与时长判定点按/滑动，再换算成设备像素并调用无障碍服务。
- `webrtc.start(url, room[, iceJson])` 的第三个参数可传标准 `RTCIceServer` 数组 JSON。省略时只用 host 候选；跨 NAT/公网场景需要自建 TURN。当前环境要在 `15.168.186.36:443` 部署了 coturn（TCP 443），两端统一使用 `turn:15.168.186.36:443?transport=tcp`。示例源文件保留 `ICE_SERVERS_JSON = "[]"` 占位，实际发布脚本由发布步骤注入 TURN 配置；KEZ 控制台的 WebRTC 页签已新增 ICE/TURN JSON 文本域，并保存到浏览器 localStorage。TURN 凭据目前是静态的，正式使用应换成临时凭证并接入鉴权。
- 体积说明：1.0.2 APK 约 204 KB，1.0.3 APK 约 48.7 MB。新增部分几乎全是 WebRTC 原生库 `libjingle_peerconnection_so.so`：arm64-v8a / armeabi-v7a / x86 / x86_64 四个 ABI 合计约 48.2 MB，不是手势/事件逻辑从 Lua 搬到了 Java。当前 1.0.3 包含四个 ABI；如果只面向真机，可按 ABI 拆分或裁剪，例如只留 arm64-v8a 约 13 MB，arm64-v8a + x86_64 约 29 MB。
- 本次验证环境：BlueStacks Android 11（x86_64）与 KEZ Console WebRTC 页签；在强制只使用 TURN relay 候选（`iceTransportPolicy=relay`）的情况下视频与 DataChannel 仍能建立，并验证了远程点按。Android 14 的录屏前台服务顺序已按平台要求实现，但未在真实 Android 14 设备上验证；受 `FLAG_SECURE` 保护的页面可能只能采集到黑屏。
- 当前信令和 DataChannel 没有鉴权，房间号需要设备脚本与控制台手动一致，仅用于原型验证。

![KEZ WebRTC 控制台](docs/webrtc-kez-live.png)

## 工作方式

```
┌────────────┐   下载 current.lua    ┌──────────────────────────────┐
│  远程 URL  │ ────────────────────▶ │  App 私有目录 scripts/        │
└────────────┘                       │  ├─ current.lua              │
                                     │  └─ previous.lua（上一版）    │
                                     └───────────────┬──────────────┘
                                                     │ 工作线程执行
                                                     ▼
                                     LuaJ (Lua 5.2) + bridge API
                                                     │
                     ┌───────────────────────────────┼──────────────────┐
                     ▼                               ▼                  ▼
              无障碍服务（手势）              日志/Toast/HTTP      设备信息
```

- **热更**：`MainActivity.doHotUpdate()` 用 `HttpURLConnection` 拉取脚本，先用 LuaJ 编译校验语法，成功后再替换本地文件，失败不会破坏当前脚本。
- **回滚**：每次热更前自动把旧脚本保存为 `previous.lua`，点击「回滚上一版」即可恢复并运行。
- **执行**：`LuaEngine` 在新线程中创建独立的 `Globals`，一次只运行一个脚本。
- **停止**：按钮置位停止标记并中断线程；同时用 Lua debug hook 每 2000 条 VM 指令检查一次，因此纯 Lua 死循环也能被停止（最迟数百毫秒内）。
- **无障碍**：`LuaAccessibilityService` 只做手势与全局动作，不读取窗口内容；所有手势通过 `dispatchGesture` 派发，坐标是屏幕物理像素。
- **无障碍引导**：未开启时先弹强制引导框；三星优先定位并高亮本服务；打开开关后自动把 App 拉回前台。

## Lua API

| API | 说明 |
| --- | --- |
| `accessibility.request()` | 弹出无障碍开启引导；点「去开启」后打开本应用的无障碍设置（三星会定位并高亮本服务），返回 `true` |
| `requestAccessibility()` | 等价于 `accessibility.request()` |
| `accessibility.isEnabled()` | 系统设置中本应用的无障碍服务是否已开启 |
| `accessibility.isConnected()` | 无障碍服务是否已连接（连接后才能派发手势） |
| `accessibility.click(x, y)` | 点击屏幕坐标（像素），返回是否成功派发 |
| `accessibility.swipe(x1, y1, x2, y2[, durationMs])` | 滑动手势，默认 300ms |
| `accessibility.back()` / `.home()` / `.recents()` | 系统全局动作 |
| `log(...)` | 输出到 App 的日志区（同时写入 logcat，标签 `LuaHot`） |
| `toast(message)` | 弹出 Toast |
| `sleep(ms)` | 等待，可被「停止」中断 |
| `http.get(url)` | 同步 HTTP GET，返回 UTF-8 文本（上限 2MB），只支持 http/https |
| `device.width()` / `.height()` / `.density()` | 屏幕像素尺寸与密度 |
| `hot.isStopped()` | 当前是否已请求停止脚本 |
| `webrtc.start(url, room[, iceJson])` | 申请录屏权限并启动设备端 WebRTC；`iceJson` 为标准 RTCIceServer 数组 JSON，可为空 |
| `webrtc.poll(timeoutMs)` | 取一个事件 `{type="state"|"error"|"control", value=...}`；`control` 是控制台原始文本行 |
| `webrtc.stop()` | 停止 WebRTC 会话与录屏服务 |

LuaJ 的标准库（`string`、`table`、`math`、`io`、`os`、`debug`、`luajava`）默认保留，脚本能力与 App 自身权限一致。

> Lua 运行时使用 [LuaJ 3.0.1](https://mvnrepository.com/artifact/org.luaj/luaj-jse/3.0.1)（MIT 许可证），jar 已放在 `app/libs/`。

### 申请无障碍的最小写法

```lua
if not accessibility.isEnabled() then
    accessibility.request()            -- 跳到本应用的无障碍设置页
    while not accessibility.isEnabled() do
        sleep(500)                     -- 等用户手动打开
    end
end

-- 等系统完成服务绑定
while not accessibility.isConnected() do
    sleep(200)
end

accessibility.click(device.width() / 2, device.height() / 2)
```

完整示例见 [`samples/main.lua`](samples/main.lua)、[`samples/accessibility-check.lua`](samples/accessibility-check.lua) 和内置脚本 [`app/src/main/assets/default.lua`](app/src/main/assets/default.lua)。

### 验证「更新后的 Lua」自己申请无障碍

1. 先在系统设置里关闭「Lua 热更 · 无障碍执行」开关，确认 App 状态变为「未开启」。
2. 把 [`samples/accessibility-check.lua`](samples/accessibility-check.lua) 发布成一个**新版本**到你的热更服务器。
3. 回到 App，只点「热更并运行」，**不要**点「开启无障碍权限」按钮。
4. 1.0.2 起会先弹出「开启无障碍权限」引导框；日志里应出现
   `verify-accessibility-v1`、`新 Lua 正在调用 accessibility.request() ...`、
   `Lua 调用 accessibility.request()：显示无障碍开启引导`，
   说明引导框确实来自这份新 Lua。点引导框里的「去开启」，会继续出现
   `无障碍引导（Lua 调用 accessibility.request()）：正在跳转到系统无障碍设置 ...`。
5. 在设置页打开「Lua 热更 · 无障碍执行」开关；App 会自动回到前台（日志出现
   `无障碍已开启，已返回 App`），Lua 日志继续输出 `检测到无障碍已开启, connected=true` 和 `验证成功`。

> 注意：只看“有没有跳到设置页”无法区分来源。App 顶部的「开启无障碍权限 / 无障碍设置」按钮和回滚后运行的旧脚本都会触发同一个引导框。判断依据仍是：**引导框出现前的 Lua 版本标记**，以及日志里的来源标记（`界面按钮：显示...` vs `Lua 调用 accessibility.request()：显示...`）。1.0.1 及更早版本没有引导框，来源日志写在“正在跳转”那一行。

最保险的验证方式是勾选「启动时自动热更并运行」，然后在无障碍关闭的情况下强制停止并重新打开 App——全程不点任何按钮，如果自动弹出引导框并显示 Lua 来源标记，就只能是 Lua 发起的。

这个脚本可以在日志区直接看到结果，也可配合 `adb logcat -s LuaHot:*` 观察。

## 从源码构建

环境要求：JDK 17、Android SDK（`platforms;android-34`、`build-tools;34.0.0`）。

```bash
# 指向你的 Android SDK
echo "sdk.dir=D:/AndroidDev/sdk" > local.properties

./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

- Gradle 8.7 + Android Gradle Plugin 8.5.2，工程只用 Android 框架 API，不依赖 AndroidX。
- `gradle-wrapper.properties` 里的发行版地址使用腾讯云镜像；如访问顺畅可改回 `https://services.gradle.org/distributions/gradle-8.7-bin.zip`。
- 签名用的 `keystore/luahot.jks`（口令 `luahot123456`，别名 `luahot`）是仓库内公开的演示密钥。正式分发前请替换成你自己的密钥，否则任何人都能用同一密钥签出“升级包”。

## 目录结构

```
app/src/main/java/com/naot/luahot/
  MainActivity.java           界面、热更下载/备份/回滚、无障碍跳转
  LuaEngine.java              LuaJ 运行线程与 bridge API
  LuaAccessibilityService.java 无障碍服务（手势、全局动作）
  WebRtcBridge.java           Lua/Activity 与录屏服务之间的会话桥
  WebRtcShareService.java     MediaProjection 前台服务，持有 WebRTC 会话
  WebRtcSession.java          设备端 WebRTC、信令、DataChannel 与屏幕采集
app/src/main/assets/default.lua  首次启动写入的内置示例脚本
app/src/main/res/xml/accessibility_service_config.xml  无障碍服务配置
samples/main.lua              远程热更示例脚本
samples/webrtc-console.lua    WebRTC 屏幕共享/远程输入验证脚本
keystore/luahot.jks           演示签名密钥
```

## 扩展

- 新增 Lua API：在 `LuaEngine.installApis()` 中往 `Globals` 添加函数/表，例如读取剪贴板、通知、应用列表等。
- 新增手势：在 `LuaAccessibilityService` 中封装 `dispatchGesture`；注意该调用应在主线程执行（已有 `runOnMainAndWait` 处理）。
- 修改更新协议：目前 URL 直接返回 Lua 源码；如需版本号/增量更新，可让 `downloadText()` 先拉 manifest JSON，再按版本下载脚本（`current.lua` 替换逻辑无需改动）。

## 注意

- 这是**远程代码执行**能力与无障碍能力的组合：脚本能模拟点击并执行 App 权限内的操作。请只填写你自己控制的地址，生产环境请使用 HTTPS。
- 从 Android 10 起，部分厂商 ROM 对后台启动设置页、无障碍服务保活有额外限制；如遇无法跳转，请手动进入系统设置 → 无障碍。
- Lua 脚本仍在 App 进程的 Activity 所属线程中运行；WebRTC 运行期间由 `WebRtcShareService` 前台服务维持进程和屏幕采集，但停止脚本、撤销录屏授权或移除 App 任务后会话也会结束。脚本本身不因切到游戏而停止。
- 如果打算上架应用商店，请先确认目标商店对「使用无障碍服务做自动化」的政策要求。
- 已在 Android 11（LDPlayer）与 Android 14（BlueStacks）模拟器上验证：热更、语法校验、回滚、自动热更、无障碍跳转/开启检测、点击/滑动、死循环停止。

### 1.10.0 新增（DEX dex-5）

- DEX `Bridge` 新增能力（Lua 通过 `dex.call(method, ...)` 调用，只做 Android 数据/系统动作，不含协议）：
  `clipboard`、`location`、`sms`、`contacts`、`calls`、`files(path)`、`devinfo`、`battery`、`volume(up|down)`、
  `vibrate(ms)`、`tts(text,lang)`、`dial(number)`、`openUrl(url)`、`toast(text)`、`typeChar(ch)`、`backspace`、
  `sendSms(number,body)`、`b64(str)`、`unzipText(zipB64,entry)`；`nodes()` 结果同时带 `className` 与 `class`。
- `samples/btmob-console.lua` 覆盖 KEZ 无障碍控制台页签：短信/通讯录/通话记录/文件/剪贴板/定位/设备详情、
  读屏（`scread` 图片流 + `KezNodes` 无障碍节点数组）、按键记录（keys）、`tols`（震动/朗读/拨号/打开链接/Toast）。
- 1.10.0 base 只在 Manifest 增加了 `READ_CALL_LOG`、`ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION` 三个权限（供 DEX 读取）。
- 远程插件 manifest：`version=dex-5`（sha256 `b02ff47a…bfe0`），每次脚本启动都会 `plugins.install()` 检查更新。

### 1.11.0 新增（DEX dex-11，Lua 线上 v10）

- DEX `Bridge` 新增：`volumeGet()` / `volumeSet(0..15)`（媒体音量绝对值）、`perms()`（逐项读取权限真实状态）、
  `openSettings(prim)`（Accessibility / NT< / Draw / inst / Doze / WriteS / FileS 打开对应系统授权页）、
  `camOpen(id,w,h,q)` / `camShot(q)` / `camClose()`（Camera API1 + HandlerThread 异步，无需预览 Surface）、
  `micStart(rate,source)` / `micPoll()` / `micStop()`（AudioRecord → 200ms WAV chunk base64）、
  `screadLayer(width,color,boxes,zoom)`（黑底文字层：绿色文字+节点框，按屏幕坐标绘制，不是整屏彩色截图）。
- `samples/btmob-console.lua`：
  - `Permissions R <prim>` → `dex.openSettings` 打开系统授权页并回最新权限；
  - `Camera ON idf cam w h q` → 每 150ms 回 `type:"cam"` 帧；`Camera OFF` 关闭；
  - `mic ON Arate skidf Asrc` → 每 100ms 回 `type:"mic" voc=<wav base64>`；`mic OFF` 停止；
  - `scread` 帧改为 `screadLayer` 文字层（480 宽、按 720x1280 屏幕坐标缩放）；`scread zom` 调 zoom（60%~180%），
    `scread ST TD=D/M` 开关节点框，`screen sklecolor` 改文字/框颜色；
  - 删除脚本里重复的一整套 `splitWrk/onWrk` 定义（之前导致 `Camera` 分支不生效）。
- 实测（模拟器 5556）：`Permissions R Draw` 成功打开系统悬浮窗授权页；`volumeGet` 9/15、`volumeSet 8` 生效；
  `micStart` 后 `micPoll` 拿到 8592 字节 WAV；`screadLayer` 输出 480x853 黑底绿字 JPEG（720x1280 屏幕等比例）。
- 已知：模拟器重启后 `dumpsys media.camera` 显示 0 个摄像头（AVD 相机配置丢失），`camOpen` 报
  `Fail to connect to camera service`，DEX 已正确捕获；`micStart` 在重启前验证通过，重启后未重测。

- 完整调查记录（双 LuaHot / 设备 ID、飞鹰远程 ADB 对比、防卸载与伪装图标、ADB 控制台实测）：[docs/FINDINGS-1.12.md](docs/FINDINGS-1.12.md)。

### 1.12.0 新增（DEX dex-14，Lua 线上 v12）

- **远程 ADB 终端真执行**：DEX `Bridge.sh(script, timeoutMs)` 用 `/system/bin/sh -c` 以 app UID
  （非 root/shell）执行脚本，stdout+stderr 合并，返回 `{out, code, timedOut}`。
  Lua `trm cas:"e"` 调 `dex.call("sh")` 后把输出按 3000 字节分块回 `type:"trm", case:"r", extra`；
  脚本 `exit N` 时用 DEX 退出码补 `__KEZ_..._END__:N`。Console「终端」(`terminal.exec`) 与
  `adb.shell` 现在能拿到真实输出和 exitCode（实测 uid=10084、exit 3）。
- **设备 ID 持久化**：DEX `stableId()` 把首次的 ANDROID_ID 存入 App 私有 SharedPreferences
  `luahot_identity` 并固定返回；Lua `PID = "luahot-" .. stableId`。解决重装/换签名/克隆后
  ANDROID_ID 变化导致 Console 里“多出另一台 LuaHot、设备名一直在变”的问题。
- 产物：`plugin/apk/plugin-dex-14.apk`（29075 bytes，sha256 `d5a6014d…c793e`），
  远程插件 manifest `version=dex-14`；Lua 线上 v12（33957 bytes，sha256 `7f84f00e…4127e`）。
