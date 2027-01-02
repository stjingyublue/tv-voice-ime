# 极米Z4X语音输入法（XGIMI Z4X TV Voice IME）

给老安卓电视 / 投影用的自建输入法：遥控器按住【语音键】说话，松手文字直接落进输入框；面板上还带一套完整的文字编辑能力（选择、全选、复制、剪切、粘贴、历史、剪贴板）。v4.6 起并联了 26 键拼音输入，语音与编辑两条链路保持原样。

- 包名：`com.xgimiZ4xp.voiceime`
- 桌面显示名：极米Z4X语音输入法
- 输入法服务：`com.xgimiZ4xp.voiceime/.VoiceIME`
- 无障碍按键过滤：`com.xgimiZ4xp.voiceime/com.xgimiZ4xp.voiceime.PanelKeyService`

## 适用设备（重点）

这是**给安卓老设备用的**，专为跑不动新系统、装不了新版输入法的电视和投影准备：

- Android 4.3 / API 18（armeabi-v7a），`minSdkVersion 18`
- 实测机型：极米 Z4X 纪念版（代号 NAPOLI，1280×720，已 root）
- 界面按 1280×720、遥控器方向键 + OK 键操作设计

高版本安卓理论上能装，但没测。

## 版本与回滚

| 版本 | versionCode | 说明 |
| --- | --- | --- |
| v4.12.7 | 94 | 当前发布版：语音 + 文字编辑 + 26 键拼音（剪贴板胶囊、自绘麦克风提示、实体键选焦修复） |
| v4.6.3 | 61 | 拼音两档：拼音两档 + 26 键 QWERTY + rime-ice 5 万词库 + 上屏按音节扣减 |
| v4.5 | 57 | 回滚基线：只有语音 + 文字编辑，无拼音，稳定可用 |

`v4.5` 是刻意保留的干净基线。以后拼音这条支线改坏了，直接装回 v4.5 的 APK 即可，语音和编辑功能不受影响。

## 功能

1. **语音输入**：按住遥控【语音键】说话 → 松手 → 走百度短语音识别 → `commitText` 直接落字。需要联网，不上传音频以外的任何内容。
2. **文字编辑**（一直都有，v4.6 没动过）：
   - 【菜单】胶囊：选择、全选、复制、剪切、粘贴、历史
   - 方向键：左右移光标 ±1，上下移动 ±8；按列对齐跳格
   - 内部剪贴板：复制/剪切的内容留在面板里，可以多次粘贴
3. **拼音输入**（v4.6 新增，并联，默认关）：
   - 【拼】键两档循环：关 ↔ 26 键拼音
   - 8 个候选，候选项用方向键选、OK 上屏
   - 上屏后按音节从拼音串里扣掉已消耗的字母
   - 语音落字时自动清空拼音串
   - 中/英切换、大小写、123 数字页、符符号页，黑底等宽布局
4. **词库**：rime-ice（雾凇拼音）5 万条，打包在 `assets/pinyin/dict_pinyin.dat`，首次使用解压到应用私有目录。

## 已知限制

- 词库超过约 6 万条时，设备的 AOSP 拼音解码器 `openDecoder` 会返回 false，所以停在 5 万条。
- 拼音面板不接管方向键的焦点跳转逻辑之外的行为，关机菜单、系统权限框等浮层出现时会让出按键。
- 语音识别依赖百度短语音接口（约 60 秒以内的短语音）。

## 安装

```bash
adb connect <设备IP>:5555
adb shell ime set com.sohu.inputmethod.sogou.tv/.SogouIME     # 先切到别的输入法，避免装的时候冲突
adb push 极米Z4X语音输入法_v4.6.3.apk /data/local/tmp/v.apk
adb shell pm install -r /data/local/tmp/v.apk
adb shell "settings put secure enabled_accessibility_services 'com.xgimi.duertts/com.xgimi.duertts.MonitorService:com.xgimiZ4xp.voiceime/com.xgimiZ4xp.voiceime.PanelKeyService'"
adb shell settings put secure accessibility_enabled 1
adb shell ime set com.xgimiZ4xp.voiceime/.VoiceIME
```

注意：**不要 force-stop 这个输入法**，停掉后会掉回搜狗键盘，面板就不出现了。要切回去用 `ime set`。

## 构建

`build.sh` 走的是老式命令行链，不依赖 Gradle：

```
$HOME/sdk/android-14/{aapt,zipalign,apksigner,d8}
$HOME/sdk/android-33-ext4/android.jar
ecj.jar
```

```bash
bash build.sh     # 产物 voiceime.apk
```

## 源码结构

```
src/com/xgimiZ4xp/voiceime/VoiceIME.java        输入法主体：面板、语音、编辑、拼音层
src/com/xgimiZ4xp/voiceime/PinyinEngine.java    拼音解码器封装（JNI）
src/com/xgimiZ4xp/voiceime/SylTable.java        音节表，用于上屏扣减
src/com/xgimiZ4xp/voiceime/PanelKeyService.java 无障碍按键过滤（保活自愈）
src/com/android/inputmethod/pinyin/…            AOSP JNI 接口类（类名写死，不能改）
assets/pinyin/libpinyinime.so                   AOSP 拼音解码器（armv7）
assets/pinyin/dict_pinyin.dat                    rime-ice 5 万词条
res/                                            图标与布局资源
```

## 许可

- 本工程自有代码：MIT
- `assets/pinyin/libpinyinime.so` 与 `com.android.inputmethod.pinyin` 下的 JNI 接口类来自 AOSP PinyinIME，Apache License 2.0
- `assets/pinyin/dict_pinyin.dat` 由 [rime-ice](https://github.com/iDvel/rime-ice) 的词表转换而来，rime-ice 采用 **GPL-3.0**。也就是说这个二进制词库文件随包分发时按 GPL-3.0 处理；要严格保持 MIT 的话，可以删掉这个文件，改为让使用者自己导入词库（代码会在首次启动时重新解压）。
