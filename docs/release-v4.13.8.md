# 极米Z4X语音输入法 V4.13.8

给老安卓电视 / 投影用的自建输入法：遥控器按住【语音键】说话，松手文字直接落进输入框；面板上带一整套文字编辑能力；v4.6 起并联 26 键拼音输入；v4.13 起语音识别做成可切换的 provider，配置文件统一收进 `/sdcard/voiceime/`。

- 包名：`com.xgimiZ4xp.voiceime`
- 适配：Android 4.3 / SDK18（armeabi-v7a），实测极米 Z4X 纪念版（NAPOLI，1280×720，已 root）
- 本版：versionCode 103，versionName 4.13.8
- APK：1,279,159 字节，MD5 `a00935f56fca6da0a476fd1f00e7fea7`
- 附件名 `XGIMI-Z4X-VoiceIME-v4.13.8.apk`（GitHub 会剥离中文资产名，下载后改回「极米Z4X语音输入法_V4.13.8.apk」即可）

## 本版（4.13.8）改动

**配置文件全部收进 `/sdcard/voiceime/`**（以前散在 `/sdcard` 根目录）：

| 用途 | 新路径 |
| --- | --- |
| 正在用的配置 | `/sdcard/voiceime/asr.json` |
| 自动备份（保存前存上一版） | `/sdcard/voiceime/asr.json.bak` |
| 模板 | `/sdcard/voiceime/asr_template.json` |

- 应用启动时自动把该目录提到 `0777`，**电脑可以直接 `adb push asr.json /sdcard/voiceime/asr.json`**，不用 root shell、不会再报 `remote Permission denied`。
- 首次升级会把根目录旧的 `asr.json` / `asr_template.json` / `asr.json.bak` **复制**进新目录（旧文件保留、不删）。
- 【导入】和【恢复原来的】在找不到新目录文件时会回退读根目录那份，老配置不会丢。
- 设置页、编辑页的路径提示文案同步改成新路径。

## 4.13.x 系列要点

1. **语音识别 provider 化**（4.13.0）—— 把 VoiceIME 里的百度专有代码抽成 `AsrProvider`，内置三家、按 `order` 依次尝试：
   - `1. 百度短语音 · 百度`（baidu）：AK/SK 换 access_token，按 provider 名缓存 30 天，裸 PCM Base64，读 `result[0]`
   - `2. OpenAI兼容 · 硅基流动`（openai）：POST `/v1/audio/transcriptions`，multipart 传 WAV + model + language，`Authorization: Bearer`，读 `text`；endpoint 可改，硅基流动 / Groq / OpenAI 官方都归这一家
   - `3. 本地whisper · 本机`（local，默认停用）：同一套 OpenAI 格式，Key 可空，走局域网 http（whisper.cpp server）
2. **桌面「切换输入法」页最下面一行加【设置语音 API 】**（4.13.0）—— 样式与前三个一致，点开进「语音 API 设置」页；输入法面板、拼音面板、焦点表、语音链路一行未动。
3. **切换页视觉改版**（4.13.5 / 4.13.6）—— 4 个按钮改圆角；左上角显示应用图标 + 「极米Z4X语音输入法」；按钮常态白底深灰字、焦点/按下蓝底白字；页面大标题改为「输入法切换和设置」；第三个按钮「切到搜狗键盘」改为**「切到系统输入法」**（实际切回原厂输入法），相关的 Toast、状态提示、日志文案一并改掉。
4. **「语音 API 设置」页排版**（4.13.5 / 4.13.6）—— 字号按 1280×720 收小、底部提示改成一行、provider 标题统一成「名称 · 厂商」、底栏两行（第一行通栏【查看编辑 asr.json】，第二行原三键）。
5. **新增 asr.json 编辑页**（4.13.5）—— 选 provider →【确认】进字段表单逐项改 →【保存并生效】（自动把上一版存 `asr.json.bak`）；另有【查看完整 JSON】【恢复原来的】【返回】。
6. **测试页去掉多余按钮**（4.13.6）—— 删掉【试『语音输入中』提示】，只留切输入法的两个键。

> 4.13.1 ～ 4.13.4 是这条支线上连续的小步调整，没有单独留说明文档；对外可用版本以本版 4.13.8 为准。

## 与之前版本的关系

- **v4.5**（versionCode 57）的 Release 保留不动，仍是最干净的回滚基线（只有语音 + 文字编辑，无拼音）。
- **v4.12.7**（versionCode 94）的 Release 保留不动，是上一发布版。
- 4.13.x 只加 code 与改界面，**没有删除任何已有能力**：拼音仍是并联、默认关闭；语音链路与菜单胶囊逻辑未改。

## 安装 / 升级

```
adb install -r 极米Z4X语音输入法_V4.13.8.apk
```

从低版本降级会被 `INSTALL_FAILED_VERSION_DOWNGRADE` 拦住，回退旧版需先 `adb uninstall com.xgimiZ4xp.voiceime`。

装完确认无障碍按键过滤条目处于启用状态：

```
adb shell settings put secure enabled_accessibility_services "com.xgimi.duertts/com.xgimi.duertts.MonitorService:com.xgimiZ4xp.voiceime/com.xgimiZ4xp.voiceime.PanelKeyService"
adb shell settings put secure accessibility_enabled 1
```

然后在「语言和输入法」里把默认输入法设为「极米Z4X语音输入法」。

## 已知限制

- 界面对 1280×720 设计与实测，其他分辨率未适配。
- 内置拼音解码器单次上屏上限 5 字，6 字以上的影视剧名/歌名需分段选。
- 语音识别走百度短语音，需要联网；额度用完会识别失败。
- 拼音用户词库不持久化，重启后清空。
- 配置只认 `/sdcard/voiceime/`；老位置 `/sdcard` 根目录那份在升级时被复制过来，之后不再被读写。

## 源码

本版源码已同步到本 tag（`v4.13.8`，versionCode 103），含 `src/`、`res/`、`assets/`（`dict_pinyin.dat`、`libpinyinime.so`、`en_words.txt`、`en_next.txt`）与 `build.sh`。
