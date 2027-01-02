package com.xgimiZ4xp.voiceime;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;
import android.widget.ImageView;
import android.content.res.ColorStateList;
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

        // v4.13.6：左上角一行「应用图标 + 应用名称」
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        try {
            android.graphics.drawable.Drawable ic =
                    getPackageManager().getApplicationIcon(getPackageName());
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(ic);
            LinearLayout.LayoutParams lpi = new LinearLayout.LayoutParams(dp(40), dp(40));
            topRow.addView(iv, lpi);
        } catch (Throwable e) {
            Log.w(VoiceIME.TAG, "取应用图标失败 " + e);
        }
        TextView appName = new TextView(this);
        appName.setText("极米Z4X语音输入法");
        appName.setTextColor(Color.parseColor("#B0BEC5"));
        appName.setTextSize(18);
        LinearLayout.LayoutParams lpn = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpn.setMargins(dp(12), 0, 0, 0);
        topRow.addView(appName, lpn);
        LinearLayout.LayoutParams lpt = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(topRow, lpt);

        // v4.13.6：大标题改名
        TextView t = new TextView(this);
        t.setText("输入法切换和设置");
        t.setTextColor(Color.WHITE);
        t.setTextSize(30);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lpT = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpT.setMargins(0, dp(6), 0, 0);
        root.addView(t, lpT);

        // v3.3：一键进语音输入测试页（顺带把模式刷成语音）
        Button toTest = new Button(this);
        toTest.setText("进入语音输入测试");
        toTest.setTextSize(24);
        toTest.setAllCaps(false);
        toTest.setBackgroundDrawable(btnBg());
        toTest.setTextColor(stateColor());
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
        toVoice.setBackgroundDrawable(btnBg());
        toVoice.setTextColor(stateColor());
        toVoice.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                doSwitch(true);
            }
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(dp(360), dp(80));
        p1.setMargins(0, 0, 0, 20);
        root.addView(toVoice, p1);

        Button toKb = new Button(this);
        toKb.setText("切到系统输入法");
        toKb.setTextSize(24);
        toKb.setAllCaps(false);
        toKb.setBackgroundDrawable(btnBg());
        toKb.setTextColor(stateColor());
        toKb.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                doSwitch(false);
            }
        });
        root.addView(toKb, new LinearLayout.LayoutParams(dp(360), dp(80)));

        // v4.13.0：语音 API 设置入口（放最下方，和上面三键同款）
        Button toApi = new Button(this);
        toApi.setText("设置语音 API ");
        toApi.setTextSize(24);
        toApi.setAllCaps(false);
        toApi.setBackgroundDrawable(btnBg());
        toApi.setTextColor(stateColor());
        toApi.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    // v4.13.4：加 REORDER_TO_FRONT，已有设置页实例就提到前台，别叠出第二个
                    android.content.Intent it = new android.content.Intent(SwitchActivity.this,
                            com.xgimiZ4xp.voiceime.ApiSettingsActivity.class);
                    it.addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    startActivity(it);
                } catch (Throwable e) {
                    Log.w(VoiceIME.TAG, "打开 API 设置页失败 " + e);
                    android.widget.Toast.makeText(SwitchActivity.this,
                            "打不开设置页：" + e, android.widget.Toast.LENGTH_LONG).show();
                }
            }
        });
        LinearLayout.LayoutParams pApi = new LinearLayout.LayoutParams(dp(360), dp(80));
        pApi.setMargins(0, dp(20), 0, 0);
        root.addView(toApi, pApi);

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

    /** v4.13.6：4 个按钮圆角白底，只有焦点/按下时才蓝底亮边 */
    StateListDrawable btnBg() {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed}, round("#1565C0", true));
        sd.addState(new int[]{android.R.attr.state_focused}, round("#1565C0", true));
        sd.addState(new int[]{}, round("#FFFFFF", false));
        return sd;
    }

    /** v4.13.6：白底配深灰字，焦点/按下蓝底配白字 */
    ColorStateList stateColor() {
        return new ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_pressed},
                        new int[]{android.R.attr.state_focused},
                        new int[]{}},
                new int[]{
                        Color.WHITE,
                        Color.WHITE,
                        Color.parseColor("#37474F")});
    }

    GradientDrawable round(String color, boolean glow) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(Color.parseColor(color));
        g.setCornerRadius(dp(12));
        if (glow) g.setStroke(dp(3), Color.parseColor("#64B5F6"));
        else g.setStroke(dp(1), Color.parseColor("#90A4AE"));
        return g;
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
                                      : "已切到系统输入法，语音键恢复系统极米语音")
                           : "切换失败，请重试",
                        android.widget.Toast.LENGTH_SHORT).show();
                finish();
            }});
        }}).start();
    }
}
