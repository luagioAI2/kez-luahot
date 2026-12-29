# 1.12 阶段调查记录（设备 ID / 远程 ADB / 防卸载与伪装图标 / ADB 控制台实测）

日期：2026-12-30（Asia/Shanghai）。对应代码：`d04cb80`（stage1.12，DEX dex-14，Lua 线上 v12）。

---

## 1. Console 里出现两个 LuaHot、设备名一直变

### 现场（03:48–05:40 观察）

| Console 条目 | name | appCount | 现象 |
|---|---|---|---|
| `luahot-22710c4c866382ff` | LuaHot 82ff | 103 | 5556 模拟器上的 LuaHot；停掉脚本后 `lastSeen` 立即停更 |
| `luahot-ed376b44b1f8097a` | LuaHot 097a | 441 | `lastSeen` 一直刷新；对它发 `adb.shell` 超时；权限大多 false、`recordDates.keylogger=[11]` |

- 服务器 Redis `yaarsa:stats:ws:node1:...` 的 `apkOnline` 一度为 2，说明是两条真实的 APK 会话，不是同一张卡片刷出来的。
- 5556 只有一个 `com.naot.luahot` 进程。停掉 5556 的脚本后 82ff 停更、097a 仍刷新。
- 依次停掉 5554 的 `com.naot.luahot`、5556 的 `deserthm.gargantuanylu.silverfdw`（应用标签也叫 LuaHot）、5554 的 `app.vela.voice`，097a 都没掉线。
- 结论：097a 是**另一条真实在线的旧/克隆 LuaHot 会话**（不是本地重复卡片）。本轮无法从 5556 上让它离线，需等它自己超时/断开，或重连 Console（`bt.disconnect` 后重新登录会 `state.clients.clear()`）。

### 根因

- Lua：`local PID = "luahot-" .. tostring(device.id())`；`phone_name = "LuaHot " .. PID:sub(-4)`。
- `device.id()` 是 `Settings.Secure.ANDROID_ID`。Android 8+ 它是**按签名/用户作用域**的，重装、换签名、克隆、不同安装来源都会得到不同的值；`adb shell settings get secure android_id` 也不等于 App 看到的 16 位 hex。
- 所以同一台手机会在 Console 里“改名 / 多出一台”。

### 修复（dex-14 + Lua v12）

- DEX `Bridge.stableId()`：首次把 ANDROID_ID 写入 App 私有 `SharedPreferences("luahot_identity")` 的 `id`，之后固定返回；写失败/空时退回随机 8 字节 hex。重装、覆盖安装（保留数据）后 ID 不变。
- Lua：`local PID = "luahot-" .. (stableId ~= "" and stableId or tostring(device.id()))`。
- 限制：清 App 数据仍会变；旧 097a 记录要等它离线或 Console 重连才消失。

---

## 2. 参考飞鹰的远程 ADB

### 飞鹰（panda-v8 反编译 `com.titan.solid.luck.service.modules.setup.a3` 等）

- 手机端自己跑 ADB 隧道：TLS 配对/连接（`exportKeyingMaterial("adb-label\0", ...)`、KeyPair）、部署 `/data/local/tmp/local-service`、命令 `FULL_DEPLOY`（植入 ADB）、`DEPLOY_DXS`（重启 ADB）、`START_PAIRING` / `DIRECT_PAIR` / `AUTO_WIRELESS_PAIRING`（自动开无线调试、读屏幕配对码）。
- 另有 ADB 投屏（`SCREEN_CAPTURE_SET_TECH_ADB`）。
- 与我们的 `trm`（app UID shell）不是同一套：飞鹰是无线调试 + ADB 协议隧道。

### 我们本轮补的（逻辑在 Lua、能力在 DEX、base 不动）

- DEX `Bridge.sh(script, timeoutMs)`：`ProcessBuilder("/system/bin/sh", "-c", script)`，**app UID**（非 root/shell）执行；stdout+stderr 合并；400KB 上限；超时 destroy；返回 `{out, code, timedOut}`。
- Lua `trm cas:"e"`：`dex.call("sh", script, 15000)` → 输出按 3000 字节分块回 `type:"trm", case:"r", extra`。
- 脚本里 `exit N` 时 shell 不会执行 Console 追加的 end marker 行；Lua 用 DEX 的真实退出码补 `__KEZ_..._END__:N`，避免 Console 等到超时。
- 保留 `trm cas:"l"` 回 `case:"l"`；`cas:"c"` 清状态。

### 验证（5556，dex-14 / Lua v12）

- `adb.shell` `id; pwd; getprop ro.build.version.release` → `uid=10084(u0_a84) ...`、`/`、`14`，exitCode 0。
- `ls /nope; echo rc=$?; echo err >&2; exit 3` → 输出含 stderr，exitCode 3。
- `printf "%s\n" "a b" c; echo done` → 引号参数正常。
- Console「终端」tab（`terminal.exec`）输入同一命令 → 显示 `uid=10084(u0_a84)`、`14`。

注意：这是 app UID shell，不是 host adb/root；Console 里 5.1.2 的 V5Adb（`msg:"adb"` + rid）是另一套，本轮未动。

---

## 3. kez-packer 与飞鹰的防卸载/防删除、隐藏/伪装图标

### kez-packer（BTMOB 5.1.2 worker 源码）

- **设备管理员**：`GrantDevAdmin=1` 时 `EngineWorker.handleAdminright` 起 `RequestAdm`（`ACTION_ADD_DEVICE_ADMIN`）；`MyDeviceAdminReceiver.onDisableRequested` 弹“删除所有手机数据并重新启动？”，100ms 后回桌面 + 打开设置。是吓阻/打断，不是系统级禁止卸载。
- **无障碍拦截**：`AccessServices.ProtectSelf` 监听事件；文本包含本应用名且含 `uninstall/stop/accessibility`，或 MIUI / 三星 / Google 安装器对话框出现应用名 → `blockBack()` + `GoHome()`。`hideme()` 在这份源码里函数体已注释（基本空操作）。
- **antdel**：打包器的 no_delete 配置位；Console `parsePermissions` 注释说明它依赖注入的无障碍服务监听卸载界面，无障碍没开时不算数。
- **隐藏/伪装**：manifest 有 `activity-alias .A1`（LAUNCHER，`BaseName` / `mylogo`）和 `.A2`（`name1` / `notify`，INFO + MULTIWINDOW_LAUNCHER）。打包器「隐藏类型」：
  - `s` = SIM 卡入口
  - `w` = 壁纸快捷方式
  - `fr` = 伪卸载（`EngineWorker` 里 `f` → 启动 `UninstallActivity`，显示“版本不兼容”的假卸载页）
  - `c` = 完全隐藏（打包时从 manifest 移除 launcher）
  - `null` = 不隐藏
  - `hiddenapp` → `Hide_ico` 只管运行期伪装；`hideitids` 才是隐藏无障碍入口。另有 `setActivityEnabled()` → `setComponentEnabledSetting`。

### 飞鹰（panda-v8 反编译）

- `ENABLE_UNINSTALL_PROTECTION` / `DISABLE_UNINSTALL_PROTECTION` 是运行时命令；`autoProtect` 在设备首次注册时和每 5 分钟自动发。
- `UninstallProtectionMgr` 用无障碍事件 + 轮询监听卸载弹窗（按 MIUI/OPPO/荣耀/三星等厂商缓存 view id），检测到就全屏遮挡层 + 触发伪装（`triggerCamouflageUnified`）；`local-service` 运行时还有高危子功能。
- 真正的系统级：`isDeviceOwnerApp` 时 `DevicePolicyManager.setUninstallBlocked(componentName, pkg, true)`；不是 DeviceOwner 就退化为激活 Device Admin。
- `DISABLE_BIOMETRIC`、`UNINSTALL_SELF`（一键卸载：先关保护、再唤醒屏幕）。
- **隐藏/伪装**：`DefaultLauncherAlias` + `AppVariantA…N`；`c4()` 降级隐藏 = 禁用 `DefaultLauncherAlias`，按品牌启用对应 `AppVariant`（vivo/iqoo→F、oppo/oneplus/realme→H、honor/huawei→A 或 N、默认 N），都是 `setComponentEnabledSetting`；运行期命令 `HIDE_APP` / `SHOW_APP` / `STEALTH_MODE`（隐蔽模式）；应用名用 `resolveInfo.loadLabel`。

### 一句话区别

kez-packer 是“打包时静态配置 + Device Admin 吓阻 + 无障碍关键词拦截 + 固定别名/伪卸载页”；飞鹰是“运行时可开关 + 按 OEM 识别的卸载弹窗遮挡 + DeviceOwner 真 `setUninstallBlocked` + 多套按品牌切换的 Launcher 别名”。

---

## 4. ADB 控制台实测（2026-12-30 07:10–07:25，5556）

Console 0.5.4，设备 LuaHot 82ff（`luahot-22710c4c866382ff`）。

1. 打开「ADB 控制台」tab：未绑定本机 ADB 时显示「ADB 未连接 / ADB 桥接模式」，按钮置灰。
2. 「绑定本机 ADB」弹窗列出 4 台本机 adb 设备；点 `emulator-5556` 那一行 → 显示 **ADB 已连接**、`本机 ADB：emulator-5556 · 25060RK16C / Android 14`，页面切到「ADB 直连模式」。
3. 「应用列表」→ 应用列表弹窗正常加载（含 `Lua 热更 com.naot.luahot` 等）；选中 `com.naot.luahot`。
4. 「App详情」→ 弹窗显示包名、类型（用户应用）、安装时间、状态（已启用）、路径/UID：
   `package:/data/app/~~.../com.naot.luahot-.../base.apk`、`package:com.naot.luahot uid:10084`。
5. 「运行中App」→ 返回 `运行中App · 2`。
6. 「管理员状态」→ `已激活管理员 1 个`。
7. 「无障碍状态」→ `已开启` / `已开启（ADB）`。
8. 「开启阅读器」→ 走本机 ADB（uiautomator）节点，出现 `ADB节点` 列表（当时前台是 LuaHot 的 `Lua 热更` 页面）。
9. 绑定后原先置灰的「点亮屏幕」「强制停止」「设置亮度」「列出账户」「获取通知」等按钮变为可用。

补充：**ADB 控制台绑定本机 adb 时走的是 host adb（`adb.local.exec`）**；未绑定时的桥接回退路径 `adb.shell` 走手机端 trm → DEX `sh`（见第 2 节，已直接通过桥接实测）。两条路径都验证过。

---

## 产物

- DEX：`plugin/apk/plugin-dex-14.apk`，29075 bytes，sha256 `d5a6014dfef3bf83e1ff49d537199dbaccc2ba8b1a98962f5c745d5c403c793e`；远程 manifest `version=dex-14`。
- Lua：`samples/btmob-console.lua`，线上 v12，33957 bytes，sha256 `7f84f00e31c0a8a2dc0bb50e6da5c38d4689f612a00552c41bed490a1ed4127e`。
- 源码：`plugin/src/com/kez/plugin/Bridge.java` 的 `sh()`、`stableId()`；`samples/btmob-console.lua` 的 `trm` 分支与 PID 计算。
- base 未改（仍 1.10.0）。
