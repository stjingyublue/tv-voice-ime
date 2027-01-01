# 里程碑版 v4.5（可回滚基线）

这一版是当前验证通过的稳定基线：语音输入、面板方向键、菜单胶囊、剪贴板历史、**系统浮层（极米关机菜单）让键** 全部在真机实测通过。

## 标识

| 项 | 值 |
| --- | --- |
| versionName | 4.5 |
| versionCode | 57 |
| 包名 | com.doubao.voiceime |
| APK md5 | `c05a7459a9e877dc881bdc523a60d09e` |
| APK 大小 | 41482 字节 |
| 签名 | debug.keystore（口令 android），覆盖安装必须一直用同一份 |

## 如何去重装回这一版

```bash
adb connect 192.168.31.55:5555
adb push 极米语音输入法_v4.5_里程碑版.apk /data/local/tmp/vk450.apk
adb shell ime set com.sohu.inputmethod.sogou.tv/.SogouIME
adb shell pm install -r /data/local/tmp/vk450.apk
adb shell settings put secure enabled_accessibility_services \
  'com.xgimi.duertts/com.xgimi.duertts.MonitorService:com.doubao.voiceime/com.doubao.voiceime.PanelKeyService'
adb shell ime set com.doubao.voiceime/.VoiceIME
```

装完校对：

```bash
adb shell dumpsys package com.doubao.voiceime | grep versionName   # 应为 4.5
adb shell settings get secure default_input_method                   # 应为 com.doubao.voiceime/.VoiceIME
adb shell settings get secure vkime_mode                             # 应为 1（语音模式）
```

## 回滚注意

- 覆盖安装会把无障碍服务列表重置成只剩 `com.xgimi.duertts`，**必须**手动补回（上面第 5 行）。
- 装完如果面板不出，先确认 `show_ime_with_hard_keyboard=1`（遥控被当成硬件键盘）。

## 后续支线的建议

任何新实验（新识别、新面板、新交互）先在本版基础上开一个分支或直接改 `voiceime.java`，出问题就 `pm install -r` 回这个 APK；源码层面用本仓库的 `main` 分支当前态作参照（本文件所在 commit 即对应 v4.5 源码）。
