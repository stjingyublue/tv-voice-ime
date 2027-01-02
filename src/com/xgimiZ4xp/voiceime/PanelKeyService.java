package com.xgimiZ4xp.voiceime;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 全局按键守卫服务（无障碍）。
 * 两个职责：
 *  1) 软键盘在屏幕上时，把方向键/OK/删除转给输入法面板（不然面板按钮选不到）。
 *  2) 用着别的输入法（比如搜狗 TV 键盘）时，按遥控【语音键】就把默认输入法切回极米语音输入法，
 *     实现"语音 ⇄ 键盘"的双向切换。
 */
public class PanelKeyService extends AccessibilityService {

    static final String OURS = "com.xgimiZ4xp.voiceime/.VoiceIME";

    static volatile String homePkg = null;    // 桌面（Launcher）包名
    static volatile String fgPkg   = null;    // 当前前台包名
    static int lastKc = -1;                   // 事件去重：上一个方向键
    static long lastDownAt = 0;               // 事件去重：上一次时间戳

    /**
     * v4.1：系统自己的浮层（长按电源的关机菜单、权限框、音量条等）是不是正压在上面。
     * 为 true 时一律不接管按键，否则关机菜单里的方向键和确认键会被语音面板吃光、按不动。
     */
    static volatile boolean sysLayerUp = false;
    static long sysLayerUpAt = 0;             // 最近一次"确认系统浮层在上面"的时刻（兜底超时用）
    static final String SHUTDOWN_PKG = "com.xgimi.windowsystem";   // 极米关机菜单（uid 1000 / TYPE_SYSTEM_ALERT 2003）
    static String lastRootPkg = "";           // 诊断用：上一次看到的"活动窗口"包名

    @Override
    public void onServiceConnected() {
        Log.i(VoiceIME.TAG, "面板按键服务已连接");
        try {
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager().resolveActivity(it, 0);
            if (ri != null && ri.activityInfo != null) homePkg = ri.activityInfo.packageName;
        } catch (Throwable t) { }
        Log.i(VoiceIME.TAG, "桌面包名=" + homePkg);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence cs = event.getPackageName();
        if (cs == null) return;
        String np = cs.toString();
        // 只认"活动窗口"（类名以 Activity 结尾）；输入法窗口（VoiceIME/InputMethodService）
        // 的类名不是 Activity，自然被跳过。v2.15 用包名跳过自家包，导致从桌面回到本 App 时
        // fgPkg 还停在 launcher，面板被判成"在桌面"而弹不出来，这里修掉。
        CharSequence cn = event.getClassName();
        String cls = (cn == null) ? "" : cn.toString();
        boolean isSysPkg = np.equals("android") || np.startsWith("com.android.systemui")
                || np.equals(SHUTDOWN_PKG);
        if (!cls.endsWith("Activity")) {
            // 系统自己弹的浮层（关机菜单、权限框…）类名不是 Activity，这里记下来
            Log.i(VoiceIME.TAG, "浮层窗口事件 pkg=" + np + " cls=" + cls);
            if (isSysPkg) {
                if (!sysLayerUp) Log.i(VoiceIME.TAG, "系统浮层出现=" + np + "/" + cls);
                sysLayerUp = true;
                sysLayerUpAt = SystemClock.uptimeMillis();
            }
            return;
        }
        if (sysLayerUp && !isSysPkg) {
            Log.i(VoiceIME.TAG, "回到应用窗口=" + np + "，系统浮层已收起");
            sysLayerUp = false;
        }
        if (!np.equals(fgPkg)) Log.i(VoiceIME.TAG, "前台切换=" + np);
        fgPkg = np;
        if (homePkg != null && homePkg.equals(np)) {
            VoiceIME me = VoiceIME.inst;
            if (me != null && me.isPanelActive()) {
                Log.i(VoiceIME.TAG, "回到桌面，收起语音面板");
                me.hidePanelSelf();
            }
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        int act = event.getAction();
        if (act == KeyEvent.ACTION_MULTIPLE) return false;

        // v4.1：每次按下先用"活动窗口是不是系统浮层"校准一次，这样系统对话框收起后能立刻恢复接管，
        // 不需要依赖任何窗口事件（老固件的事件经常不发）。
        if (act == KeyEvent.ACTION_DOWN) {
            int probe = probeActiveWindow();
            if (probe == 1) {
                if (!sysLayerUp) Log.i(VoiceIME.TAG, "检测到系统浮层在前台，按键放行");
                sysLayerUp = true;
            } else if (probe == -1) {
                if (sysLayerUp) Log.i(VoiceIME.TAG, "活动窗口是应用，恢复面板接管按键");
                sysLayerUp = false;
            }
        }
        if (sysLayerUp && SystemClock.uptimeMillis() - sysLayerUpAt > 120000L) {
            Log.i(VoiceIME.TAG, "系统浮层标志超时，恢复面板接管");
            sysLayerUp = false;
        }
        if (sysLayerUp) {
            Log.i(VoiceIME.TAG, "系统浮层在上面，按键放行 code=" + kc);
            return false;
        }

        // 遥控器语音键在本机没有键值映射，到 Android 层就是 KEYCODE_UNKNOWN(0)
        Log.i(VoiceIME.TAG, "守卫看到按键 code=" + kc + " act=" + act + " 前台=" + fgPkg);

        // Home 键：顺手把面板收起来。这块老固件回桌面不会通知输入法收键盘，
        // 键盘窗口一直挂在桌面上，方向键就被它吃掉了（v2.8 的"键位锁死"）。
        // 注意：这台固件上 HOME 常常只在 ACTION_UP 才到过滤器里，所以不判 action。
        if (kc == KeyEvent.KEYCODE_HOME) {
            VoiceIME me0 = VoiceIME.inst;
            if (me0 != null && me0.isPanelActive()) {
                Log.i(VoiceIME.TAG, "按 Home，收起语音面板");
                me0.hidePanelSelf();
            }
            return false;   // Home 键本身照常交给系统
        }

        // 在桌面上（Launcher 前台）绝不接管任何按键
        if (homePkg != null && homePkg.equals(fgPkg)) {
            // 桌面上只要面板还挂着就收掉（不管按的是哪个键），否则方向键会被它吃掉
            VoiceIME me1 = VoiceIME.inst;
            if (me1 != null && me1.isPanelActive()) {
                Log.i(VoiceIME.TAG, "桌面上 panel 还挂着，收掉 (code=" + kc + ")");
                me1.hidePanelSelf();
            }
            return false;
        }

        if (kc == KeyEvent.KEYCODE_UNKNOWN) {
            // v2.8：不再自动抢语音键切输入法（原来的自动切换时序不稳，已改为一键脚本手动切）。
            // 这里只记日志，按键原样放行 —— 键盘模式下系统极米语音照常能被唤醒。
            if (act == KeyEvent.ACTION_DOWN) {
                Log.i(VoiceIME.TAG, "语音键按下(放行): 输入框=" + isEditableFocused()
                        + " 本输入法=" + isOurImeDefault());
            }
            return false;
        }

        // v4.13.3：语音 API 设置页在前台时，方向键/确认键直接交给设置页自己处理。
        // 这条通道和输入法面板完全一样（无障碍里拦到键再转派），
        // 既绕开"这台机的 Activity 窗口收不到遥控 DPAD"的问题，
        // 也避免输入法误判面板还活跃、把设置页的键吃掉。
        if (ApiSettingsActivity.isShowing()) {
            if (ApiSettingsActivity.isNavKey(kc) || kc == KeyEvent.KEYCODE_BACK) {
                if (act == KeyEvent.ACTION_DOWN) {
                    Log.i(VoiceIME.TAG, "设置页按键=" + kc);
                    ApiSettingsActivity.remoteKey(kc);
                }
                return true;   // 上抬也一并吞掉，别漏给系统
            }
        }

        // v4.13.5：asr.json 编辑页同样走这条转派通道。
        // 但编辑条在场（或输入法面板已弹出）时要放行，否则用不了【菜单】胶囊的复制/粘贴。
        if (AsrJsonEditorActivity.isShowing()) {
            if (AsrJsonEditorActivity.passThrough()) {
                // 不吞，往下走：交给 EditText / 输入法面板
            } else if (kc == KeyEvent.KEYCODE_BACK || AsrJsonEditorActivity.isNavKey(kc)) {
                if (act == KeyEvent.ACTION_DOWN) {
                    Log.i(VoiceIME.TAG, "asr编辑页按键=" + kc);
                    AsrJsonEditorActivity.remoteKey(kc);
                }
                return true;
            }
        }

        VoiceIME me = VoiceIME.inst;
        if (me == null || !me.isPanelActive()) return false;

        if (kc == KeyEvent.KEYCODE_BACK) return false;   // 返回键照旧交给系统收键盘

        if (act == KeyEvent.ACTION_DOWN) {
            // 去重统一放在 VoiceIME.handlePanelKey 里（同一键 130ms 内只处理一次），
            // 因为遥控会从 IR / MCE 两个节点各报一次，菜单键还会被 IME 自己再转一遍。
            boolean handled = me.handlePanelKey(kc);
            if (handled) Log.i(VoiceIME.TAG, "按键转派=" + kc);
            return handled;
        }
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_MENU:
                return me.isPanelActive();
        }
        return false;
    }


    /**
     * 活动窗口是不是"压在我们前台应用之上的浮层"：
     *   1=是（按键必须让给系统）  -1=不是（就是当前前台应用，面板可以接管）  0=查不到（保持原状态）
     *
     * v4.3 关键修正：极米这台机器的关机菜单不是 android 包的对话框，而是厂商自己的
     * com.xgimi.windowsystem（实测焦点窗口 = Window{... com.xgimi.windowsystem}）。
     * 所以不能只认 android / com.android.systemui，得两条一起看：
     *   a) 包名是系统自己的（android、systemui、com.xgimi.*）
     *   b) 活动窗口包名和"当前前台应用"对不上（就是有别的窗口压在上面）
     */
    int probeActiveWindow() {
        try {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r == null) return 0;
            CharSequence p = r.getPackageName();
            if (p == null) return 0;
            String ps = p.toString();
            if (!ps.equals(lastRootPkg)) {
                Log.i(VoiceIME.TAG, "活动窗口根节点包名=" + ps + " fg=" + fgPkg);
                lastRootPkg = ps;
            }
            if (ps.equals("android") || ps.startsWith("com.android.systemui")
                    || ps.equals(SHUTDOWN_PKG)) return 1;
            return -1;
        } catch (Throwable t) {
            return 0;
        }
    }

    boolean isOurImeDefault() {
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.DEFAULT_INPUT_METHOD);
            return s != null && s.startsWith("com.xgimiZ4xp.voiceime/");
        } catch (Throwable t) {
            return true;   // 查不到就当是自己的，别乱抢
        }
    }

    boolean isEditableFocused() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            AccessibilityNodeInfo n = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (n == null) return false;
            if (n.isEditable()) return true;
            CharSequence cn = n.getClassName();
            String c = cn == null ? "" : cn.toString();
            return c.contains("EditText") || c.contains("TextView") ;
        } catch (Throwable t) {
            return false;
        }
    }

}
