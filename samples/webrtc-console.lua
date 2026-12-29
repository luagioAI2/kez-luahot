-- WebRTC 控制台验证脚本（设备端）
--
-- 用途：设备端主动申请 MediaProjection 屏幕共享，通过 WebRTC 把屏幕推给
-- KEZ 的「WebRTC 控制台」，并通过 DataChannel 接收原始触摸事件。
--
-- 本脚本只负责“逻辑”：事件状态处理、触摸手势判定、坐标换算、无障碍执行。
-- native 只负责 WebRTC/MediaProjection/信令/DataChannel 传输。
--
-- 使用前确保：
--   1. 无障碍服务已开启；
--   2. 发布前按实际环境修改 SIGNAL_URL / ROOM；
--   3. KEZ 控制台的房间号与 ROOM 相同。

local SIGNAL_URL = "ws://15.168.186.36:8080/webrtc-signal"
local ROOM = "kez-webrtc-core"

-- 跨 NAT/公网时使用 TURN（标准 RTCIceServer 数组 JSON）；空数组表示只直连。
-- 公开仓库里保持为空，发布到热更服务器前由发布步骤注入实际 TURN 配置。
local ICE_SERVERS_JSON = [=[[{"urls":["turn:15.168.186.36:443?transport=tcp"],"username":"kez-turn","credential":"jBgkAQTG9Jcz5JX6xcN-LMhuqVNcmUY7"}]]=]

-- 触摸判定参数（可热更新调整）
-- 投屏模式：entire=整屏（默认，createConfigForDefaultDisplay），
-- single=单应用（createConfigForUserChoice，Android 14+ 会弹应用选择器）。
local CAPTURE_MODE = "entire"

local TAP_MAX_DISTANCE = 0.035      -- 归一化距离
local TAP_MAX_DURATION_MS = 600

-- LuaJ 的全局 log 已由 App 提供，这里直接封装一个本地别名。
local function say(msg)
    log(msg)
end

-- DEX 插件（可选）：加载后点按/滑动走 DEX Bridge，否则回退到 base 的无障碍 API。
local function tap(x, y)
    if plugins and plugins.version() ~= "" then
        return plugins.call("click", x, y, 60)
    end
    return accessibility.click(x, y)
end

local function swipe(x1, y1, x2, y2, ms)
    if plugins and plugins.version() ~= "" then
        return plugins.call("swipe", x1, y1, x2, y2, ms)
    end
    return accessibility.swipe(x1, y1, x2, y2, ms)
end

if not accessibility.isEnabled() then
    say("WebRTC 示例：请先开启无障碍服务")
    accessibility.request()
    local waited = 0
    while not accessibility.isEnabled() and waited < 60000 do
        sleep(500)
        waited = waited + 500
    end
end

if not accessibility.isEnabled() then
    say("WebRTC 示例：无障碍未开启，脚本退出")
    return
end

while not accessibility.isConnected() do
    sleep(200)
end

if not webrtc.start(SIGNAL_URL, ROOM, ICE_SERVERS_JSON, CAPTURE_MODE) then
    say("WebRTC 示例：启动失败（可能已有会话在运行）")
    return
end

say("WebRTC 示例已启动，房间：" .. ROOM .. "，DEX=" .. tostring(plugins and plugins.version()))
say("请在系统弹窗中允许屏幕共享，然后切到游戏；客服控制台会连接本房间。")

local W = device.width()
local H = device.height()
local pointer = nil

local function handleControl(msg)
    -- cancel 只有时间戳
    local cancelTs = msg:match("^cancel (%d+)$")
    if cancelTs then
        pointer = nil
        return
    end

    local kind, x, y, ts = msg:match("^(%a+) ([%d%.]+) ([%d%.]+) (%d+)$")
    if not kind then
        say("WebRTC 控制消息无法解析：" .. msg)
        return
    end

    local nx = tonumber(x)
    local ny = tonumber(y)
    local now = tonumber(ts)

    if kind == "down" then
        pointer = {x0 = nx, y0 = ny, x = nx, y = ny, t0 = now, t = now}
    elseif kind == "move" then
        if pointer then
            pointer.x = nx
            pointer.y = ny
            pointer.t = now
        end
    elseif kind == "up" then
        if pointer then
            local dx = nx - pointer.x0
            local dy = ny - pointer.y0
            local dist = math.sqrt(dx * dx + dy * dy)
            local duration = math.max(0, now - pointer.t0)
            local sx = pointer.x0 * W
            local sy = pointer.y0 * H
            local ex = nx * W
            local ey = ny * H

            if dist <= TAP_MAX_DISTANCE and duration <= TAP_MAX_DURATION_MS then
                local ok = tap(ex, ey)
                say(string.format("远程点按 (%.0f, %.0f) => %s", ex, ey, tostring(ok)))
            else
                local swipeMs = math.max(120, math.min(3000, duration))
                local ok = swipe(sx, sy, ex, ey, swipeMs)
                say(string.format("远程滑动 (%.0f, %.0f) -> (%.0f, %.0f) %dms => %s",
                        sx, sy, ex, ey, swipeMs, tostring(ok)))
            end
            pointer = nil
        end
    else
        say("WebRTC 未知触摸事件：" .. msg)
    end
end

while not hot.isStopped() do
    local ev = webrtc.poll(200)
    if ev then
        if ev.type == "control" then
            handleControl(ev.value)
        elseif ev.type == "state" then
            say("webrtc 状态：" .. ev.value)
            if ev.value == "agent_left" then
                pointer = nil
            end
        elseif ev.type == "error" then
            say("webrtc 错误：" .. ev.value)
            break
        end
    end
end

webrtc.stop()
say("WebRTC 示例脚本结束")

