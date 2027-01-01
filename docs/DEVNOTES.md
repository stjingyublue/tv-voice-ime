# 开发笔记 / 踩坑记录

这份文件记录改造过程中真正踩过的坑。改代码前先看一遍，能省好几天。

## 一、版本轨迹

| 版本 | versionCode | 关键变化 |
| --- | --- | --- |
| v3.4 | 46 | 文字编辑动作全部收进【菜单】胶囊 |
| v3.9 | 51 | 历史改竖排一列 6 条、每条 5 字 |
| v4.0 | 52 | 修 capPost 分支漏拦 OK（按 OK 误触下方面板键） |
| v4.1 | 53 | ✗ 用 `hasWindowFocus()` 判断浮层 → 面板方向键全哑，已回滚 |
| v4.2 | 54 | 只认 android/systemui 包名 → 仍无法放行关机菜单 |
| v4.3 | 55 | 加上 `com.xgimi.windowsystem`，确认元凶 |
| v4.4 | 56 | 加诊断日志 |
| **v4.5** | **57** | **最终修法：无障碍窗口事件 + 每次按键探活动窗口包名，命中则放行** |

## 二、为什么软键盘窗口收不到方向键

老安卓上 IME 窗口是 `FLAG_NOT_FOCUSABLE` 的（就是要它不抢焦点），结果方向键被系统当成“没人用”而发往别处。
解法：用一个 `AccessibilityService`（`canRequestFilterKeyEvents=true`）做过滤器，在 `onKeyEvent` 里把方向键/OK/删除转给 `VoiceIME.handlePanelKey()`。

## 三、千万不要用这两种方式判“系统浮层”

1. **`hasWindowFocus()`**：软键盘窗口本来就不持焦点，永远返回 false，导致面板方向键整条链路直接死掉（v4.1 就这么崩的）。
2. **拿“活动窗口包名 vs 前台应用包名”做相等判断**：极米自己的 App、输入法自己的窗口都会被误判成浮层，正常输入时面板直接失灵。

真正可行的判法（v4.5）：

- 无障碍 `TYPE_WINDOW_STATE_CHANGED` 事件里，**类名不以 `Activity` 结尾**且包名属于 `android` / `com.android.systemui*` / `com.xgimi.windowsystem` → 置 `sysLayerUp = true`；
- 每次按键 DOWN 前用 `getRootInActiveWindow().getPackageName()` 复核一次，命中同样三个名字就是浮层，明确是应用窗口就清掉；
- `sysLayerUp` 为真时，`onKeyEvent` 直接 `return false`、`isPanelActive()` 也返回 false，按键全交系统；
- 兵底：标志超过 2 分钟无新证据自动失效。

## 四、极米关机菜单到底是哪个程序

现场取证（`dumpsys window windows`）：

```
mOwnerUid=1000  package=com.xgimi.windowsystem
appop=SYSTEM_ALERT_WINDOW
mAttrs=WM.LayoutParams{(0,0)(fillxfill) sim=#10 ty=2003 fl=#20000 fmt=1}
mCurrentFocus=Window{... u0 com.xgimi.windowsystem}
```

结论：菜单来自 `/system/app/systwind.apk`（`com.xgimi.windowsystem`，persistent、`sharedUserId=android.uid.system`、uid=1000），是个 **TYPE_SYSTEM_ALERT(2003) 的非 Activity 窗口**，无障碍事件里的类名是 `android.widget.RelativeLayout`。文字硬编码在 `classes.dex`（`com/xgimi/windowsystem/shutdownview/Myadpter`）。

这个菜单是 **短按一次遥控电源键** 弹出的（不是长按）。

## 五、绝对禁止：sendevent 注 POWER 长按

用 `sendevent /dev/input/event0` 注 code 116 按住再抬起，**在这台机器上等于硬关机**：关得很死，不会自己重启，必须人工按物理按键才能开机。

- 电源相关验证只用短按：`adb shell input keyevent 26`
- 要重启用 `adb shell reboot`
- 验证“系统浮层抢键”请用不关机的等效方式，例如：
  ```bash
  adb shell su -c 'service call statusbar 1'   # 展开通知栏
  adb shell su -c 'service call statusbar 2'   # 收起
  ```

## 六、特权链路（为什么 App 里要内置一个 adb 客户端）

本机 `su` 只放行 `shell` / `root`，App（uid 100xx）直接调 `su` 会被拒。但设备上的 `adbd` 就是 shell 身份，于是：

`App` → `AdbBridge`（`127.0.0.1:5555`，shell）→ `gmsu -c <动作>` → 就拿到了 root 能力。

细节：

- `gmsu`（`/system/xbin/gmsu`）参数必须**分开传**，用引号包整条命令会 `exec failed ... No such file or directory`，所以复杂动作一律写成 `/data/local/tmp/*.sh` 再调。
- 失败回退 `su -c`（会弹“已允许 控制台程序 获取权限”提示）。
- `ime set` / `settings put` 这类命令以 shell 身份就能直接执行，不必过 gmsu。

## 七、无障碍列表会被系统语音改写

`com.xgimi.duertts` 被唤醒时会把 `enabled_accessibility_services` 改写成只剩它自己，我们的 `PanelKeyService` 被摘掉。`GuardService` 每 15 秒检查一次并补回。

另外：覆盖安装 APK 也会把该列表重置，装完必须手动补回（见 README 安装步骤）。

## 八、调试方法

日志（关键字 `VKIME`）：

```bash
adb logcat -d -v time | grep VKIME
```

关键日志：`keyDown=<code>`、`胶囊已弹出 mode=`、`胶囊确认=`、`守卫看到按键 code= act= 前台=`、`按键转派=`、`浮层窗口事件 pkg= cls=`、`系统浮层出现=`、`系统浮层在上面，按键放行 code=`、`活动窗口根节点包名=`。

遥控键码（`/dev/input/event0` 原始扫描码，用于 `sendevent` 验证——**就是 POWER 不能碰**）：

| 键 | code |
| --- | --- |
| 上 | 103 |
| 下 | 108 |
| 左 | 105 |
| 右 | 106 |
| 菜单 | 139 |
| 语音 | 62 |
| HOME | 102 |
| 电源 | 116（**严禁注入**） |

注意：`adb shell input keyevent` 注入的按键**不会**进无障碍过滤器（只能验 IME 自己的 `onKeyDown`）；要验过滤器逻辑必须走 `sendevent`。

## 九、其他小坑

- 遥控被识别成硬件键盘，必须 `settings put secure show_ime_with_hard_keyboard 1` 才会弹软键盘。
- `/data` 分区 `nosuid`，放在那里的可执行文件不能带 suid。
- 当前正在用的输入法**绝不能** `am force-stop`（输入会话会崩）。
- 同一遥控键会从 IR 与 MCE 两个节点各报一次，菜单键还会被 IME 自己再转一遍，所以 `handlePanelKey()` 里做 130ms 同键去重。
- 胶囊用 `WindowManager.TYPE_PHONE` 挂悬浮窗，Android 4.3 上只要清单里声明 `SYSTEM_ALERT_WINDOW` 即可，不需要运行时授权。
- 顺得提一句：`sendKeyEvent`（回车）在某些 TV 输入框里会触发提交，写表单时注意。
