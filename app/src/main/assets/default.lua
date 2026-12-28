--[[
  Lua 热更 · 内置示例脚本
  ------------------------------------------------------------------
  这个脚本在首次启动时写入 App 私有目录，可被远程热更替换。
  远程更新地址返回的内容就是一份完整的 Lua 源码。

  常用 API：
    accessibility.request()      跳转系统无障碍设置（申请开启本应用的服务）
    accessibility.isEnabled()    本应用的无障碍服务是否已在系统设置中开启
    accessibility.isConnected()  无障碍服务当前是否已连接
    accessibility.click(x, y)    点击屏幕坐标
    accessibility.swipe(x1,y1,x2,y2[,durationMs])   滑动手势
    accessibility.back() / accessibility.home() / accessibility.recents()
    requestAccessibility()       等价于 accessibility.request()
    log(...)  toast(...)  sleep(ms)  http.get(url)
    device.width()  device.height()  device.density()
    hot.isStopped()              脚本是否正在被停止
]]

log("内置示例脚本已加载")
log("屏幕尺寸: " .. device.width() .. " x " .. device.height())

-- 如果还没有开启无障碍服务，就跳转到本应用的无障碍设置页
if not accessibility.isEnabled() then
    log("无障碍服务未开启，正在跳转到设置页 ...")
    accessibility.request()
    log("请在系统设置中打开「Lua 热更」的无障碍开关")
    log("等待开启（最多 60 秒）...")

    local waited = 0
    while not accessibility.isEnabled() and waited < 60000 do
        sleep(500)
        waited = waited + 500
    end
end

if accessibility.isEnabled() then
    log("无障碍服务已开启 ✓")
    -- 示例：2 秒后点击屏幕中心（取消注释即可生效）
    -- sleep(2000)
    -- local ok = accessibility.click(device.width() / 2, device.height() / 2)
    -- log("点击发送: " .. tostring(ok))
else
    log("仍未检测到无障碍服务，请开启后重新运行")
end
