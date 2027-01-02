package com.xgimiZ4xp.voiceime;

import android.util.Log;

/**
 * 执行特权动作（pm disable/enable、settings put、ime set、无障碍自愈）。
 *
 * v2.18 起改用系统自带的 gmsu（/system/xbin/gmsu）代替 su：
 *   之前每次 adb 桥 -> su -c 都会让 KingUser 在屏幕上弹一条
 *   "已允许 控制台程序 获取权限"，说话时很碍事。
 *   gmsu 是 KingUser 自带的无提示提权入口（和 su 共享授权名单），
 *   对 shell 身份（adbd）调用不弹提示。
 *   注意 gmsu 的参数是全部分开传的，不能用引号把整条命令括起来，
 *   否则会 "exec failed ... No such file or directory"；
 *   所以复杂动作一律走 /data/local/tmp 下的 .sh。
 *
 * 若 gmsu 不存在或失败，回退 su（会弹提示，但功能保住）。
 */
public class VkRoot {

    static final String GMSU = "/system/xbin/gmsu";

    /** 执行动作，返回输出（失败返回 null） */
    public static String run(String action) {
        String cmd = toCommand(action);
        if (cmd == null) return null;
        String out = AdbBridge.run(GMSU + " -c " + cmd);
        if (ok(out)) return out;
        Log.i(VoiceIME.TAG, "gmsu 失败(" + action + ")=" + out + " 退回 su");
        String out2 = AdbBridge.run("su -c " + toSuCommand(action));
        if (ok(out2)) return out2;
        return out2;
    }

    static boolean ok(String s) {
        if (s == null) return false;
        if (s.indexOf("exec failed") >= 0) return false;
        if (s.indexOf("not found") >= 0) return false;
        if (s.indexOf("Permission denied") >= 0) return false;
        return true;
    }

    /** gmsu 形式：每条命令的参数都独立（脚本一律走 .sh） */
    static String toCommand(String action) {
        if ("off".equals(action)) return "/system/bin/sh /data/local/tmp/vksys_off.sh";
        if ("on".equals(action)) return "/system/bin/sh /data/local/tmp/vksys_on.sh";
        if ("acc".equals(action)) return "/system/bin/sh /data/local/tmp/vkacc.sh";
        if ("accget".equals(action)) return "/system/bin/settings get secure enabled_accessibility_services";
        if ("imevoice".equals(action)) return "/system/bin/ime set com.xgimiZ4xp.voiceime/.VoiceIME";
        if ("imekey".equals(action)) return "/system/bin/ime set com.sohu.inputmethod.sogou.tv/.SogouIME";
        if ("mode0".equals(action)) return "/system/bin/settings put secure vkime_mode 0";
        if ("mode1".equals(action)) return "/system/bin/settings put secure vkime_mode 1";
        if ("stat".equals(action)) return "/system/bin/settings get secure vkime_mode";
        // v4.13.8：让 /sdcard/voiceime 变 0777，电脑 adb push 才推得进去
        if ("chmoddir".equals(action)) return "/system/bin/busybox chmod 777 /sdcard/voiceime";
        return null;
    }

    static String toSuCommand(String action) {
        if ("off".equals(action)) return "/data/local/tmp/vksys_off.sh";
        if ("on".equals(action)) return "/data/local/tmp/vksys_on.sh";
        if ("acc".equals(action)) return "/data/local/tmp/vkacc.sh";
        if ("accget".equals(action)) return "settings get secure enabled_accessibility_services";
        if ("imevoice".equals(action)) return "ime set com.xgimiZ4xp.voiceime/.VoiceIME";
        if ("imekey".equals(action)) return "ime set com.sohu.inputmethod.sogou.tv/.SogouIME";
        if ("mode0".equals(action)) return "settings put secure vkime_mode 0";
        if ("mode1".equals(action)) return "settings put secure vkime_mode 1";
        if ("stat".equals(action)) return "settings get secure vkime_mode";
        if ("chmoddir".equals(action)) return "busybox chmod 777 /sdcard/voiceime";
        return null;
    }
}
