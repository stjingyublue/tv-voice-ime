package com.xgimiZ4xp.voiceime;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 桌面快捷入口：点了就把默认输入法切回极米语音输入法。
 * 用着搜狗键盘、又找不到切换键时，回桌面点这个就行。
 */
public class SwitchActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#101018"));
        root.setPadding(60, 40, 60, 40);

        TextView t = new TextView(this);
        t.setText("切换输入法");
        t.setTextColor(Color.WHITE);
        t.setTextSize(30);
        t.setGravity(Gravity.CENTER);
        root.addView(t);

        // v3.3：一键进语音输入测试页（顺带把模式刷成语音）
        Button toTest = new Button(this);
        toTest.setText("进入语音输入测试");
        toTest.setTextSize(24);
        toTest.setAllCaps(false);
        toTest.requestFocus();
        toTest.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                doTest();
            }
        });
        LinearLayout.LayoutParams p0 = new LinearLayout.LayoutParams(dp(360), dp(80));
        p0.setMargins(0, 40, 0, 20);
        root.addView(toTest, p0);

        Button toVoice = new Button(this);
        toVoice.setText("切回语音输入法");
        toVoice.setTextSize(24);
        toVoice.setAllCaps(false);
        toVoice.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                doSwitch(true);
            }
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(dp(360), dp(80));
        p1.setMargins(0, 0, 0, 20);
        root.addView(toVoice, p1);

        Button toKb = new Button(this);
        toKb.setText("切到搜狗键盘");
        toKb.setTextSize(24);
        toKb.setAllCaps(false);
        toKb.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                doSwitch(false);
            }
        });
        root.addView(toKb, new LinearLayout.LayoutParams(dp(360), dp(80)));

        final TextView tip = new TextView(this);
        tip.setTextColor(Color.parseColor("#8BC34A"));
        tip.setTextSize(18);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p3.setMargins(0, 30, 0, 0);
        root.addView(tip, p3);

        setContentView(root);
    }

    int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** 进测试页：先把模式刷成语音（幂等），再打开带输入框的测试界面 */
    void doTest() {
        new Thread(new Runnable() { public void run() {
            Log.i(VoiceIME.TAG, "快捷进测试页：先刷语音模式");
            VkRoot.run("mode1");
            VkRoot.run("off");
            final String out = VkRoot.run("imevoice");
            Log.i(VoiceIME.TAG, "快捷进测试页 ime=" + out);
            runOnUiThread(new Runnable() { public void run() {
                boolean ok = out != null && out.contains("selected");
                android.widget.Toast.makeText(SwitchActivity.this,
                        ok ? "已进测试页：点输入框，按遥控语音键说话"
                           : "进测试页了，但输入法没切过来，请在设置里选一下",
                        android.widget.Toast.LENGTH_LONG).show();
                try {
                    startActivity(new android.content.Intent(SwitchActivity.this,
                            com.xgimiZ4xp.voiceime.TestActivity.class));
                } catch (Throwable e) {
                    Log.w(VoiceIME.TAG, "打开测试页失败 " + e);
                    android.widget.Toast.makeText(SwitchActivity.this,
                            "打不开测试页：" + e, android.widget.Toast.LENGTH_LONG).show();
                }
                finish();
            }});
        }}).start();
    }

    // true = 语音模式（冻结系统极米语音 + 切到本输入法）；false = 键盘模式（解冻 + 切到搜狗）
    void doSwitch(final boolean toVoice) {
        new Thread(new Runnable() { public void run() {
            final String mode = toVoice ? "1" : "0";
            final String target = toVoice ? "com.xgimiZ4xp.voiceime/.VoiceIME"
                                          : "com.sohu.inputmethod.sogou.tv/.SogouIME";
            Log.i(VoiceIME.TAG, "快捷切换 模式=" + mode);
            String m = VkRoot.run(toVoice ? "mode1" : "mode0");
            String f = VkRoot.run(toVoice ? "off" : "on");
            Log.i(VoiceIME.TAG, "模式写入=" + m + " 系统语音=" + f);
            final String out = VkRoot.run(toVoice ? "imevoice" : "imekey");
            Log.i(VoiceIME.TAG, "快捷切换 " + target + " -> " + out);
            final boolean ok = out != null && out.contains("selected");
            runOnUiThread(new Runnable() { public void run() {
                android.widget.Toast.makeText(SwitchActivity.this,
                        ok ? (toVoice ? "已切到语音输入法，回输入框按语音键说话"
                                      : "已切到搜狗键盘，语音键恢复系统极米语音")
                           : "切换失败，请重试",
                        android.widget.Toast.LENGTH_SHORT).show();
                finish();
            }});
        }}).start();
    }
}
