package com.xgimiZ4xp.voiceime;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/**
 * 常驻守卫服务（START_STICKY）：
 * 系统自带的极米语音（duertts）在启动/被唤醒时会把「已启用的无障碍服务」列表
 * 改写成只剩它自己，导致我们的"面板按键服务"被摘掉 —— 键盘下按语音键就没反应了。
 * 这里每 15 秒检查一次，发现被摘掉就重新加回去。
 */
public class GuardService extends Service {

    static volatile boolean running = false;
    static Context appCtx;

    public static void ensureStarted(Context c) {
        appCtx = c.getApplicationContext();
        if (running) return;
        try {
            c.getApplicationContext().startService(new Intent(c, GuardService.class));
            Log.i(VoiceIME.TAG, "守卫服务已请求启动");
        } catch (Throwable t) {
            Log.i(VoiceIME.TAG, "守卫服务启动失败 " + t);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!running) {
            running = true;
            Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "vk-guard");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        }
        return START_STICKY;
    }

    static void loop() {
        while (true) {
            try { Thread.sleep(15000); } catch (Throwable t) { }
            checkA11y();
        }
    }

    static void checkA11y() {
        try {
            String s = VkRoot.run("accget");
            if (s == null) return;
            if (s.indexOf("PanelKeyService") < 0) {
                Log.i(VoiceIME.TAG, "无障碍被系统摘掉了，正在重新加回: " + s.trim());
                String out = VkRoot.run("acc");
                Log.i(VoiceIME.TAG, "守卫重加结果=" + out);
            }
        } catch (Throwable t) {
            Log.i(VoiceIME.TAG, "守卫循环异常 " + t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
