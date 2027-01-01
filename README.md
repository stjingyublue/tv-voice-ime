# xgimiZ4XTV-invoice-ime（极米 Z4X 语音输入法）

**安卓 4.3（SDK 18）老电视 / 老投影专用**的语音输入法：按遥控器语音键说话 → 百度短语音识别 → 文字直接落进当前输入框；同时自带一套**用遥控器就能完成的文字编辑、复制、粘贴与剪贴板历史**。

项目最初在 **极米 Z4X 纪念版投影（Android 4.3 / SDK 18，1280×800，已 root）** 上开发与验证。同类老安卓电视、投影、盒子可参考，但未逐一实测。

这类老设备痛点很统一：遥控器自带语音键，但系统自带的语音助手只走语义理解（直接把话变成“打开 xx”的内建指令），**不会把识别结果当文字输入到输入框里**；装个软键盘，用遥控方向键一个字一个字选又很别扭。这个项目就是把“说话”当成“打字”。

> **当前基准版本：v4.5（versionCode 57）**
> 面板接管、菜单胶囊、剪贴板历史、系统浮层（极米关机菜单）让键均已实测通过。
> 后续支线改造如果出问题，直接 `pm install -r` 装回 `v4.5` 的 APK 即可回到这个可用状态。
> 完整说明见 [docs/说明.md](docs/说明.md)，回滚步骤见 [docs/v4.5.md](docs/v4.5.md)。

---

## 一、功能特性

- **语音转文字**：常开麦克风 + 能量自动断句（约 1.1 秒静音切一段），逐段送百度短语音识别，识别结果 `commitText` 落框；自动去掉识别结果里的标点。
- **文字编辑 / 复制 / 粘贴 / 剪贴板**（只有遥控器也能完整改字）：
  - 【菜单】键弹胶囊：`选择 / 全选 / 复制 / 剪切 / 粘贴 / 历史`
  - 【选择】一步出阴影，`←→` ±1 字、`↑↓` ±8 字扩缩；【全选】整段选中
  - 【复制】/【剪切】后阴影撤掉、光标回原位、胶囊不收起，此时实体方向键直接移光标，按 OK 即粘贴
  - 【粘贴】把最近一次复制的文字插到光标处
  - 【历史】剪贴板保留最多 6 条，竖排一列、每条 5 字 + `…`、末尾【返回】，`↑↓` 挑一条 OK 就粘；同时写进系统剪贴板
- **两行按键面板**
  - 第一行：`空格 / ⌫ 删除 / ↵ 回车 / ⌨ 键盘`
  - 第二行：`1 2 3 4 5 6 7 8 9 0 . : / -`（30sp 加粗，电视上看得清）
  - 遥控方向键按“列对齐”跳焦点，OK 键执行。
- **系统浮层让键**：极米自己的关机菜单（`com.xgimi.windowsystem`）弹出时，面板一律把方向键/OK 让给系统，菜单可以正常上下选择、OK 确认。（这是 v4.5 修复的重点）
- **无障碍按键守卫**：老安卓上软键盘窗口收不到方向键，用一个 `AccessibilityService` 做按键过滤器，把方向键/OK/删除转给输入法面板。
- **无障碍列表自愈**：系统的极米语音被唤醒后会改写“已启用的无障碍服务”列表，`GuardService` 每 15 秒检查并补回。
- **模式切换**：`vkime_mode`（1=语音模式 / 0=键盘模式），可桌面一键脚本切换，也可在 App 内的切换页点按钮。

## 二、目录结构

```
.
├── AndroidManifest.xml            # 版本号在这里（versionCode / versionName）
├── build.sh                       # ECJ → d8 → aapt → zipalign → apksigner
├── res/xml/method.xml             # 输入法声明
├── res/xml/acc_svc.xml            # 无障碍服务声明（canRequestFilterKeyEvents）
├── src/com/doubao/voiceime/
│   ├── VoiceIME.java              # 输入法主体：面板、录音断句、识别、胶囊、剪贴板
│   ├── PanelKeyService.java       # 无障碍按键过滤 + 系统浮层探测（sysLayerUp）
│   ├── TestActivity.java          # 自带测试页（一个输入框，验证落字）
│   ├── SwitchActivity.java        # 桌面切换页（切语音/切搜狗键盘/进测试页）
│   ├── KickActivity.java          # 透明过渡页，逼系统重绑输入法并弹键盘
│   ├── GuardService.java          # 无障碍列表自愈
│   ├── BootFix.java               # 开机自检，恢复被冻结的系统语音
│   ├── AdbBridge.java             # 连 127.0.0.1:5555 以 shell 身份跑命令
│   └── VkRoot.java                # 特权动作封装（gmsu 优先，失败回退 su）
├── scripts/                       # 推到设备 /data/local/tmp 的辅助脚本
└── docs/
    ├── DEVNOTES.md                # 踩坑记录（强烈建议改造前先看）
    ├── v4.5.md                    # v4.5 基准版本的标识与装回步骤
    └── 说明.md                    # 完整使用说明（适用设备 / 编辑功能 / 安装）
```

## 三、构建

需要 JDK 8+、Android SDK（`android.jar`、`d8`、`aapt`、`zipalign`、`apksigner`）和 `ecj.jar`。

```bash
export ANDROID_SDK=$HOME/sdk       # 内含 android-14/ 与 android-33-ext4/android.jar
./build.sh                          # 产物：voiceime.apk
```

`build.sh` 用 `$PRJ` 自身的路径，不依赖固定的工程目录。签名用同目录的 `debug.keystore`（口令 `android`）。

> **装到真机时的签名要求**：覆盖安装必须和已装的那个包签名一致。自己从源码重新编译时，请一直用同一份 keystore。

## 四、安装与启用（root 设备）

```bash
adb connect 192.168.31.55:5555
adb push voiceime.apk /data/local/tmp/vk.apk

# 1) 先切到别的输入法，避免 force-stop 当前输入法
adb shell ime set com.sohu.inputmethod.sogou.tv/.SogouIME

# 2) 覆盖安装
adb shell pm install -r /data/local/tmp/vk.apk

# 3) 覆盖安装会把无障碍列表重置成只剩系统极米语音，必须补回
adb shell settings put secure enabled_accessibility_services \
  'com.xgimi.duertts/com.xgimi.duertts.MonitorService:com.xgimiZ4xp.voiceime/com.xgimiZ4xp.voiceime.PanelKeyService'

# 4) 切回本输入法
adb shell ime set com.xgimiZ4xp.voiceime/.VoiceIME
```

还需要把 `scripts/` 里的脚本推到 `/data/local/tmp/` 并 `chmod 755`（`VkRoot` 靠它们干活）。

## 五、使用

1. 桌面打开「切回语音输入法」→ 顶部【进入语音输入测试】；或直接打开任意 App 的输入框。
2. 点输入框，语音面板弹出（提示“麦克风就绪”）。
3. 按遥控器【语音键】说话，停顿约 1 秒自动断句，文字出现在框里。
4. 要改字：按【菜单】→ 胶囊里挑【选择】/【全选】→【复制】/【剪切】；方向键移光标后按 OK 粘贴。
5. 想用实体键盘打字：面板第一行【⌨ 键盘】或桌面「切到搜狗键盘」。

## 六、重要约束（不看会踩坑）

- 本机 `su` 只放行 `shell` / `root`，**App 不能直接 `su`**，所以走 `AdbBridge`（`127.0.0.1:5555`，shell 身份）→ `gmsu -c ...` 提权。`gmsu` 参数必须分开传，不能把整条命令用引号裹住。
- `/data` 分区 `nosuid`、`/system` 只读。
- 系统极米语音 `com.xgimi.duertts` **只能用 `pm disable`**，不要 `am force-stop`（会 `stopped=true`，之后 `am startservice` 报 Not found）。
- **当前正在用的输入法绝不能 `am force-stop`**，否则输入会话会崩。
- 遥控器被系统识别成“硬件键盘”，必须 `settings put secure show_ime_with_hard_keyboard 1` 才会弹软键盘。
- **绝对不要用 `sendevent` 注入 POWER 键长按**：这台机器长按电源=硬关机，不会自己重启，只能人工按物理按键开机。需要重启用 `adb shell reboot`。

## 七、已知限制

- 只支持百度短语音（1 分钟内的短句，逐段识别）；没有做长语音流式识别。
- 面板布局是按 1280×800 调的，换分辨率要改 `dp()` 相关尺寸。
- 依赖 root + 无障碍 + adb 桥三件套，不是“装上就能用”的普通输入法。
- 只在极米 Z4X 纪念版（Android 4.3）真机验证过，其它老安卓电视可参考但未测。

## 八、百度语音凭证

语音识别走百度短语音 API。仓库里的 `AK`/`SK` 是**占位符**，请自己申请后替换：

```java
// src/com/doubao/voiceime/VoiceIME.java
static final String AK = "YOUR_BAIDU_API_KEY";
static final String SK = "YOUR_BAIDU_SECRET_KEY";
```

申请入口：百度智能云 → 语音技术 → 短语音识别（标准版）。

## 九、许可证

MIT，见 [LICENSE](LICENSE)。

## 十、免责声明

本项目会修改系统输入法、无障碍服务与系统语音助手的状态，只适合自用的、已 root 的旧设备。刷机/改系统有风险，请自行备份。
