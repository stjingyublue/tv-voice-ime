package com.xgimiZ4xp.voiceime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * 开机自检：如果上次是我们把系统极米语音冻住了却没来得及恢复（进程被杀等），
 * 开机后把它解冻，避免"语音键失灵"这种残留。
 */
public class BootFix extends BroadcastReceiver {

    static final String TAG = "VKIME";
    static final String PREFS = "vkime_prefs";
    static final String KEY_DIRTY = "sys_voice_disabled_by_us";

    @Override
    public void onReceive(Context c, Intent i) {
        final SharedPreferences sp = c.getSharedPreferences(PREFS, 0);
        final boolean dirty = sp.getBoolean(KEY_DIRTY, false);
        GuardService.ensureStarted(c);
        final int m = VoiceIME.mode(c);
        Log.i(TAG, "boot 自检：mode=" + m + " dirty=" + dirty
                + " action=" + (i == null ? "-" : i.getAction()));
        new Thread(new Runnable() {
            public void run() {
                // 先确保面板按键服务开着（方向键选取空间、数字、回车要用）
                Log.i(TAG, "boot 自检 无障碍: " + VkRoot.run("acc"));
                if (m == 1) {
                    // 语音模式：系统极米语音保持冻结，免得抢麦克风
                    for (int k = 1; k <= 4; k++) {
                        String o = VkRoot.run("off");
                        Log.i(TAG, "boot 自检(语音模式)第" + k + "次: " + o);
                        if (o != null && o.indexOf("disabled") >= 0) {
                            sp.edit().putBoolean(KEY_DIRTY, true).apply();
                            return;
                        }
                        try { Thread.sleep(5000); } catch (Throwable t) { }
                    }
                    Log.e(TAG, "boot 自检(语音模式)失败：adb 桥不通，请手动跑 vksys_off.sh");
                    return;
                }
                for (int k = 1; k <= 4; k++) {
                    String out = VkRoot.run("on");
                    Log.i(TAG, "boot 自检第" + k + "次: " + out);
                    if (out != null && out.contains("enabled")) {
                        sp.edit().putBoolean(KEY_DIRTY, false).apply();
                        return;
                    }
                    try { Thread.sleep(5000); } catch (Throwable t) { }
                }
                Log.e(TAG, "boot 自检失败：adb 桥不通，请手动执行 vksys_on.sh");
            }
        }).start();
    }
}
