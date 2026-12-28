--[[
  远程热更示例脚本
  ------------------------------------------------------------------
  放到任意静态 HTTP 服务器，在 App 中填写 URL 并点击「热更并运行」。
  流程：申请无障碍 → 等待用户开启 → 等待服务连接 → 点击屏幕中心。
]]

log("远程示例脚本已启动")

-- 1) 申请无障碍：直接跳转到本应用的无障碍设置页
if not accessibility.isEnabled() then
    accessibility.request()
    log("请在系统设置中开启「Lua 热更」的无障碍服务")

    local waited = 0
    while not accessibility.isEnabled() and waited < 120000 do
        sleep(500)
        waited = waited + 500
    end
end

if not accessibility.isEnabled() then
    log("等待超时：无障碍服务仍未开启")
    return
end

-- 2) 等待系统完成服务绑定（通常几百毫秒）
local waited = 0
while not accessibility.isConnected() and waited < 5000 do
    sleep(200)
    waited = waited + 200
end

if not accessibility.isConnected() then
    log("无障碍已开启，但服务尚未连接，请稍后重新运行")
    return
end

log("无障碍服务已连接 ✓")

-- 3) 3 秒后点击屏幕中心；可替换成你自己的自动化逻辑
sleep(3000)
local w, h = device.width(), device.height()
local ok = accessibility.click(w / 2, h / 2)
log("点击 (" .. (w / 2) .. ", " .. (h / 2) .. ") => " .. tostring(ok))
