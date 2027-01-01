package com.xgimiZ4xp.voiceime;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.WindowManager;

/**
 * 透明过渡页：只做一件事 —— 让当前前台界面重新拿一次焦点，
 * 逼系统把刚设为默认的输入法重新绑定并弹出软键盘。
 * （只 ime set 不重启输入会话的话，旧输入法的会话还挂着，键盘不会自己出来）
 */
public class KickActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        } catch (Throwable t) { }
        Log.i(VoiceIME.TAG, "KickActivity 创建");
        new Handler().postDelayed(new Runnable() {
            public void run() {
                Log.i(VoiceIME.TAG, "KickActivity 结束");
                finish();
            }
        }, 300);
    }
}
