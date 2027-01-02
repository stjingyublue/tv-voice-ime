# 极米Z4X语音输入法 v4.13.9（versionCode 104）

## 这个版本修了什么

**症状**：在百度智能云控制台重置 Secret Key、把新的 AK/SK 写进 `/sdcard/voiceime/asr.json` 之后，语音输入面板一直显示「识别失败」。

**根因**：`AsrProvider.baiduToken()` 的 token 缓存只按「provider 名字 + 到期时间」保存，完全不校验 AK/SK 是否变过。重置密钥时百度把旧 token 全部吊销，但 App 本地记录的到期日还有大半个月，于是一直复用那张已作废的票，百度返回 `err_no=3302 / 110: Access token invalid`。

**修法（三项）**：

1. **token 缓存键加入 AK/SK 指纹** —— 键名变成 `asr_token_<名字>_<指纹>`。只要 `key` 或 `secret` 变了，指纹就变，自动改用新的缓存位，不会再抱着旧 token 不放。
2. **遇到 3302 自动救一次** —— 识别返回 3302 时清掉该 provider 的 token 缓存、重新换票、再发一次请求，用户不需要做任何操作（日志里会有一条 `百度 token 已失效（3302），清缓存重新换票后重试一次`）。
3. **清历史遗留键** —— 清掉 v4.8 时代留下的全局 `token` / `exp` 两个 prefs 键，免得和新键混淆。

## 安全说明（本版起源码与 APK 里都不含真实密钥）

- `VoiceIME.java` 里出厂默认的 AK/SK 现在是占位符 `YOUR_BAIDU_API_KEY` / `YOUR_BAIDU_SECRET_KEY`，是 v4.13.9 起对源码与 APK 统一的处理。
- 真实凭据只从 `/sdcard/voiceime/asr.json` 读，请自己填；也可以 `adb push` 一份进去。
- 因此：**首次安装后如果不填 AK/SK，语音识别会提示「取 token 失败（检查 AK/SK）」**，这是预期行为，不是坏了。

## 升级方式

覆盖安装即可，配置、剪贴板、拼音词库都保留：

```bash
adb push 极米Z4X语音输入法_v4.13.9.apk /data/local/tmp/v.apk
adb shell pm install -r /data/local/tmp/v.apk
adb shell settings put secure enabled_accessibility_services 'com.xgimi.duertts/com.xgimi.duertts.MonitorService:com.xgimiZ4xp.voiceime/com.xgimiZ4xp.voiceime.PanelKeyService'
adb shell settings put secure accessibility_enabled 1
adb shell ime set com.xgimiZ4xp.voiceime/.VoiceIME
```

装完第一次识别会自动重新换票，无需再改 provider 名字。

## 附件

`XGIMI-Z4X-VoiceIME-v4.13.9.apk` —— Android 4.3 / API 18（armeabi-v7a），1,279,159 字节。
