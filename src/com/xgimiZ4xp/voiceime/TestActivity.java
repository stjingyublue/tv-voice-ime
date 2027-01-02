package com.xgimiZ4xp.voiceime;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 自带测试页：一个输入框，用来验证语音输入法能否把文字送进来。 */
public class TestActivity extends Activity {

    EditText edit;

    String currentIme() {
        String s = android.provider.Settings.Secure.getString(getContentResolver(),
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
        return s == null ? "未知" : s;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#101018"));
        root.setPadding(60, 40, 60, 20);

        TextView t1 = new TextView(this);
        t1.setText("语音输入测试页");
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(26);
        root.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText("在下面的框里：按遥控器【语音键】说话 → 松手 → 文字应自动出现在框里");
        t2.setTextColor(Color.parseColor("#9E9E9E"));
        t2.setTextSize(16);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.setMargins(0, 12, 0, 24);
        root.addView(t2, lp2);

        edit = new EditText(this);
        edit.setHint("在这里说话……");
        edit.setTextColor(Color.WHITE);
        edit.setHintTextColor(Color.parseColor("#666666"));
        edit.setTextSize(22);
        edit.setBackgroundColor(Color.parseColor("#1E1E28"));
        edit.setPadding(24, 18, 24, 18);
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setSingleLine(false);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 160);
        root.addView(edit, lp3);

        final TextView tip = new TextView(this);
        tip.setTextColor(Color.parseColor("#8BC34A"));
        tip.setTextSize(16);
        tip.setText("当前输入法：" + currentIme());

        Button back = new Button(this);
        back.setText("切回语音输入法");
        back.setTextSize(20);
        back.setAllCaps(false);
        back.requestFocus();
        back.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) {
                tip.setText("正在切换…");
                new Thread(new Runnable() { public void run() {
                    final String out = VkRoot.run("imevoice");
                    runOnUiThread(new Runnable() { public void run() {
                        tip.setText("切回语音输入法：" + out);
                        // 切回来之后把键盘重新弹出来，省得再点一次输入框
                        edit.postDelayed(new Runnable() { public void run() {
                            edit.requestFocus();
                            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                            if (imm != null) imm.showSoftInput(edit, InputMethodManager.SHOW_FORCED);
                        }}, 900);
                    }});
                }}).start();
            }
        });

        Button kb = new Button(this);
        kb.setText("切到搜狗键盘");
        kb.setTextSize(20);
        kb.setAllCaps(false);
        kb.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) {
                tip.setText("正在切换…");
                new Thread(new Runnable() { public void run() {
                    final String out = VkRoot.run("imekey");
                    runOnUiThread(new Runnable() { public void run() {
                        tip.setText("切到搜狗键盘：" + out);
                    }});
                }}).start();
            }
        });

        Button hud = new Button(this);
        hud.setText("试『语音输入中』提示");
        hud.setTextSize(20);
        hud.setAllCaps(false);
        hud.setOnClickListener(new android.view.View.OnClickListener() {
            public void onClick(android.view.View v) {
                if (VoiceIME.inst == null) { tip.setText("输入法还没起来，先点一下输入框"); return; }
                VoiceIME.inst.showVoiceHud(true);
                tip.setText("已弹出蓝色闪烁提示（2.5 秒后自动撤销）");
                new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
                    public void run() {
                        if (VoiceIME.inst != null) VoiceIME.inst.hideVoiceHud();
                    }
                }, 2500);
            }
        });

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lpk = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpk.setMargins(24, 0, 0, 0);
        bar.addView(kb, lpk);
        LinearLayout.LayoutParams lph = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lph.setMargins(24, 0, 0, 0);
        bar.addView(hud, lph);
        LinearLayout.LayoutParams lp4 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp4.setMargins(0, 20, 0, 8);
        root.addView(bar, lp4);
        root.addView(tip);

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        edit.requestFocus();
        edit.postDelayed(new Runnable() {
            public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 400);
    }
}
