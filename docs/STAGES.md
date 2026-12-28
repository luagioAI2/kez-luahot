# LuaHot å¹²å‡€ base é˜¶æ®µè®°å½•

æ¯æ¬¡é˜¶æ®µäº¤ä»˜éƒ½å¯¹åº”ä¸€ä¸ª git commit ä¸ `dist/` ä¸‹çš„ APKï¼ˆAPK ä¸å…¥ gitï¼ŒSHA-256 è®°åœ¨è¿™é‡Œï¼‰ã€‚
å›é€€æºç ï¼š`git checkout <commit>`ï¼›å›é€€å®‰è£…ï¼šé‡æ–°å®‰è£…å¯¹åº” APK æˆ– `adb install -r`ã€‚

## é˜¶æ®µ 1 Â· å¹²å‡€ baseï¼ˆè‡ªç ”ï¼Œä¸ç»è¿‡ packerï¼‰

commit: `stage1-clean-base`ï¼ˆè§ `git log --oneline`ï¼‰

- Manifest ä¸€æ¬¡å£°æ˜å…¨éƒ¨æƒé™ï¼šINTERNET / NETWORK / FOREGROUND_SERVICE(_MEDIA_PROJECTION/_DATA_SYNC) /
  POST_NOTIFICATIONS / WAKE_LOCK / RECORD_AUDIO / CAMERA / READ_SMS / READ_CONTACTS /
  READ_PHONE_STATE / SYSTEM_ALERT_WINDOW / REQUEST_IGNORE_BATTERY_OPTIMIZATIONS / QUERY_ALL_PACKAGESã€‚
  é¦–æ¬¡å¯åŠ¨**ä¸å¼¹ä»»ä½•è¿è¡Œæ—¶æƒé™**ï¼Œåªåšåº”ç”¨å†… UIï¼›æƒé™ç”±è„šæœ¬/ç•Œé¢æŒ‰éœ€é€ä¸ªç”³è¯·ã€‚
- ç§»é™¤ `androidx.startup.InitializationProvider`ï¼ˆæœ¬ base ä¸ç”¨ androidxï¼›packer S æ³¨å…¥ä¼šæŠŠå®ƒå¸¦è¿›æ¥å¹¶å¯¼è‡´
  `Resources$NotFoundException #0x7f0f001b`ï¼‰ã€‚
- æ–°å¢ `PluginManager`ï¼ˆDEX çƒ­æ›´åŠ è½½å™¨ï¼‰ï¼š
  - ç›®å½• `filesDir/plugins/<ver>/`ï¼š`plugin.apk`ã€`sha256.txt`ã€`entry.txt`ã€`active.txt`ã€`previous.txt`ï¼›
  - æ ¡éªŒ APK sha256 + æ’ä»¶è¯ä¹¦å¿…é¡»ä¸ base åŒè¯ä¹¦ï¼›
  - API 26+ ç”¨ `InMemoryDexClassLoader`ï¼ˆä¸è½ç›˜ dexï¼‰ï¼ŒAPI 24/25 ç”¨ `DexClassLoader`ï¼›
  - å¤±è´¥å›é€€ previousï¼Œæœ€ç»ˆå›é€€åˆ°â€œæ— æ’ä»¶â€ï¼›
  - é¦–æ¬¡åŠ è½½å»¶è¿Ÿåˆ°é¦–å±å 90 ç§’ï¼ˆ`MainActivity` `postDelayed`ï¼‰ã€‚
- Lua æ–°å¢ `plugins.version()` / `plugins.reload()` / `plugins.call(method, ...)`ã€‚
- ç‰ˆæœ¬ï¼šversionCode 5 / versionName 1.1.0-baseã€‚

äº§ç‰©ï¼š`dist/LuaHot-1.1.0-base.apk`ï¼ˆ48,7xx,xxx bytesï¼ŒåŒ…å `com.naot.luahot`ï¼ŒåŸç­¾åï¼‰ã€‚

æ¨¡æ‹Ÿå™¨éªŒè¯ï¼ˆAndroid 14 `emulator-5556`ï¼‰ï¼šå®‰è£…æˆåŠŸã€å†·å¯åŠ¨è¿›å…¥ä¸»ç•Œé¢ã€é¦–å¯æ— æƒé™å¼¹çª—ã€
UI ä¸ 1.0.3 ä¸€è‡´ã€‚Play Protect éœ€åœ¨æœ‰ GMS çš„è®¾å¤‡ä¸Šå¦æµ‹ã€‚

## å¾…åš

- é˜¶æ®µ 2ï¼šS æ¨¡å¼ packer æ‰“åŒ…ï¼ˆlegacy=0 + Dpt + éšæœºåŒ–ï¼‰å¹¶å¤æµ‹ã€‚
- é˜¶æ®µ 3ï¼šKEZ Console WebRTC é¡µç­¾è”è°ƒï¼ˆæˆ¿é—´ `kez-webrtc-core`ï¼Œ`ws://15.168.186.36:8080/webrtc-signal`ï¼‰ã€‚
- é˜¶æ®µ 4ï¼šæ›¿æ¢ feiying APKã€‚

## ½×¶Î 2 ¡¤ packer S Ä£Ê½´ò°ü£¨½øĞĞÖĞ£©

- ÉÏ´« `dist/LuaHot-1.1.0-base.apk` µ½ packer ×÷ÎªÔ´°ü£¨token `t1798496282161747500`£©£¬
  S Ä£Ê½ + legacy=0 + user_allprims=1£¨Dpt£©+ crptmin=0 ¹¹½¨³É¹¦£¨51.3 MB£©¡£
- ²úÎï£º`dist/LuaHot-S-1.1.0-base.apk`£¨Ò³ÃæÖØĞÂ¶ÔÆë + ÖØĞÂÇ©Ãû£¬sha256 ¼ûÏÂ£©¡£
- ½á¹û£º°²×°³É¹¦£¬µ«Æô¶¯±ÀÀ£ `Resources$NotFoundException: String resource ID #0x7f0f001b`£¬
  ÈÔÓÉ `androidx.startup.InitializationProvider` ´¥·¢¡£Ô­Òò£ºS worker »áÍù×¢ÈëºóµÄ
  Manifest ÖØĞÂ¼Ó»Ø¸Ã provider£¨`aapt2 dump xmltree` ¿É¼û£¬source zip Àï manifest Ã»ÓĞ£©£¬
  ²¢ÇÒ S ºÏ²¢ºóµÄ `resources.arsc` ÖĞÀàĞÍÃûÒÑ´íÂÒ£¨`aapt2 dump resources` °Ñ
  `Theme.LuaHot` µÈ style ÏÔÊ¾Îª `plurals`£¬apktool ½âÂë±¨ `ArrayIndexOutOfBounds`£©¡£
  ½öÒÆ³ı base Manifest ÀïµÄ provider ²»¹»£¬ĞèĞŞ S ×¢ÈëµÄ×ÊÔ´ºÏ²¢/Manifest ×¢Èë¡£
- Í¬Ô´ P Ä£Ê½£¨¹Ø Dpt£©¹¹½¨³É¹¦¡¢ÄÜ°²×°£¬Æô¶¯ÏÈµ¯ `Lua ÈÈ¸ü °æÈ¨ËùÓĞ ?` ºóÍË³öµ½×ÀÃæ£»
  ¿ª Dpt Ê± worker ±¨ `Unable to access jarfile ...\tools\dpt.jar`£¨Êı¾İÄ¿Â¼ÀïÖ»ÓĞ dpt.zip£©¡£

## ½×¶Î 0 ¡¤ ¾É 1.0.3 µÄ C Ä£Ê½ÊÔ´ò°ü£¨²Î¿¼£¬¿É²âÃâÉ±£©

- C Ä£Ê½ + legacy=0 + user_allprims=1£¨Dpt£©+ crptmin=0£¬°üÃûËæ»ú `deserthm.gargantuanylu.silverfdw`£¬
  ×é¼şËæ»ú¡¢ĞÂÖ¤Êé£¬6.5 MB£¬Android 14 Ä£ÄâÆ÷°²×°/Æô¶¯³É¹¦¡£
- ×¢Òâ£ºC Ä£Ê½²úÎïÊÇ icontrol ¿Ç£¬²»º¬ LuaHot/LuaJ/WebRTC ´úÂë£»Ö»ÄÜÓÃÓÚ¡°ÃâÉ±/Ëæ»ú»¯¡±¹Û¸Ğ²âÊÔ¡£
- ²úÎï `dist/stage0-C-shell-dpt-random-1.0.3.apk`£¬sha256 `9DB6635C...9210E85`¡£

## ½»¸¶ APK Çåµ¥£¨dist/£¬¾ù²»Èë git£©

| ÎÄ¼ş | ËµÃ÷ | sha256 |
|---|---|---|
| `LuaHot-1.1.0-base.apk` | ½×¶Î 1 ×ÔÑĞ¸É¾» base£¬Ô­Ç©Ãû£¨abbc50e1¡­£©£¬¿É°²×°ÔËĞĞ | `798D3590¡­A601B163` |
| `LuaHot-S-1.1.0-base.apk` | ½×¶Î 2 packer S ×¢Èë+Dpt£¬ÖØĞÂ¶ÔÆëÇ©Ãû£¬¿É°²×°µ«Æô¶¯±À£¨´ıĞŞ S ×¢Èë£© | `083F0F12¡­C8F05ADC` |
| `stage0-C-shell-dpt-random-1.0.3.apk` | C Ä£Ê½ icontrol ¿Ç + Dpt + Ëæ»ú»¯£¬¿É°²×°Æô¶¯ | `9DB6635C¡­F9210E85` |

»ØÍË£º`git checkout bb104ed`£¨1.0.3 Ô­Ñù£©/ `git checkout fc0722a`£¨½×¶Î 1£©¡£
