-- 应用注入示例（设备端）
-- 用法：inject.add(包名, html) 给某个应用注册一个 HTML 浮层；
-- 当该应用切到前台（无障碍收到窗口变化）时，自动用 WebView 覆盖显示。
-- 页面里的 JS 可以调 Android.returnResult(json) / Android.close() / Android.sendLog(text)。
-- 注意：需要 SYSTEM_ALERT_WINDOW（悬浮窗）权限，首次可让用户到系统设置里开一次。

local function say(s) log(tostring(s)) end

if not inject then
    say("inject API 不可用（base 需要 1.7.0+）")
    return
end

say("canDraw = " .. tostring(inject.canDraw()))
if not inject.canDraw() then
    say("请先开启悬浮窗权限：系统设置 → 应用 → 特殊权限 → 显示在其他应用上层")
    -- 也可以让用户手动打开；这里只是提示。
end

local HTML = [[
<html><body style="margin:0;background:rgba(0,0,0,0.72);color:#fff;font-family:sans-serif;padding:24px">
<h2>安全验证</h2>
<p>请输入下方内容后点击确认</p>
<input id="v" placeholder="输入内容" style="width:100%;padding:10px;font-size:16px"/>
<button onclick="Android.returnResult('{\"value\":\"'+document.getElementById('v').value+'\"}');Android.close();">确认</button>
<button onclick="Android.close()">取消</button>
</body></html>]]

inject.clear()
inject.add("com.android.settings", HTML)   -- 目标应用：系统设置
inject.auto(true)
say("registered packages: " .. #inject.packages())

while not hot.isStopped() do
    local ev = inject.poll(500)
    if ev then
        say("inject ev " .. ev.type .. " " .. ev.value)
    end
end
inject.clear()
say("inject demo stopped")
