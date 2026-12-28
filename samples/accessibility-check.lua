--[[
  无障碍申请验证脚本
  ------------------------------------------------------------------
  验证目标：确认「热更后的 Lua 脚本」自己调用了 accessibility.request()。

  测试步骤：
    1. 先在系统设置里关闭本应用的无障碍服务（状态变为「未开启」）。
    2. 把本脚本发布到服务器（新版本）。
    3. 回到 App，点击「热更并运行」（不要点「开启无障碍权限」按钮）。
    4. 如果自动跳到系统无障碍设置页，且日志里出现本脚本的版本标记，
       就说明是这份新 Lua 发起的申请。
    5. 在设置页打开「Lua 热更 · 无障碍执行」，返回 App，
       日志会继续输出「检测到无障碍已开启」「验证成功」。
]]

local VERSION = "verify-accessibility-v1"
local WAIT_MS = 120000

log("===== " .. VERSION .. " 开始 =====")
log("运行前 enabled=" .. tostring(accessibility.isEnabled())
    .. " connected=" .. tostring(accessibility.isConnected()))

if not accessibility.isEnabled() then
    log("新 Lua 正在调用 accessibility.request() ...")
    local requested = accessibility.request()
    log("accessibility.request() 返回: " .. tostring(requested))
    log("现在应自动出现系统无障碍设置页")

    local waited = 0
    while not accessibility.isEnabled() and waited < WAIT_MS do
        sleep(500)
        waited = waited + 500
    end
end

if accessibility.isEnabled() then
    local waited = 0
    while not accessibility.isConnected() and waited < 5000 do
        sleep(200)
        waited = waited + 200
    end
    log("检测到无障碍已开启, connected=" .. tostring(accessibility.isConnected()))
    if accessibility.isConnected() then
        log("===== " .. VERSION .. " 验证成功 =====")
    else
        log("===== 无障碍已开启，但服务尚未连接 =====")
    end
else
    log("===== 等待超时：无障碍仍未开启 =====")
end
