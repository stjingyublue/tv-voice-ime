package com.xgimiZ4xp.voiceime;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * v4.13.5 新增：asr.json 查看 / 编辑页（档 4丙 = 只读全文 + 字段表单；5乙 = 每次保存前备份上一版）。
 *
 * 交互全部走遥控器：不依赖系统 View 焦点，选中位置自己记账、自己画蓝框；
 * 主通道是无障碍服务 PanelKeyService 把遥控键转进来（和设置页同一条通道），
 * dispatchKeyEvent 作备通道。输入字符串时（编辑条出现）主动让出按键，
 * 交给系统 EditText 和本输入法面板 —— 这样【菜单】胶囊的复制/粘贴能用。
 */
public class AsrJsonEditorActivity extends Activity {

    static final String TAG = VoiceIME.TAG;

    static final int M_LIST = 0, M_FIELDS = 1, M_FULL = 2, M_EDIT = 3;

    /** 当前页（供无障碍服务转派遥控键） */
    static volatile AsrJsonEditorActivity cur = null;

    public static boolean isShowing() {
        return cur != null;
    }

    /** 编辑条 / 输入法面板在场时，按键要放行给系统和输入法（胶囊复制粘贴靠这个） */
    public static boolean passThrough() {
        AsrJsonEditorActivity a = cur;
        if (a == null) return false;
        if (a.mode == M_EDIT) return true;          // 输入条在场：键全给 EditText 和输入法面板
        VoiceIME me = VoiceIME.inst;
        return me != null && me.isPanelActive();
    }

    public static boolean remoteKey(int kc) {
        AsrJsonEditorActivity a = cur;
        if (a == null) return false;
        if (passThrough()) return false;
        return a.deliver(kc);
    }

    // ---------------- 状态 ----------------

    int mode = M_LIST;
    int sel = 0;                 // 列表模式：0..n-1 是 provider 行，n 是"查看全文"，n+1 是底栏三个里的位置
    int pi = 0;                  // 字段模式：正在编辑第几个 provider
    int fsel = 0;                // 字段模式：选中第几个字段
    int bsel = 0;                // 底栏选中位置
    int page = 0;                // 全文分页
    int editField = -1;          // 编辑条正在改哪个字段
    int lastKc = -1;
    long lastKcAt = 0;

    JSONObject root = new JSONObject();
    JSONArray arr = new JSONArray();

    LinearLayout rootBox;
    TextView tvTitle, tvHint;
    LinearLayout bodyBox, bar1Box, bar2Box;
    final List<Button2> allBtns = new ArrayList<Button2>();
    final List<Button2> barBtns = new ArrayList<Button2>();
    EditText editBox;

    final Handler hand = new Handler(Looper.getMainLooper());

    /** 带"行号"的按钮包装：row/col 用于选中记账 */
    static class Button2 {
        TextView tv;
        int row, col;
        boolean isBar;
    }

    static final String[] FIELD_KEYS = {
            "name", "type", "endpoint", "model", "key", "secret", "format", "lang", "enabled"
    };
    static final String[] FIELD_TITLES = {
            "名称", "类型", "接口地址", "模型", "Key", "Secret", "音频格式", "语言", "启用"
    };

    // ---------------- 生命周期 ----------------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { AsrProvider.dir(this); } catch (Throwable t) { Log.w("vkime", "初始化配置目录失败 " + t); }
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);

        rootBox = new LinearLayout(this);
        rootBox.setOrientation(LinearLayout.VERTICAL);
        rootBox.setBackgroundColor(Color.parseColor("#101018"));
        rootBox.setPadding(d(24), d(12), d(24), d(10));

        tvTitle = new TextView(this);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(26);
        tvTitle.setGravity(Gravity.CENTER);
        rootBox.addView(tvTitle, lp(-1, -2));

        tvHint = new TextView(this);
        tvHint.setTextColor(Color.parseColor("#9E9E9E"));
        tvHint.setTextSize(17);
        tvHint.setPadding(0, d(4), 0, d(6));
        rootBox.addView(tvHint, lp(-1, -2));

        bodyBox = new LinearLayout(this);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        rootBox.addView(bodyBox, lp(-1, -2));

        bar1Box = new LinearLayout(this);
        bar1Box.setOrientation(LinearLayout.HORIZONTAL);
        rootBox.addView(bar1Box, lp(-1, -2));

        bar2Box = new LinearLayout(this);
        bar2Box.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams b2lp = lp(-1, -2);
        b2lp.topMargin = d(8);
        rootBox.addView(bar2Box, b2lp);

        setContentView(rootBox);
        loadFromCfg();
        build();
        Log.i(TAG, "asr 编辑页创建完成");
    }

    @Override
    protected void onResume() {
        super.onResume();
        cur = this;
        applySel();
        Log.i(TAG, "asr 编辑页可见，遥控按键交给本页");
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (cur == this) cur = null;
        Log.i(TAG, "asr 编辑页离开，遥控按键还原");
    }

    void loadFromCfg() {
        try {
            root = new JSONObject(AsrProvider.cfgJson(this));
            arr = root.optJSONArray("providers");
            if (arr == null) { arr = new JSONArray(); root.put("providers", arr); }
        } catch (Throwable t) {
            Log.w(TAG, "读配置失败 " + t);
            root = new JSONObject();
            arr = new JSONArray();
            try { root.put("providers", arr); } catch (Throwable ignored) { }
        }
    }

    // ---------------- 界面构建 ----------------

    void build() {
        allBtns.clear();
        barBtns.clear();
        bodyBox.removeAllViews();
        bar1Box.removeAllViews();
        bar2Box.removeAllViews();
        editBox = null;

        if (mode == M_FIELDS || mode == M_EDIT) {
            buildFields();
        } else if (mode == M_FULL) {
            buildFull();
        } else {
            buildList();
        }
        applySel();
    }

    void buildList() {
        tvTitle.setText("asr.json 查看 / 编辑");
        tvHint.setText("选中接口按【确认】改字段；改完点【保存并生效】。保存前自动把上一版存成 asr.json.bak");

        int n = arr.length();
        for (int i = 0; i < n; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            bodyBox.addView(providerRow(i, o), rowLp());
        }
        if (n == 0) {
            TextView e = new TextView(this);
            e.setText("配置里没有接口，点上一页的【生成模板】先造一份");
            e.setTextColor(Color.parseColor("#9E9E9E"));
            e.setTextSize(19);
            bodyBox.addView(e, lp(-1, -2));
        }

        Button2 bFull = mkBtn("查看完整 JSON", true, 0, 0);
        bar1Box.addView(bFull.tv, new LinearLayout.LayoutParams(0, d(66), 1f));
        barBtns.add(bFull);
        bFull.tv.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { mode = M_FULL; page = 0; build(); }
        });

        String[][] defs = {{"保存并生效", "save"}, {"恢复原来的", "restore"}, {"返回", "back"}};
        for (int i = 0; i < defs.length; i++) {
            final String act = defs[i][1];
            Button2 b = mkBtn(defs[i][0], true, 0, i);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, d(66), 1f);
            if (i > 0) p.leftMargin = d(8);
            bar2Box.addView(b.tv, p);
            barBtns.add(b);
            b.tv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { doBar(act); }
            });
        }
    }

    View providerRow(final int i, JSONObject o) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundDrawable(rowBg(i, false));
        card.setPadding(d(14), d(8), d(14), d(8));

        AsrProvider.P p = toP(o, i);

        TextView t1 = new TextView(this);
        t1.setTextColor(p.enabled ? Color.WHITE : Color.parseColor("#9E9E9E"));
        t1.setTextSize(22);
        t1.setMaxLines(1);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        t1.setText((i + 1) + ". " + AsrProvider.titleLine(p) + (p.enabled ? "" : "　[已停用]"));
        card.addView(t1, lp(-1, -2));

        TextView t2 = new TextView(this);
        t2.setTextColor(Color.parseColor("#B0B0B0"));
        t2.setTextSize(17);
        t2.setMaxLines(1);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        String ep = p.endpoint == null ? "" : p.endpoint;
        if (ep.length() > 52) ep = ep.substring(0, 52) + "…";
        t2.setText(ep);
        card.addView(t2, lp(-1, -2));
        return card;
    }

    void buildFields() {
        JSONObject o = arr.optJSONObject(pi);
        AsrProvider.P p = toP(o, pi);
        tvTitle.setText("改字段：" + (pi + 1) + ". " + AsrProvider.titleLine(p));

        if (mode == M_EDIT) {
            buildEditBar(o);
            return;
        }

        tvHint.setText("方向键选字段，按【确认】改值；【返回】回到接口列表");
        for (int i = 0; i < FIELD_KEYS.length; i++) {
            String key = FIELD_KEYS[i];
            String val = fieldText(o, key);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundDrawable(rowBg(i, false));
            row.setPadding(d(14), d(7), d(14), d(7));

            TextView k = new TextView(this);
            k.setTextSize(19);
            k.setTextColor(Color.parseColor("#64B5F6"));
            k.setWidth(d(150));
            k.setText(FIELD_TITLES[i]);
            row.addView(k, lp(d(150), -2));

            TextView v = new TextView(this);
            v.setTextSize(19);
            v.setTextColor(Color.WHITE);
            v.setMaxLines(1);
            v.setEllipsize(TextUtils.TruncateAt.END);
            v.setText(val);
            row.addView(v, new LinearLayout.LayoutParams(0, -2, 1f));

            bodyBox.addView(row, rowLp());
        }

        Button2 back = mkBtn("返回接口列表", true, 0, 0);
        bar1Box.addView(back.tv, new LinearLayout.LayoutParams(0, d(66), 1f));
        barBtns.add(back);
        back.tv.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { mode = M_LIST; bsel = 0; build(); }
        });
    }

    void buildEditBar(final JSONObject o) {
        tvHint.setText("输完按【返回】键保存这个字段（第一次返回先收输入法面板）；也能用【菜单】胶囊复制 / 粘贴");

        editBox = new EditText(this);
        editBox.setTextSize(22);
        editBox.setTextColor(Color.WHITE);
        editBox.setSingleLine(true);
        editBox.setBackgroundDrawable(boxBg("#1C1C28", "#64B5F6"));
        editBox.setPadding(d(12), d(8), d(12), d(8));
        editBox.setImeOptions(EditorInfo.IME_ACTION_DONE);
        String cur0 = rawValue(o, FIELD_KEYS[editField]);
        editBox.setText(cur0);
        try { editBox.setSelection(editBox.getText().length()); } catch (Throwable t) { }
        editBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent e) {
                commitEdit(o, editBox.getText().toString());
                return true;
            }
        });
        editBox.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int code, KeyEvent e) {
                if (e.getAction() == KeyEvent.ACTION_DOWN
                        && (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    commitEdit(o, editBox.getText().toString());
                    return true;
                }
                return false;
            }
        });
        bodyBox.addView(editBox, lp(-1, d(64)));

        String[] defs = {"确定", "取消"};
        for (int i = 0; i < defs.length; i++) {
            final boolean ok = (i == 0);
            Button2 b = mkBtn(defs[i], true, 0, i);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, d(66), 1f);
            if (i > 0) p.leftMargin = d(8);
            bar2Box.addView(b.tv, p);
            barBtns.add(b);
            b.tv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (ok) commitEdit(o, editBox == null ? "" : editBox.getText().toString());
                    else { mode = M_FIELDS; build(); }
                }
            });
        }
        editBox.requestFocus();
        try { getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE); } catch (Throwable t) { }
    }

    /** 编辑条在场时按键都放行，返回键走到这里就是"提交这个字段" */
    @Override
    public void onBackPressed() {
        if (mode == M_EDIT) {
            JSONObject o = arr.optJSONObject(pi);
            commitEdit(o, editBox == null ? "" : editBox.getText().toString());
            return;
        }
        if (mode == M_FULL) { mode = M_LIST; build(); return; }
        if (mode == M_FIELDS) { mode = M_LIST; bsel = 0; build(); return; }
        finish();
    }

    void buildFull() {
        tvTitle.setText("asr.json 全文（只读）");
        String[] lines = prettyLines().split("\n", -1);
        int per = 16;
        int pages = Math.max(1, (lines.length + per - 1) / per);
        if (page >= pages) page = pages - 1;
        if (page < 0) page = 0;
        tvHint.setText("第 " + (page + 1) + " / " + pages + " 页　共 " + lines.length + " 行　上下键翻页");

        StringBuilder sb = new StringBuilder();
        for (int i = page * per; i < Math.min(lines.length, (page + 1) * per); i++) {
            if (i > page * per) sb.append("\n");
            sb.append(lines[i]);
        }
        TextView tv = new TextView(this);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor("#E0E0E0"));
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setText(sb.toString());
        tv.setLineSpacing(d(2), 1f);
        bodyBox.addView(tv, lp(-1, -2));

        String[] defs = {"上一页", "下一页", "返回"};
        for (int i = 0; i < defs.length; i++) {
            final int act = i;
            final int pgMax = pages;
            Button2 b = mkBtn(defs[i], true, 0, i);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, d(66), 1f);
            if (i > 0) p.leftMargin = d(8);
            bar2Box.addView(b.tv, p);
            barBtns.add(b);
            b.tv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (act == 0) { if (page > 0) { page--; build(); } }
                    else if (act == 1) { if (page < pgMax - 1) { page++; build(); } }
                    else { mode = M_LIST; build(); }
                }
            });
        }
    }

    // ---------------- 字段读写 ----------------

    String rawValue(JSONObject o, String key) {
        if (o == null) return "";
        if ("enabled".equals(key)) return o.optBoolean("enabled", true) ? "true" : "false";
        return o.optString(key, "");
    }

    String fieldText(JSONObject o, String key) {
        if ("enabled".equals(key)) return o.optBoolean("enabled", true) ? "启用" : "已停用";
        if ("format".equals(key)) return o.optString("format", "pcm");
        if ("type".equals(key)) return o.optString("type", "baidu") + "（" + typeName(o) + "）";
        if ("key".equals(key) || "secret".equals(key)) {
            return AsrProvider.maskKey(o.optString(key, ""));
        }
        String v = o.optString(key, "");
        if (v.length() > 60) v = v.substring(0, 60) + "…";
        return v.length() == 0 ? "（空）" : v;
    }

    String typeName(JSONObject o) {
        String t = o.optString("type", "baidu");
        if ("baidu".equals(t)) return "百度";
        if ("openai".equals(t)) return "OpenAI 兼容";
        if ("local".equals(t)) return "本地/自建";
        return t;
    }

    void cycleValue(JSONObject o, String key) {
        try {
            if ("enabled".equals(key)) {
                o.put("enabled", !o.optBoolean("enabled", true));
            } else if ("type".equals(key)) {
                String t = o.optString("type", "baidu");
                String n = "baidu".equals(t) ? "openai" : ("openai".equals(t) ? "local" : "baidu");
                o.put("type", n);
            } else if ("format".equals(key)) {
                o.put("format", "pcm".equals(o.optString("format", "pcm")) ? "wav" : "pcm");
            }
        } catch (Throwable t) {
            Log.w(TAG, "改值失败 " + t);
        }
    }

    void commitEdit(JSONObject o, String v) {
        try {
            String key = FIELD_KEYS[editField];
            if ("enabled".equals(key)) o.put("enabled", "true".equalsIgnoreCase(v) || "启用".equals(v));
            else o.put(key, v == null ? "" : v);
            Log.i(TAG, "字段已改 " + key + "=…");
        } catch (Throwable t) {
            Log.w(TAG, "写字段失败 " + t);
        }
        mode = M_FIELDS;
        hand.post(new Runnable() { public void run() { build(); } });
    }

    AsrProvider.P toP(JSONObject o, int i) {
        AsrProvider.P p = new AsrProvider.P();
        if (o == null) return p;
        p.name = o.optString("name", "未命名" + (i + 1));
        p.type = o.optString("type", "baidu");
        p.enabled = o.optBoolean("enabled", true);
        p.order = o.optInt("order", i + 1);
        p.endpoint = o.optString("endpoint", "");
        p.tokenUrl = o.optString("tokenUrl", "");
        p.model = o.optString("model", "");
        p.key = o.optString("key", "");
        p.secret = o.optString("secret", "");
        p.format = o.optString("format", "pcm");
        p.lang = o.optString("lang", "zh");
        return p;
    }

    // ---------------- 动作 ----------------

    void doBar(String act) {
        if ("save".equals(act)) {
            String msg = AsrProvider.saveJsonToFile(this, prettyText());
            Log.i(TAG, "保存结果：" + msg);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            loadFromCfg();
            mode = M_LIST;
            build();
        } else if ("restore".equals(act)) {
            String msg = AsrProvider.restoreFromBak(this);
            Log.i(TAG, "恢复结果：" + msg);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            loadFromCfg();
            mode = M_LIST;
            build();
        } else {
            finish();
        }
    }

    // ---------------- 选中记账 ----------------

    void applySel() {
        for (int i = 0; i < allBtns.size(); i++) allBtns.get(i).tv.setSelected(false);
        if (mode == M_LIST) {
            int n = arr.length();
            boolean onCard = n > 0 && sel < n;          // 卡片行和底栏互斥，不会两处同时亮
            for (int i = 0; i < bodyBox.getChildCount(); i++) {
                bodyBox.getChildAt(i).setSelected(onCard && i == sel);
            }
            for (int i = 0; i < barBtns.size(); i++) {
                barBtns.get(i).tv.setSelected(!onCard && i == bsel);
            }
        } else if (mode == M_FULL || mode == M_EDIT) {
            for (int i = 0; i < barBtns.size(); i++) barBtns.get(i).tv.setSelected(i == bsel);
        } else if (mode == M_FIELDS) {
            for (int i = 0; i < bodyBox.getChildCount(); i++) {
                bodyBox.getChildAt(i).setSelected(i == fsel);
            }
        }
    }

    void doConfirm() {
        if (mode == M_LIST) {
            int n = arr.length();
            if (sel < n) {
                pi = sel;
                fsel = 0;
                mode = M_FIELDS;
                build();
            } else {
                clickBar(bsel);
            }
        } else if (mode == M_FIELDS) {
            JSONObject o = arr.optJSONObject(pi);
            String key = FIELD_KEYS[fsel];
            if ("enabled".equals(key) || "type".equals(key) || "format".equals(key)) {
                cycleValue(o, key);
                build();
            } else {
                editField = fsel;
                mode = M_EDIT;
                build();
            }
        } else if (mode == M_FULL) {
            clickBar(bsel);
        }
    }

    void clickBar(int i) {
        if (i < 0 || i >= barBtns.size()) return;
        barBtns.get(i).tv.performClick();
    }

    // ---------------- 按键 ----------------

    static boolean isNavKey(int kc) {
        return kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                || kc == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    boolean deliver(final int kc) {
        if (passThrough()) return false;
        if (!isNavKey(kc) && kc != KeyEvent.KEYCODE_BACK) return false;
        if (Looper.myLooper() == Looper.getMainLooper()) handleNav(kc);
        else hand.post(new Runnable() { public void run() { handleNav(kc); } });
        return true;
    }

    void handleNav(int kc) {
        long now = SystemClock.uptimeMillis();
        if (kc == lastKc && now - lastKcAt < 130) return;
        lastKc = kc;
        lastKcAt = now;

        if (kc == KeyEvent.KEYCODE_BACK) {
            if (mode == M_EDIT) { mode = M_FIELDS; build(); return; }
            if (mode == M_FULL) { mode = M_LIST; build(); return; }
            if (mode == M_FIELDS) { mode = M_LIST; bsel = 0; build(); return; }
            finish();
            return;
        }

        if (mode == M_LIST) {
            int n = arr.length();
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (sel < n) { sel++; if (sel == n) bsel = 0; }
                else if (bsel < barBtns.size() - 1) bsel++;
                applySel();
            } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                if (sel >= n) { bsel = 0; sel = Math.max(0, n - 1); }
                else if (sel > 0) sel--;
                applySel();
            } else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (sel >= n) { if (bsel > 0) bsel--; }
                applySel();
            } else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (sel >= n) { if (bsel < barBtns.size() - 1) bsel++; }
                applySel();
            } else {
                doConfirm();
            }
        } else if (mode == M_FIELDS) {
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (fsel < FIELD_KEYS.length - 1) { fsel++; applySel(); }
                else { fsel = 0; applySel(); }
            } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                if (fsel > 0) { fsel--; applySel(); }
                else { fsel = FIELD_KEYS.length - 1; applySel(); }
            } else {
                doConfirm();
            }
        } else if (mode == M_FULL) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) { if (bsel > 0) bsel--; }
                else { if (bsel < barBtns.size() - 1) bsel++; }
                applySel();
            } else if (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                clickBar(kc == KeyEvent.KEYCODE_DPAD_UP ? 0 : 1);
            } else {
                doConfirm();
            }
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (passThrough()) return super.dispatchKeyEvent(e);
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) handleNav(kc);
            return true;
        }
        if (isNavKey(kc)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) handleNav(kc);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------- 文本拼装 ----------------

    static final String[] ORDER_KEYS = {
            "name", "type", "enabled", "order", "endpoint", "tokenUrl",
            "model", "key", "secret", "format", "lang"
    };

    /** 固定字段顺序的漂亮 JSON，方便人看 */
    String prettyText() {
        StringBuilder sb = new StringBuilder("{\n");
        sb.append("  \"version\": ").append(root.optInt("version", 1)).append(",\n");
        sb.append("  \"punctKeep\": ").append(root.optBoolean("punctKeep", false)).append(",\n");
        sb.append("  \"providers\": [\n");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            sb.append("    {\n");
            List<String> doneKeys = new ArrayList<String>();
            boolean firstField = true;
            for (int k = 0; k < ORDER_KEYS.length; k++) {
                String key = ORDER_KEYS[k];
                doneKeys.add(key);
                if (!o.has(key) && !"order".equals(key) && !"enabled".equals(key)) continue;
                String val;
                if ("enabled".equals(key)) val = o.optBoolean("enabled", true) ? "true" : "false";
                else if ("order".equals(key)) val = String.valueOf(o.optInt("order", i + 1));
                else val = quote(o.optString(key, ""));
                if (!firstField) sb.append(",\n");
                firstField = false;
                sb.append("      \"").append(key).append("\": ").append(val);
            }
            // 其他未知字段原样跟在后头，别丢
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String key = it.next();
                if (doneKeys.contains(key)) continue;
                if (!firstField) sb.append(",\n");
                firstField = false;
                sb.append("      ").append(quote(key)).append(": ").append(quote(o.optString(key, "")));
            }
            sb.append("\n    }").append(i == arr.length() - 1 ? "\n" : ",\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString();
    }

    String prettyLines() {
        return prettyText().trim();
    }

    static String quote(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else b.append(c);
        }
        return b.append("\"").toString();
    }

    // ---------------- 小工具 ----------------

    Button2 mkBtn(String s, boolean bar, int row, int col) {
        Button2 w = new Button2();
        TextView b = new TextView(this);
        b.setText(s);
        b.setTextSize(19);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundDrawable(btnBg());
        b.setFocusable(false);
        b.setClickable(true);
        w.tv = b;
        w.row = row;
        w.col = col;
        w.isBar = bar;
        allBtns.add(w);
        return w;
    }

    LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = d(8);
        return p;
    }

    StateListDrawable btnBg() {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed}, solid("#0D47A1", true));
        sd.addState(new int[]{android.R.attr.state_selected}, solid("#1565C0", true));
        sd.addState(new int[]{}, solid("#263238", false));
        return sd;
    }

    StateListDrawable rowBg(int i, boolean sel) {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_selected}, solid("#1565C0", true));
        sd.addState(new int[]{}, solid(i % 2 == 0 ? "#1C1C28" : "#15151F", false));
        return sd;
    }

    GradientDrawable solid(String color, boolean glow) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(Color.parseColor(color));
        g.setCornerRadius(d(6));
        if (glow) g.setStroke(d(3), Color.parseColor("#64B5F6"));
        else g.setStroke(d(1), Color.parseColor("#455A64"));
        return g;
    }

    GradientDrawable boxBg(String color, String stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(Color.parseColor(color));
        g.setCornerRadius(d(6));
        g.setStroke(d(2), Color.parseColor(stroke));
        return g;
    }

    LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    int d(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
