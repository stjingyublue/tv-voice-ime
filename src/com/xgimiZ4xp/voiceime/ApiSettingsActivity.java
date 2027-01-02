package com.xgimiZ4xp.voiceime;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音 API 设置页（档 A：只做"看 + 选 + 测"，不在电视上敲 Key）。
 *
 * v4.13.0：初版，入口在桌面「切换输入法」页最下方。
 * v4.13.2：字号放大、去掉 ScrollView、按钮加三态底；但仍依赖系统焦点导航 ——
 *          真机实测这台机器的 Activity 窗口收不到遥控 DPAD（连 input keyevent 注入都无效），
 *          所以遥控器按上下左右完全没反应。
 * v4.13.3：改成"自己接管按键 + 自绘选中高亮"：
 *          1) 不再依赖 View 焦点，选中位置由 selRow/selCol 记账，按钮用 setSelected 上蓝底；
 *          2) 主通道：设置页在前台时，由无障碍服务 PanelKeyService 把遥控按键直接转给本页
 *             （跟输入法面板完全同一条已验证的通道），顺带避免输入法误判"面板活跃"把键吃掉；
 *          3) 备通道：Activity.dispatchKeyEvent 同样走这套（万一某些固件能把键送到窗口）；
 *          4) 同一键 130ms 内只算一次（遥控 IR 会重复报）。
 * 改 endpoint、Key、model 这些长字符串，在电脑上改 /sdcard/asr.json 再推回来，
 * 然后在这个页面上点【从 asr.json 导入】（不依赖任何软键盘）。
 */
public class ApiSettingsActivity extends Activity {

    static final String TAG = VoiceIME.TAG;

    /** 一行卡片里 4 个按钮：0 测试 / 1 启停 / 2 上移 / 3 下移 */
    static final int BTN_TEST = 0, BTN_TOG = 1, BTN_UP = 2, BTN_DOWN = 3;

    /** 当前正在显示的设置页（供无障碍服务把遥控按键转进来） */
    static volatile ApiSettingsActivity cur = null;

    public static boolean isShowing() {
        return cur != null;
    }

    /** 无障碍服务/系统按键入口：返回 true 表示本页已消费这个键 */
    public static boolean remoteKey(int kc) {
        ApiSettingsActivity a = cur;
        return a != null && a.deliver(kc);
    }

    LinearLayout listBox;
    TextView tvTitle, tvHead, tvTip;
    Button btnPunct, btnImport, btnTpl, btnEditJson;

    final List<Button[]> rowBtns = new ArrayList<Button[]>();
    Button[] barBtns = new Button[3];          // 第二行：导入 / 模板 / 标点

    final List<AsrProvider.P> list = new ArrayList<AsrProvider.P>();
    final Map<String, String> lastTest = new HashMap<String, String>();

    /** 选中位置：selRow 0..n-1 是卡片行，n 是底部三键那一行 */
    int selRow = 0, selCol = 0;
    int lastKc = -1;
    long lastKcAt = 0;
    int idSeed = 0;

    final Handler hand = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // v4.13.8：进设置页就把 /sdcard/voiceime 备好（建目录 + 提权 0777 + 把根目录旧文件迁进来）
        try { AsrProvider.dir(this); } catch (Throwable t) { Log.w(TAG, "初始化配置目录失败 " + t); }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#101018"));
        root.setPadding(d(28), d(14), d(28), d(10));

        tvTitle = new TextView(this);
        tvTitle.setText("语音 API 设置");
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(26);
        tvTitle.setGravity(Gravity.CENTER);
        tvTitle.setPadding(0, d(2), 0, d(4));
        root.addView(tvTitle, lp(-1, -2));

        tvHead = new TextView(this);
        tvHead.setTextColor(Color.parseColor("#9E9E9E"));
        tvHead.setTextSize(17);
        tvHead.setMaxLines(2);
        tvHead.setPadding(0, d(4), 0, d(8));
        root.addView(tvHead, lp(-1, -2));

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, lp(-1, -2));

        // v4.13.5（6甲）：底栏改成两行 —— 第一行通栏「查看编辑 asr.json」
        btnEditJson = mkBtn("查看编辑 asr.json");
        btnEditJson.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    startActivity(new android.content.Intent(ApiSettingsActivity.this,
                            AsrJsonEditorActivity.class));
                } catch (Throwable e) {
                    Log.w(TAG, "打开 asr.json 编辑页失败 " + e);
                }
            }
        });
        LinearLayout bar0 = new LinearLayout(this);
        bar0.setOrientation(LinearLayout.HORIZONTAL);
        bar0.addView(btnEditJson, new LinearLayout.LayoutParams(-1, d(66)));
        root.addView(bar0, lp(-1, -2));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, d(8), 0, 0);

        btnImport = mkBtn("从 asr.json 导入");
        btnImport.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doImport(); }
        });
        bar.addView(btnImport, new LinearLayout.LayoutParams(0, d(66), 1f));

        btnTpl = mkBtn("生成模板");
        btnTpl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doTemplate(); }
        });
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, d(66), 0.8f);
        p2.leftMargin = d(8); p2.rightMargin = d(8);
        bar.addView(btnTpl, p2);

        btnPunct = mkBtn("标点：剥除");
        btnPunct.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { togglePunct(); }
        });
        bar.addView(btnPunct, new LinearLayout.LayoutParams(0, d(66), 1f));

        root.addView(bar, lp(-1, -2));
        barBtns[0] = btnImport;
        barBtns[1] = btnTpl;
        barBtns[2] = btnPunct;

        tvTip = new TextView(this);
        tvTip.setTextColor(Color.parseColor("#9E9E9E"));
        tvTip.setTextSize(17);
        tvTip.setLineSpacing(d(2), 1f);
        tvTip.setPadding(0, d(10), 0, 0);
        root.addView(tvTip, lp(-1, -2));

        setContentView(root);
        reload(0, BTN_TEST);
        Log.i(TAG, "设置页创建完成");
    }

    @Override
    protected void onResume() {
        super.onResume();
        cur = this;
        applySel();
        Log.i(TAG, "设置页可见，遥控按键交给本页");
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (cur == this) cur = null;
        Log.i(TAG, "设置页离开，遥控按键还原");
    }

    // ---------------- 列表 ----------------

    void reload(int row, int col) {
        list.clear();
        list.addAll(AsrProvider.profiles(this));
        listBox.removeAllViews();
        rowBtns.clear();

        StringBuilder head = new StringBuilder("生效顺序：");
        boolean first = true;
        for (int i = 0; i < list.size(); i++) {
            AsrProvider.P p = list.get(i);
            if (!p.enabled) continue;
            if (!first) head.append(" → ");
            head.append(p.name);
            first = false;
        }
        if (first) head.append("（没有启用的）");
        head.append("　|　配置 ").append(AsrProvider.mainCfgPath(this));
        tvHead.setText(head.toString());

        btnPunct.setText(AsrProvider.punctKeep(this) ? "标点：保留" : "标点：剥除");

        tvTip.setText("改 Key/endpoint：点【查看编辑 asr.json】改，或电脑推 "
                + AsrProvider.mainCfgPath(this) + " 再点【导入】");

        for (int i = 0; i < list.size(); i++) addRow(i);
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("配置里没有接口，点【生成模板】或推一个 asr.json 进来");
            empty.setTextColor(Color.parseColor("#9E9E9E"));
            empty.setTextSize(19);
            empty.setPadding(0, d(20), 0, 0);
            listBox.addView(empty);
        }

        selRow = Math.max(0, Math.min(row, rowBtns.size() + 1));
        selCol = Math.max(0, Math.min(col, rowLen(selRow) - 1));
        applySel();
    }

    void addRow(final int i) {
        final AsrProvider.P p = list.get(i);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackgroundColor(i % 2 == 0 ? Color.parseColor("#1C1C28") : Color.parseColor("#15151F"));
        card.setPadding(d(14), d(8), d(12), d(8));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);

        TextView t1 = new TextView(this);
        t1.setTextSize(22);
        t1.setTextColor(p.enabled ? Color.WHITE : Color.parseColor("#9E9E9E"));
        t1.setMaxLines(1);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        t1.setText((i + 1) + ". " + AsrProvider.titleLine(p) + (p.enabled ? "" : "　[已停用]"));
        info.addView(t1, lp(-1, -2));

        TextView t2 = new TextView(this);
        t2.setTextSize(17);
        t2.setTextColor(Color.parseColor("#B0B0B0"));
        t2.setMaxLines(1);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        String ep = p.endpoint == null ? "" : p.endpoint;
        if (ep.length() > 44) ep = ep.substring(0, 44) + "…";
        t2.setText(ep);
        LinearLayout.LayoutParams t2lp = lp(-1, -2);
        t2lp.topMargin = d(2);
        info.addView(t2, t2lp);

        TextView t25 = new TextView(this);
        t25.setTextSize(17);
        t25.setTextColor(Color.parseColor("#9E9E9E"));
        t25.setMaxLines(1);
        t25.setEllipsize(TextUtils.TruncateAt.END);
        String keyTxt = "baidu".equals(p.type)
                ? ("AK " + AsrProvider.maskKey(p.key) + " / SK " + AsrProvider.maskKey(p.secret))
                : ("Key " + AsrProvider.maskKey(p.key));
        String model = (p.model != null && p.model.length() > 0) ? ("　model " + p.model) : "";
        t25.setText(keyTxt + model + "　" + p.format);
        info.addView(t25, lp(-1, -2));

        final TextView t3 = new TextView(this);
        t3.setTextSize(17);
        t3.setTextColor(Color.parseColor("#FFD54F"));
        t3.setMaxLines(1);
        t3.setEllipsize(TextUtils.TruncateAt.END);
        String last = lastTest.get(p.name);
        t3.setText("上次：" + (last == null ? "未测" : last));
        LinearLayout.LayoutParams t3lp = lp(-1, -2);
        t3lp.topMargin = d(2);
        info.addView(t3, t3lp);

        card.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        Button bTest = mkBtn("测试");
        bTest.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { doTest(p, t3); }
        });
        card.addView(bTest, btnLp(126, 66, 8));

        Button bTog = mkBtn(p.enabled ? "停用" : "启用");
        bTog.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggle(p, i); }
        });
        card.addView(bTog, btnLp(106, 66, 8));

        Button bUp = mkBtn("↑");
        bUp.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { move(i, -1); }
        });
        card.addView(bUp, btnLp(70, 66, 6));

        Button bDown = mkBtn("↓");
        bDown.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { move(i, 1); }
        });
        card.addView(bDown, btnLp(70, 66, 0));

        rowBtns.add(new Button[]{bTest, bTog, bUp, bDown});

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.bottomMargin = d(8);
        listBox.addView(card, cp);
    }

    // ---------------- 选中位置（不用系统焦点，自己记账） ----------------

    /** 一行有几列：卡片行 4，底栏第一行（查看编辑 asr.json）1，底栏第二行 3 */
    int rowLen(int row) {
        int n = rowBtns.size();
        if (row < n) return 4;
        if (row == n) return 1;
        return 3;
    }

    Button selButton() {
        int n = rowBtns.size();
        if (selRow < n && n > 0) return rowBtns.get(selRow)[Math.min(selCol, 3)];
        if (selRow == n) return btnEditJson;
        return barBtns[Math.min(selCol, 2)];
    }

    void applySel() {
        for (int i = 0; i < rowBtns.size(); i++) {
            Button[] row = rowBtns.get(i);
            for (int c = 0; c < row.length; c++) row[c].setSelected(false);
        }
        if (btnEditJson != null) btnEditJson.setSelected(false);
        for (int i = 0; i < 3; i++) if (barBtns[i] != null) barBtns[i].setSelected(false);
        Button t = selButton();
        if (t != null) t.setSelected(true);
    }

    void moveSel(int dRow, int dCol) {
        int n = rowBtns.size();
        int rowMax = n + 1;                       // 卡片行 + 底栏两行
        if (dCol != 0) {
            int nc = selCol + dCol;
            if (nc >= 0 && nc < rowLen(selRow)) selCol = nc;
        }
        if (dRow != 0) {
            int nr = selRow + dRow;
            if (nr < 0) nr = 0;
            if (nr > rowMax) nr = rowMax;
            selRow = nr;
            selCol = Math.min(selCol, rowLen(nr) - 1);
        }
        applySel();
    }

    // ---------------- 按键 ----------------

    static boolean isNavKey(int kc) {
        return kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                || kc == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    boolean deliver(final int kc) {
        if (!isNavKey(kc) && kc != KeyEvent.KEYCODE_BACK) return false;
        if (Looper.myLooper() == Looper.getMainLooper()) handleNav(kc);
        else hand.post(new Runnable() { public void run() { handleNav(kc); } });
        return true;
    }

    void handleNav(int kc) {
        long now = SystemClock.uptimeMillis();
        if (kc == lastKc && now - lastKcAt < 130) return;   // 遥控 IR 会重复报同一个键
        lastKc = kc;
        lastKcAt = now;
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP:    moveSel(-1, 0); break;
            case KeyEvent.KEYCODE_DPAD_DOWN:  moveSel(1, 0);  break;
            case KeyEvent.KEYCODE_DPAD_LEFT:  moveSel(0, -1); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: moveSel(0, 1);  break;
            case KeyEvent.KEYCODE_BACK: {
                // v4.13.4：返回键由本页自己退出，避免落到输入法手里只收键盘
                Log.i(TAG, "设置页返回，关闭本页");
                finish();
                break;
            }
            default: {
                Button t = selButton();
                if (t != null) {
                    Log.i(TAG, "设置页确认键 -> " + t.getText());
                    t.performClick();
                }
                break;
            }
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) handleNav(kc);
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && isNavKey(kc)) {
            handleNav(kc);
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP && isNavKey(kc)) return true;
        return super.dispatchKeyEvent(e);
    }

    // ---------------- 动作 ----------------

    void doTest(final AsrProvider.P p, final TextView res) {
        res.setTextColor(Color.parseColor("#64B5F6"));
        res.setText("上次：测试中…（发 1 秒静音只看链路）");
        new Thread(new Runnable() { public void run() {
            AsrProvider.R r;
            try {
                r = AsrProvider.test(ApiSettingsActivity.this, p);
            } catch (Throwable t) {
                Log.w(TAG, "测试异常 " + t);
                r = new AsrProvider.R();
                r.msg = "异常：" + t;
            }
            final AsrProvider.R fr = r;
            final String show = fr.ok ? ("通" + (fr.code > 0 ? "（HTTP " + fr.code + "）" : ""))
                                      : ("不通：" + (fr.msg == null ? "未知" : fr.msg));
            runOnUiThread(new Runnable() { public void run() {
                lastTest.put(p.name, show);
                res.setTextColor(fr.ok ? Color.parseColor("#69F0AE") : Color.parseColor("#FF7043"));
                res.setText("上次：" + show);
                Toast.makeText(ApiSettingsActivity.this, p.name + "：" + show,
                        Toast.LENGTH_LONG).show();
            }});
        }}).start();
    }

    void toggle(AsrProvider.P p, int i) {
        p.enabled = !p.enabled;
        AsrProvider.saveProfiles(this, list);
        Log.i(TAG, "切换 " + p.name + " enabled=" + p.enabled);
        reload(i, BTN_TOG);
    }

    void move(int i, int dir) {
        int j = i + dir;
        if (j < 0 || j >= list.size()) return;
        AsrProvider.P a = list.get(i), b2 = list.get(j);
        list.set(i, b2);
        list.set(j, a);
        AsrProvider.saveProfiles(this, list);
        reload(j, dir < 0 ? BTN_UP : BTN_DOWN);
    }

    void doImport() {
        String s = AsrProvider.importFile(this);
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        reload(0, BTN_TEST);
    }

    void doTemplate() {
        String s = AsrProvider.writeTemplate(this);
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    void togglePunct() {
        boolean now = !AsrProvider.punctKeep(this);
        AsrProvider.setPunctKeep(this, now);
        AsrProvider.saveProfiles(this, list);
        btnPunct.setText(now ? "标点：保留" : "标点：剥除");
        Toast.makeText(this, now ? "识别结果保留标点" : "识别结果剥掉标点（老手感）",
                Toast.LENGTH_SHORT).show();
    }

    // ---------------- 小工具 ----------------

    /** 三态 + 选中态：常态深灰 / 选中·按下蓝底加亮边 */
    Button mkBtn(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(19);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(d(4), 0, d(4), 0);
        b.setFocusable(false);          // 不用系统焦点，选中由 selRow/selCol 记账
        b.setBackgroundDrawable(btnBg());
        b.setId(9000 + idSeed++);
        return b;
    }

    StateListDrawable btnBg() {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed}, round("#0D47A1", true));
        sd.addState(new int[]{android.R.attr.state_selected}, round("#1565C0", true));
        sd.addState(new int[]{android.R.attr.state_focused}, round("#1565C0", true));
        sd.addState(new int[]{}, round("#263238", false));
        return sd;
    }

    GradientDrawable round(String color, boolean glow) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(Color.parseColor(color));
        g.setCornerRadius(d(6));
        if (glow) g.setStroke(d(3), Color.parseColor("#64B5F6"));
        else g.setStroke(d(1), Color.parseColor("#455A64"));
        return g;
    }

    LinearLayout.LayoutParams btnLp(int w, int h, int leftMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(d(w), d(h));
        p.leftMargin = d(leftMargin);
        return p;
    }

    LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    int d(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
