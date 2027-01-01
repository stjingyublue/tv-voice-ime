package com.xgimiZ4xp.voiceime;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.view.WindowManager;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 极米语音输入法：遥控器语音键说话 → 百度短语音识别 → 文字进入当前输入框。
 * 设计要点：
 *  1) 输入框一出现就开麦（16000Hz/单声道/16bit），始终缓存最近音频；
 *  2) 用能量自动断句：说话结束约 1.1 秒静音就切一段送识别；
 *  3) 识别的文字用 commitText 落进输入框。
 */
public class VoiceIME extends InputMethodService {

    static final String TAG = "VKIME";
    // 百度短语音识别的凭证：请换成自己申请的（占位符里的值不能直接用）
    static final String AK = "YOUR_BAIDU_API_KEY";
    static final String SK = "YOUR_BAIDU_SECRET_KEY";
    static final String SP = "vkime_prefs";

    static final int RATE = 16000;
    static final int TH = 260;          // 能量阈值（peak）
    static final int PRE = 6400;        // 语音前留 200ms
    static final int SILENCE_MS = 1100; // 静音多久算说完
    static final int MIN_SEG = 16000;   // 太短的段（<0.5s）不送

    TextView tvStatus, tvResult;

    // ---- 光标 / 选区 / 内部剪贴板（v2.20）----
    static final int CM_OFF = 0;      // 普通：方向键挑面板按钮
    static final int CM_MOVE = 1;     // 移动光标：方向键在输入框里挪光标
    static final int CM_SELECT = 2;   // 选字：anchor 固定，方向键扩展选区
    volatile int curMode = CM_OFF;
    volatile int curAnchor = -1;
    volatile int curEnd = -1;   // 选字模式下选区另一端
    static String clipText = null;

    // ---- 编辑条 / 剪贴板历史（v3.2）----
    volatile int lastTotal = -1;                // 上次全选时的总字数（判断"是否已全选"）
    static final int MAX_CLIP = 6;              // 剪贴板历史保留条数（v3.7：8 -> 6）
    static final String HIST_SEP = "\u0002";     // 历史分隔符（控制字符，正文里不会出现）

    // ---- 胶囊操作条（v3.4：选择/全选/复制/剪切/粘贴/历史 全放进胶囊）----
    // v3.7：去掉胶囊里的 4 个方向键，动作条回到单行 6 项
    static final String[] CAPS_ACT = {"选择", "全选", "复制", "剪切", "粘贴", "历史"};
    ArrayList<String> capHist = new ArrayList<String>();   // 历史模式下的条目（最多 MAX_CLIP 条）
    volatile int capMode = 0;                   // 0=动作列表 1=历史列表
    volatile boolean capPost = false;           // 复制/剪切之后的光标状态：胶囊留着，方向键直接移光标
    String[] capLabels = CAPS_ACT;              // 当前胶囊上显示的条目
    TextView[] caps = null;
    LinearLayout capsuleBox = null;
    WindowManager capsuleWm = null;
    volatile boolean capShown = false;
    volatile int capIdx = 0;
    LevelBar bar;
    Handler h = new Handler(Looper.getMainLooper());
    volatile int level = 0;
    volatile String status = "正在打开麦克风…";

    AudioRecord ar;
    Thread recThread;
    volatile boolean recRun = false;
    final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    int speechStart = -1;
    long loudEndTime = 0;
    volatile int sendCount = 0;
    int uiTick = 0;
    final ArrayList<Button> keys = new ArrayList<Button>();
    int sel = 0;
    static volatile VoiceIME inst;
    static volatile boolean panelVisible = false;
    boolean accChecked = false;

    // ---------------- 生命周期 ----------------
    @Override
    public void onCreate() {
        Log.i(TAG, "onCreate");
        super.onCreate();
    }


    // ---------------- 关键：电视/遥控器环境强制显示软键盘 ----------------
    // 该机型带红外遥控，系统把 Configuration 判成"有硬件键盘"，
    // InputMethodService 默认认为不需要软键盘，于是界面永远不创建。
    @Override
    public boolean onEvaluateInputViewShown() {
        // 原来恒 true：好处是遥控当硬件键盘时也能弹键盘；
        // 坏处是系统认为"必须显示"，于是 requestHideSelf() 收不掉面板 ——
        // 回桌面后语音面板一直挂在桌面上，方向键被它吃掉（v2.8 的"键位锁死"）。
        // 现在留一个 1 秒的"允许隐藏"窗口，专门用来收面板，之后立刻恢复恒 true。
        if (allowHide) {
            Log.i(TAG, "onEvaluateInputViewShown -> false (允许隐藏)");
            return false;
        }
        // 桌面上永远不显示语音面板：这块老固件按 Home 之后系统还会反复请求显示面板，
        // 面板一旦挂在桌面上，桌面的方向键就全被它吃掉了。
        String hp = PanelKeyService.homePkg, p = PanelKeyService.fgPkg;
        if (hp != null && hp.equals(p)) {
            Log.i(TAG, "onEvaluateInputViewShown -> false (在桌面)");
            return false;
        }
        Log.i(TAG, "onEvaluateInputViewShown -> true");
        return true;
    }

    @Override
    public boolean onShowInputRequested(int flags, boolean configChange) {
        Log.i(TAG, "onShowInputRequested flags=" + flags + " cfg=" + configChange);
        // 只要不是"桌面又把面板顶回来"，就当作用户主动要键盘：解除允许隐藏。
        String hp2 = PanelKeyService.homePkg, p2 = PanelKeyService.fgPkg;
        boolean onHome = (hp2 != null && hp2.equals(p2));
        if (!onHome) allowHide = false;
        return true;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onBindInput() {
        Log.i(TAG, "onBindInput");
        super.onBindInput();
    }

    @Override
    public void onStartInput(android.view.inputmethod.EditorInfo a, boolean restarting) {
        Log.i(TAG, "onStartInput type=" + (a == null ? -1 : a.inputType) + " restart=" + restarting);
        allowHide = false;   // 又有输入框了，恢复"恒显示"，键盘才弹得出来
        super.onStartInput(a, restarting);
    }

    @Override
    public void onWindowShown() {
        Log.i(TAG, "onWindowShown");
        super.onWindowShown();
        inst = this;
        panelVisible = true;
        panelShown = true;
        setSystemVoice(true);
        makePanelFocusable();
        if (!accChecked) {
            accChecked = true;
            new Thread(new Runnable() { public void run() {
                Log.i(TAG, "无障碍自检: " + VkRoot.run("acc"));
            }}).start();
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        Log.i(TAG, "onFinishInputView");
        hideCapsule();
        panelVisible = false;
        panelShown = false;
        stopWorker();
        setSystemVoice(false);
        super.onFinishInputView(finishingInput);
    }

    // 切到搜狗 TV 键盘（走设备内 adb 桥 ime set，一次到位，不用遥控去点系统对话框）
    // 面板上的"键盘"键：切到搜狗键盘，同时进入键盘模式（解冻系统极米语音）
    void switchIme() {
        panelVisible = false;
        panelShown = false;
        sysVoiceFrozen = false;
        Log.i(TAG, "切到搜狗键盘（键盘模式）");
        setStatus("正在切换到搜狗键盘…");
        new Thread(new Runnable() { public void run() {
            String m = VkRoot.run("mode0");
            Log.i(TAG, "写模式=键盘 " + m);
            String u = VkRoot.run("on");
            Log.i(TAG, "解冻系统语音=" + u);
            String out = VkRoot.run("imekey");
            Log.i(TAG, "切键盘结果=" + out);
            boolean ok = out != null && out.indexOf("selected") >= 0;
            if (!ok) {
                Log.w(TAG, "ime set 失败，改用系统选择框");
                switchImePicker();
            }
        }}).start();
    }

    void switchImePicker() {
        h.post(new Runnable() { public void run() {
            try {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showInputMethodPicker();
            } catch (Throwable t) {
                Log.e(TAG, "弹选择框失败", t);
            }
        }});
    }

    void makePanelFocusable() {
        try {
            Window win = getWindow().getWindow();
            if (win == null) { Log.w(TAG, "拿不到输入法窗口"); return; }
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            win.setAttributes(lp);
            Log.i(TAG, "面板窗口保持不抢焦点, flags=0x" + Integer.toHexString(lp.flags));
        } catch (Throwable t) {
            Log.e(TAG, "设焦点失败", t);
        }
    }

    void stopWorker() {
        recRun = false;
        if (recThread != null) recThread.interrupt();
        recThread = null;
        try { if (ar != null) { ar.stop(); ar.release(); } } catch (Throwable t) { }
        ar = null;
        buf.reset();
        speechStart = -1;
    }

    /** 给按键守卫用：发现回到桌面时，主动把面板收起来（否则面板会一直挂在桌面上吃按键） */
    void hidePanelSelf() {
        h.post(new Runnable() { public void run() {
            try {
                Log.i(TAG, "已请求收起面板");
                // 松口让系统能真的收掉键盘，并一直保持到下一次真正开始输入为止；
                // 否则系统 1 秒内又把面板顶回来，桌面上继续挂着吃按键。
                allowHide = true;
                requestHideSelf(0);
            } catch (Throwable t) {
                allowHide = false;
                Log.i(TAG, "收面板失败 " + t);
            }
        }});
    }

    @Override
    public void onWindowHidden() {
        Log.i(TAG, "onWindowHidden");
        hideCapsule();
        panelVisible = false;
        panelShown = false;
        setSystemVoice(false);
        super.onWindowHidden();
    }

    @Override
    public View onCreateCandidatesView() {
        return null;
    }

    @Override
    public View onCreateInputView() {
        Log.i(TAG, "onCreateInputView start");
        try {
            return buildPanel();
        } catch (Throwable t) {
            Log.e(TAG, "onCreateInputView 失败", t);
            TextView tv = new TextView(this);
            tv.setText("输入法界面构建失败:\n" + t);
            tv.setTextColor(Color.WHITE);
            tv.setBackgroundColor(Color.BLACK);
            tv.setPadding(20, 20, 20, 20);
            return tv;
        }
    }

    View buildPanel() {
        Log.i(TAG, "buildPanel in");
        Context c = this;
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0E0E12"));
        root.setPadding(20, 12, 20, 12);

        tvStatus = new TextView(c);
        tvStatus.setTextColor(Color.WHITE);
        tvStatus.setTextSize(17);
        tvStatus.setText("正在打开麦克风…");
        root.addView(tvStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bar = new LevelBar(c);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        blp.setMargins(0, dp(6), 0, dp(6));
        root.addView(bar, blp);

        tvResult = new TextView(c);
        tvResult.setTextColor(Color.parseColor("#8BC34A"));
        tvResult.setTextSize(15);
        tvResult.setText("说完了松手，文字会自动落进输入框");
        root.addView(tvResult, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 行一（v3.4 恢复原样）：空格 / 删除 / 回车 / 键盘
        keys.clear();
        LinearLayout row1 = row(c);
        row1.addView(key(c, "空格", 24, new Runnable() { public void run() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.commitText(" ", 1);
        }}), lp());
        row1.addView(key(c, "⌫ 删除", 24, new Runnable() { public void run() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                CharSequence sel = ic.getSelectedText(0);
                if (sel != null && sel.length() > 0) ic.commitText("", 1);
                else ic.deleteSurroundingText(1, 0);
            }
        }}), lp());
        row1.addView(key(c, "↵ 回车", 24, new Runnable() { public void run() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            if (ic != null) ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
        }}), lp());
        row1.addView(key(c, "⌨ 键盘", 24, new Runnable() { public void run() {
            switchIme();
        }}), lp());
        root.addView(row1);

        // 行二：14 个数字符号键
        LinearLayout row2 = row(c);
        String[] syms = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".", ":", "/", "-"};
        for (final String sym : syms) {
            row2.addView(key(c, sym, 30, new Runnable() { public void run() {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.commitText(sym, 1);
            }}), lp());
        }
        root.addView(row2);

        root.setMinimumHeight(dp(200));
        selectKey(0);
        Log.i(TAG, "buildPanel ok, 按键数=" + keys.size());
        startWorker();
        return root;
    }

    int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(6), 0, 0);
        l.setLayoutParams(p);
        return l;
    }

    LinearLayout.LayoutParams lp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.setMargins(dp(2), 0, dp(2), 0);
        return p;
    }

    Button key(Context c, String label, final Runnable action) {
        return key(c, label, 22, action);
    }

    Button key(Context c, String label, int sp, final Runnable action) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(sp);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setPadding(0, dp(6), 0, dp(6));
        b.setMinHeight(dp(52));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        keys.add(b);
        b.setFocusable(false);
        return b;
    }

    @Override
    public void onStartInputView(android.view.inputmethod.EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        GuardService.ensureStarted(this);
        // 切换输入法 / 过一次过渡页之后可能被解冻，这里再压一次，保证面板显示期间麦克风独占
        panelShown = true;
        setSystemVoice(true);
        startWorker();
        setStatus(recRun ? "麦克风就绪：按遥控器语音键说话" : status);
    }

    @Override
    public void onDestroy() {
        hideCapsule();
        panelVisible = false;
        inst = null;
        stopWorker();
        setSystemVoice(false);
        super.onDestroy();
    }


    // ---------------- 冻结/解冻系统「极米语音」(com.xgimi.duertts) ----------------
    // 只有一条 BLE 麦克风音频流，系统语音助手会跟本输入法抢，抢流时两边一起卡死（ANR）。
    // 键盘显示期间把它冻上，收起键盘再解冻。
    static final String SYS_VOICE_PKG = "com.xgimi.duertts";
    static final String SOGOU_IME = "com.sohu.inputmethod.sogou.tv/.SogouIME";
    /** 面板是否真的显示在屏幕上（守卫服务用它决定要不要解冻系统语音） */
    public static volatile boolean panelShown = false;

    // v2.8：系统语音的冻结/解冻改由"一键脚本"按模式控制（secure 设置 vkime_mode：1=语音模式 0=键盘模式）。
    // 输入法自己只在语音模式下"压一次冻结"，永远不主动解冻，避免和脚本抢。
    static final String SEC_MODE = "vkime_mode";
    static volatile boolean allowHide = false;
    volatile boolean sysVoiceFrozen = false;

    static int mode(android.content.Context c) {
        try {
            return android.provider.Settings.Secure.getInt(c.getContentResolver(), SEC_MODE, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    void setSystemVoice(final boolean freeze) {
        if (!freeze) { sysVoiceFrozen = false; return; }   // 解冻交给脚本，这里不动
        if (mode(this) != 1) return;                        // 键盘模式下绝不碰系统语音
        if (sysVoiceFrozen) return;
        sysVoiceFrozen = true;
        Log.i(TAG, "语音模式：压一次系统语音冻结");
        new Thread(new Runnable() {
            public void run() {
                String out = VkRoot.run("off");
                Log.i(TAG, "冻结结果=" + out);
                if (out == null) {
                    try { Thread.sleep(600); } catch (Throwable t) { }
                    out = VkRoot.run("off");
                    Log.i(TAG, "冻结重试结果=" + out);
                }
                final boolean ok = out != null && out.indexOf("Exception") < 0
                        && out.indexOf("unallowed") < 0;
                if (!ok) sysVoiceFrozen = false;
                getSharedPreferences("vkime_prefs", 0).edit()
                        .putBoolean("sys_voice_disabled_by_us", ok).apply();
                setStatus(ok ? "已暂停系统极米语音，麦克风独占"
                             : "暂停系统语音失败（可继续用，音质一般）");
            }
        }).start();
    }


    // ---------------- 方向键选取（输入法窗口默认不接收按键，这里主动接管） ----------------
    void selectKey(int i) {
        int n = keys.size();
        if (n == 0) return;
        sel = ((i % n) + n) % n;
        for (int k = 0; k < n; k++) {
            keys.get(k).setBackgroundColor(k == sel
                    ? Color.parseColor("#2E7D32") : Color.parseColor("#3A3A44"));
        }
    }

    /**
     * 上下键：跳到上一行 / 下一行里"横向位置最接近"的那个按钮（按列对齐），
     * 而不是像以前那样当左右键用（一行一行地顺序挪）。
     */
    void selectVertical(final int dir) {
        int n = keys.size();
        if (n == 0) return;
        if (sel < 0 || sel >= n) sel = 0;
        View cur = keys.get(sel);
        int[] a = new int[2];
        int[] b = new int[2];
        cur.getLocationInWindow(a);
        int cx = a[0] + cur.getWidth() / 2;
        int cy = a[1] + cur.getHeight() / 2;
        int ch = Math.max(1, cur.getHeight());

        int best = -1, bestDy = Integer.MAX_VALUE, bestDx = Integer.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            View v = keys.get(i);
            v.getLocationInWindow(b);
            int vy = b[1] + v.getHeight() / 2;
            int dy = vy - cy;
            // 只认目标方向、且明显不在同一行的（差半个按钮高度以上）
            if (dir < 0 ? dy > -ch / 2 : dy < ch / 2) continue;
            int vx = b[0] + v.getWidth() / 2;
            int dx = Math.abs(vx - cx);
            int ady = Math.abs(dy);
            // 先取行距最近（相邻行），行内再取列距最近
            if (ady < bestDy || (ady == bestDy && dx < bestDx)) {
                bestDy = ady; bestDx = dx; best = i;
            }
        }
        if (best >= 0) selectKey(best);
    }

    // 同一个键 130ms 内重复出现的 DOWN 只处理一次：
    // 遥控按键会同时从 IR 原始节点和 MCE 兼容节点各报一次，菜单键还会被
    // InputMethodService 自己再转一遍，不去重的话按一下会被当成两三次。
    static volatile int dedupKc = -1;
    static volatile long dedupAt = 0;

    boolean handlePanelKey(int keyCode) {
        if (keys.isEmpty()) return false;
        long nowMs = System.currentTimeMillis();
        if (keyCode == dedupKc && nowMs - dedupAt < 130L) {
            Log.i(TAG, "同键去重 code=" + keyCode);
            return true;
        }
        dedupKc = keyCode;
        dedupAt = nowMs;

        // ---- 胶囊操作条显示中：←→↑↓ 挑条目，OK 执行，菜单/返回收起 ----
        if (capShown) {
            final int capLen = (capLabels == null) ? 0 : capLabels.length;

            // v3.6：复制/剪切完之后胶囊不收，方向键直接挪输入框里的光标，接着就能粘
            if (capPost) {
                int step = 0;
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) step = -1;
                else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) step = 1;
                else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) step = -8;
                else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) step = 8;
                if (step != 0) {
                    final int st = step;
                    h.post(new Runnable() { public void run() { moveCursor(st); } });
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    h.post(new Runnable() { public void run() {
                        capPost = false;
                        capIdx = 4;              // 回到【粘贴】上（复制完最常接着粘）
                        refreshCapsule();
                        setStatus("回到操作条：←→↑↓ 挑条目，OK 执行，再按【菜单】收起");
                    } });
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    h.post(new Runnable() { public void run() {
                        hideCapsule();
                        setStatus("已收起操作条");
                    } });
                    return true;
                }
                // v4.0：这个状态下按 OK 就是执行胶囊上高亮的那一项（焦点停在【粘贴】→ 直接粘），
                // 千万别落到下方面板按键上去
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                        || keyCode == KeyEvent.KEYCODE_ENTER
                        || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    h.post(new Runnable() { public void run() {
                        runCapsule(capIdx);
                    } });
                    return true;
                }
                // 其他键：先收起胶囊，再按普通面板规则处理
                h.post(new Runnable() { public void run() { hideCapsule(); } });
            } else {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        h.post(new Runnable() { public void run() {
                            if (capLen <= 0) return;
                            capNav(-1, 0);
                            refreshCapsule();
                        } });
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        h.post(new Runnable() { public void run() {
                            if (capLen <= 0) return;
                            capNav(1, 0);
                            refreshCapsule();
                        } });
                        return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                        h.post(new Runnable() { public void run() {
                            if (capLen <= 0) return;
                            capNav(0, -1);
                            refreshCapsule();
                        } });
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        h.post(new Runnable() { public void run() {
                            if (capLen <= 0) return;
                            capNav(0, 1);
                            refreshCapsule();
                        } });
                        return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER:
                        h.post(new Runnable() { public void run() {
                            if (capLen <= 0) return;
                            runCapsule(capIdx < capLen ? capIdx : 0);
                        } });
                        return true;
                    case KeyEvent.KEYCODE_MENU:
                    case KeyEvent.KEYCODE_BACK:
                        h.post(new Runnable() { public void run() {
                            hideCapsule();
                            setStatus("已收起操作条");
                        } });
                        return true;
                    default:
                        // 其他键先把胶囊收掉，再按原来的规则处理
                        h.post(new Runnable() { public void run() { hideCapsule(); }});
                        break;
                }
            }
        }

        // ---- 遥控【菜单】键：弹出 复制/粘贴/剪切 胶囊 ----
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            h.post(new Runnable() { public void run() {
                if (capShown) hideCapsule();
                else showCapsule();
            }});
            return true;
        }

        // 光标/选字模式下，方向键交给输入框，不去挪面板焦点
        if (curMode != CM_OFF) {
            int step = 0;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) step = -1;
            else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) step = 1;
            else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) step = -8;
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) step = 8;
            if (step != 0) {
                final int st = step;
                h.post(new Runnable() { public void run() { moveCursor(st); } });
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                h.post(new Runnable() { public void run() {
                    if (curMode == CM_SELECT) {
                        curMode = CM_OFF;
                        InputConnection ic0 = getCurrentInputConnection();
                        CharSequence t0 = ic0 == null ? null : ic0.getSelectedText(0);
                        setStatus(t0 == null || t0.length() == 0 ? "已退出选字"
                                : "选区已确定 " + t0.length() + " 字，按【菜单】键复制/剪切");
                    } else {
                        curMode = CM_OFF;
                        setStatus("已退出光标移动");
                    }
                }});
                return true;
            }
            // 选字模式下按删除键：退出选字，照旧删掉选区
            if (keyCode == KeyEvent.KEYCODE_DEL) {
                curMode = CM_OFF;
            }
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                h.post(new Runnable() { public void run() { selectKey(sel + 1); } });
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                h.post(new Runnable() { public void run() { selectKey(sel - 1); } });
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                h.post(new Runnable() { public void run() { selectVertical(1); } });
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                h.post(new Runnable() { public void run() { selectVertical(-1); } });
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                h.post(new Runnable() { public void run() {
                    if (sel >= 0 && sel < keys.size()) keys.get(sel).performClick();
                }});
                return true;
            case KeyEvent.KEYCODE_DEL:
                h.post(new Runnable() { public void run() { doDelete(); } });
                return true;
        }
        return false;
    }

    void doDelete() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence sel0 = ic.getSelectedText(0);
        if (sel0 != null && sel0.length() > 0) ic.commitText("", 1);
        else ic.deleteSurroundingText(1, 0);
        setStatus("已删除一个字");
    }

    // ---------------- 光标 / 选区 / 复制粘贴（v2.20） ----------------
    /** 光标绝对位置：SDK18 没有 getSelectionStart，用"光标前文本长度"推算 */
    int curPos(InputConnection ic) {
        if (ic == null) return -1;
        try {
            CharSequence b = ic.getTextBeforeCursor(20000, 0);
            if (b == null) return -1;
            return b.length();
        } catch (Throwable t) { return -1; }
    }

    /** 状态栏里带出选中的文字（最多 8 字），一眼能确认到底选中了啥 */
    String selPreview(InputConnection ic) {
        try {
            CharSequence t = ic.getSelectedText(0);
            if (t == null || t.length() == 0) return "";
            String s = t.toString().replace("\n", " ");
            if (s.length() > 8) s = s.substring(0, 8) + "…";
            return s;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 【选择】键（v3.1 改法）：
     *   普通状态按一下 → 立刻进入选字，并当场把光标前一个字选中（屏幕上就能看到阴影）；
     *   选字状态再按一下 → 退出（选区保留，可直接按【菜单】键复制/剪切）。
     * 以前要先按一下"移动光标"再按一下才进选字，中间那一档屏幕上完全没变化，
     * 看起来就像"选字没成功"，所以删掉那一档。
     */
    void toggleCursorMode() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) { setStatus("现在没有输入框"); return; }

        if (curMode == CM_SELECT) {
            curMode = CM_OFF;
            curEnd = -1;
            CharSequence t = ic.getSelectedText(0);
            int n = (t == null) ? 0 : t.length();
            setStatus(n > 0 ? ("选区已固定 " + n + " 字，按【菜单】键复制/剪切")
                            : "已退出选择");
            return;
        }

        int p = curPos(ic);
        if (p < 0) { setStatus("这个输入框不支持选择"); return; }

        // 优先选中光标左边那个字（刚输入完时光标通常在末尾），左边没有就选右边
        int a = -1, b = -1;
        CharSequence before = ic.getTextBeforeCursor(1, 0);
        CharSequence after = ic.getTextAfterCursor(1, 0);
        if (before != null && before.length() > 0) { a = p; b = p - 1; }
        else if (after != null && after.length() > 0) { a = p; b = p + 1; }
        if (a < 0) {
            curMode = CM_OFF;
            setStatus("输入框里还没有字，没得选");
            return;
        }
        curMode = CM_SELECT;
        curAnchor = a;
        curEnd = b;
        ic.setSelection(a, b);
        setStatus("选字：阴影 " + Math.abs(b - a) + " 字｜←→ ±1 字，↑↓ ±8 字；【菜单】键复制/剪切");
        Log.i(TAG, "进入选字 anchor=" + a + " end=" + b);
    }

    /** 方向键：step<0 往前，>0 往后；左右 ±1 字，上下 ±8 字（只用在选字里） */
    void moveCursor(int step) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        int e;
        if (curMode == CM_SELECT) {
            e = curEnd >= 0 ? curEnd : curAnchor;
        } else {
            e = curPos(ic);
        }
        if (e < 0) e = 0;
        int ne = e + step;
        if (ne < 0) ne = 0;
        if (step > 0) {
            CharSequence after = ic.getTextAfterCursor(step, 0);
            int avail = after == null ? 0 : after.length();
            if (avail < step) ne = e + avail;   // 已经到末尾，别越界
        }
        if (ne == e) {
            setStatus(step > 0 ? "已到末尾" : "已到开头");
            return;
        }
        if (curMode == CM_SELECT) {
            ic.setSelection(curAnchor, ne);
            curEnd = ne;
            int n = Math.abs(ne - curAnchor);
            if (n == 0) setStatus("已取消选中（再按 ←→ 会从光标处重新选）");
            else setStatus("选字：阴影 " + n + " 字「" + selPreview(ic) + "」");
        } else {
            ic.setSelection(ne, ne);
            curAnchor = ne;
            setStatus("移动光标：第 " + ne + " 位（←→ 左右，↑↓ 快移）");
        }
    }

    /** 复制 / 剪切：完事撤掉阴影，光标落回复制前的那个位置 */
    void doCopy(boolean cut) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) { setStatus("现在没有输入框"); return; }
        CharSequence t = ic.getSelectedText(0);
        if (t == null || t.length() == 0) {
            setStatus("没选中文字：先按【菜单】键，在胶囊里挑【选择】或【全选】");
            return;
        }
        // 记下选区左右两端（a<=b）
        int a = curAnchor;
        int b = curEnd;
        if (a < 0 || b < 0) {
            int p = curPos(ic);
            if (p < 0) p = 0;
            a = p;
            b = p;
        }
        if (a > b) { int tmp = a; a = b; b = tmp; }

        clipText = t.toString();
        getSharedPreferences("vkime_prefs", 0).edit().putString("clip", clipText).apply();
        pushClip(clipText);
        setSystemClip(clipText);

        if (cut) ic.commitText("", 1);      // 剪切：删掉选中的字（顺带也取消了选区）

        curMode = CM_OFF;
        curEnd = -1;
        // 复制 -> 光标回到选区右端（就是复制前光标待的地方）；剪切 -> 落到选区左端
        int back = cut ? a : b;
        boolean done = false;
        try {
            ic.setSelection(back, back);     // 这一句同时把阴影撤掉
            done = true;
        } catch (Throwable e1) {
            Log.w(TAG, "光标归位失败 " + e1);
        }
        if (!done) {
            try { ic.setSelection(a, a); } catch (Throwable e2) { }
        }
        curAnchor = back;
        // v3.6：复制/剪切之后不收起胶囊，直接进"挪光标"状态，接着就能挑【粘贴】
        if (capShown) {
            capPost = true;
            capIdx = 4;              // 高亮停在【粘贴】
            refreshCapsule();
            setStatus((cut ? "已剪切 " : "已复制 ") + clipText.length()
                    + " 字、阴影已撤｜←→↑↓ 移光标，按 OK 粘贴");
        } else {
            setStatus((cut ? "已剪切 " : "已复制 ") + clipText.length() + " 字，光标已回原位、阴影已撤");
        }
    }

    /** 粘贴到当前光标处（用"最近一次"的剪贴板） */
    void doPaste() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) { setStatus("现在没有输入框"); return; }
        if (clipText == null) clipText = getSharedPreferences("vkime_prefs", 0).getString("clip", null);
        String t = clipText;
        if (t == null || t.length() == 0) t = histList().size() > 0 ? histList().get(0) : null;
        if (t == null || t.length() == 0) t = getSystemClip();
        if (t == null || t.length() == 0) {
            setStatus("剪贴板是空的：先选字再按【复制】");
            return;
        }
        doPasteText(t);
    }

    /** 粘贴指定的一段文字（剪贴板历史里点某一条就走这里） */
    void doPasteText(String t) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) { setStatus("现在没有输入框"); return; }
        if (t == null || t.length() == 0) { setStatus("这一条是空的"); return; }
        clipText = t;
        ic.commitText(t, 1);
        curMode = CM_OFF;
        curEnd = -1;
        setStatus("已粘贴 " + t.length() + " 字「" + clipLabel(t, 10) + "」");
    }

    // ---------------- 剪贴板历史存储 ----------------
    ArrayList<String> histList() {
        ArrayList<String> l = new ArrayList<String>();
        try {
            String h = getSharedPreferences("vkime_prefs", 0).getString("clip_hist", "");
            if (h == null || h.length() == 0) return l;
            String[] parts = h.split(HIST_SEP);
            for (int i = 0; i < parts.length; i++) {
                if (parts[i] != null && parts[i].length() > 0) l.add(parts[i]);
            }
        } catch (Throwable t) { }
        return l;
    }

    /** 复制/剪切时把文字记进历史（去重、最新的排最前、只留 MAX_CLIP 条） */
    void pushClip(String t) {
        if (t == null || t.length() == 0) return;
        try {
            ArrayList<String> l = histList();
            l.remove(t);
            l.add(0, t);
            while (l.size() > MAX_CLIP) l.remove(l.size() - 1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) sb.append(HIST_SEP);
                sb.append(l.get(i));
            }
            getSharedPreferences("vkime_prefs", 0).edit().putString("clip_hist", sb.toString()).apply();
            Log.i(TAG, "剪贴板历史条数=" + l.size());
        } catch (Throwable e) {
            Log.w(TAG, "写剪贴板历史失败 " + e);
        }
    }

    /** 历史条目的按钮文字：太长就截断 */
    String clipLabel(String t, int max) {
        if (t == null) return "";
        String s = t.replace("\n", " ").trim();
        if (s.length() > max) s = s.substring(0, max) + "…";
        return s;
    }

    /** 【全选】键：把输入框里的文字全部选中（v3.0） */
    void selectAll() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) { setStatus("现在没有输入框"); return; }
        try {
            // 先把光标收到开头，再用"后面的字有多少"算出总长度（SDK18 没有 getSelectionStart）
            ic.setSelection(0, 0);
            CharSequence after = ic.getTextAfterCursor(100000, 0);
            int n = after == null ? 0 : after.length();
            if (n <= 0) {
                curMode = CM_OFF;
                curEnd = -1;
                setStatus("输入框里还没字，全选不了");
                return;
            }
            ic.setSelection(0, n);
            curMode = CM_SELECT;
            curAnchor = 0;
            curEnd = n;
            lastTotal = n;
            setStatus("已全选 " + n + " 字【菜单】键弹操作条（←→ 可微调）");
        } catch (Throwable t) {
            Log.e(TAG, "全选失败", t);
            setStatus("全选失败：" + t);
        }
    }

    // ---------------- 胶囊操作条（v3.4：选择/全选/复制/剪切/粘贴/历史）----------------
    /** 按遥控【菜单】键：在文字上方弹胶囊，←→ 挑，OK 执行 */
    void showCapsule() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) { setStatus("现在没有输入框"); return; }
        int n = 0;
        try {
            CharSequence cur = ic.getSelectedText(0);
            n = (cur == null) ? 0 : cur.length();
        } catch (Throwable t) { }
        showCapsuleMode(0, n > 0);
    }

    /** mode 0=动作列表，1=历史列表；focusCopy=默认高亮停在【复制】（有选区时） */
    void showCapsuleMode(int mode, boolean focusCopy) {
        hideCapsule();
        capMode = mode;
        capPost = false;
        if (mode == 1) {
            capHist = histList();
            int cnt = capHist.size();
            if (cnt > MAX_CLIP) cnt = MAX_CLIP;
            if (cnt == 0) {
                capLabels = new String[]{"（还没有历史）", "返回"};
            } else {
                capLabels = new String[cnt + 1];
                for (int i = 0; i < cnt; i++) capLabels[i] = clipLabel(capHist.get(i), 5);
                capLabels[cnt] = "返回";
            }
        } else {
            capLabels = CAPS_ACT;
        }
        try {
            boolean vertical = (mode == 1);
            capsuleBox = buildCapsule(capLabels, vertical);
            WindowManager wm0 = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            int sh = getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams p = new WindowManager.LayoutParams();
            p.type = WindowManager.LayoutParams.TYPE_PHONE;   // 4.3 上声明权限即可，无需再授权
            p.format = PixelFormat.TRANSLUCENT;
            p.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
            p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            p.y = vertical ? (int) (sh * 0.075f) : (int) (sh * 0.24f);
            p.width = WindowManager.LayoutParams.WRAP_CONTENT;
            p.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wm0.addView(capsuleBox, p);
            capsuleWm = wm0;
            capShown = true;
            capIdx = (mode == 0 && focusCopy) ? 2 : 0;
            refreshCapsule();

            if (mode == 1) {
                setStatus(capHist.isEmpty()
                        ? "还没有剪贴板历史：先在文字上按【菜单】→【选择】，再复制/剪切"
                        : ("历史 " + Math.min(capHist.size(), MAX_CLIP) + " 条（竖排）：↑↓ 挑一条粘贴，最后是【返回】"));
            } else {
                int n = 0;
                InputConnection ic0 = getCurrentInputConnection();
                if (ic0 != null) {
                    CharSequence cur0 = ic0.getSelectedText(0);
                    n = (cur0 == null) ? 0 : cur0.length();
                }
                setStatus(n > 0
                        ? ("已选 " + n + " 字：←→ 挑【选择/全选/复制/剪切/粘贴/历史】")
                        : "没选中：挑【选择】开始选字，或【全选】（复制后用实体方向键移光标）");
            }
            Log.i(TAG, "胶囊已弹出 mode=" + mode + " 条目=" + capLabels.length);
        } catch (Throwable t) {
            capShown = false;
            Log.e(TAG, "弹胶囊失败", t);
            setStatus("弹胶囊失败：" + t);
        }
    }

    void hideCapsule() {
        capPost = false;
        if (!capShown && capsuleWm == null) return;
        capShown = false;
        try {
            if (capsuleWm != null && capsuleBox != null) capsuleWm.removeView(capsuleBox);
        } catch (Throwable t) {
            Log.w(TAG, "收胶囊异常 " + t);
        }
        capsuleWm = null;
        capsuleBox = null;
        caps = null;
    }

    /**
     * vertical=true：历史列表，竖排一列（最多 6 条 + 【返回】，每条 5 个字 + …）
     * vertical=false：动作条，单行 6 项（选择/全选/复制/剪切/粘贴/历史）
     */
    LinearLayout buildCapsule(String[] labels, boolean vertical) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(vertical ? 20 : 34));
        bg.setColor(Color.parseColor("#CC101018"));
        box.setBackground(bg);

        int size = (labels == null) ? 0 : labels.length;
        caps = new TextView[size];
        for (int i = 0; i < size; i++) {
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(Color.WHITE);
            tv.setGravity(Gravity.CENTER);
            tv.setMaxLines(1);
            tv.setTextSize(17);
            if (vertical) {
                // 竖排：一行一条，往下堆
                tv.setPadding(dp(18), dp(8), dp(18), dp(8));
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                        dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp2.setMargins(0, dp(3), 0, dp(3));
                box.addView(tv, lp2);
            } else {
                // 横排：单行 6 项
                tv.setPadding(dp(22), dp(12), dp(22), dp(12));
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp2.setMargins(dp(4), 0, dp(4), 0);
                box.addView(tv, lp2);
            }
            final int idx = i;
            tv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { runCapsule(idx); }
            });
            caps[i] = tv;
        }
        return box;
    }

    void refreshCapsule() {
        if (caps == null) return;
        for (int i = 0; i < caps.length; i++) {
            if (caps[i] == null) continue;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(24));
            g.setColor(Color.parseColor(i == capIdx ? "#2E7D32" : "#3A3A44"));
            caps[i].setBackground(g);
        }
    }

    void runCapsule(int i) {
        // 历史列表：最后一项是【返回】，前面是历史条目
        if (capMode == 1) {
            int last = (capLabels == null) ? 0 : capLabels.length - 1;
            if (i >= last) {
                showCapsuleMode(0, false);
                return;
            }
            if (capHist.isEmpty() || i >= capHist.size()) {
                showCapsuleMode(0, false);
                return;
            }
            String t = capHist.get(i);
            hideCapsule();
            Log.i(TAG, "胶囊确认=历史粘贴 第" + i + "条");
            doPasteText(t);
            return;
        }
        Log.i(TAG, "胶囊确认=" + ((capLabels != null && i < capLabels.length) ? capLabels[i] : String.valueOf(i)));
        switch (i) {
            case 0:
                hideCapsule();
                toggleCursorMode();      // 选择：进就立刻选中 1 字出阴影，再按退出
                break;
            case 1:
                hideCapsule();
                selectAll();             // 全选
                break;
            case 2:
                doCopy(false);           // 复制：做完胶囊留着，接着用方向键挪光标
                break;
            case 3:
                doCopy(true);            // 剪切：同上
                break;
            case 4:
                hideCapsule();
                doPaste();
                break;
            case 5:
                showCapsuleMode(1, false);   // 历史
                break;
        }
    }

    /** 胶囊里的挑选：动作条单行左右循环，历史列表竖排一列上下走 */
    void capNav(int dx, int dy) {
        int len = (capLabels == null) ? 0 : capLabels.length;
        if (len <= 0) return;
        if (capMode == 1) {
            int step = (dy != 0) ? dy : dx;
            int cand = capIdx + step;
            if (cand >= 0 && cand < len) capIdx = cand;
            return;
        }
        int step = (dx != 0) ? dx : dy;
        capIdx = ((capIdx + step) % len + len) % len;
    }

    void setSystemClip(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("极米语音输入法", s));
        } catch (Throwable t) { }
    }

    String getSystemClip() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence cs = cd.getItemAt(0).coerceToText(this);
            return cs == null ? null : cs.toString();
        } catch (Throwable t) { return null; }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 关键：只有"键盘真的在屏幕上、且确实有输入框"时才吃方向键。
        // 否则（比如按 Home 回桌面后输入法会话还挂着）必须放行，不然整个系统的方向键都会失灵。
        if (!isPanelActive()) return super.onKeyDown(keyCode, event);
        if (handlePanelKey(keyCode)) {
            Log.i(TAG, "keyDown=" + keyCode + " 选中=" + sel);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (!isPanelActive()) return super.onKeyUp(keyCode, event);
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    /**
     * 面板是否处于"可以接管方向键"的状态：可见 + 有编辑框 + 有按钮 + 上面没有系统对话框。
     * v4.1：最后那条是必须的——短按电源弹出的关机菜单这类系统对话框出现时，软键盘还在屏上、
     * 输入框也还连着，如果继续把方向键/OK/菜单键吞掉，对话框里的方向键和确认键就全按不动了。
     * （软键盘窗口平时本来就不持有窗口焦点，所以不能用 hasWindowFocus 判断；系统框是否存在
     *  由无障碍服务 PanelKeyService 实时探测活动窗口得出，这里只读它维护的标志。）
     */
    boolean isPanelActive() {
        if (PanelKeyService.sysLayerUp) return false;   // 系统浮层在上面：按键全部让给系统
        return panelVisible && !keys.isEmpty() && getCurrentInputConnection() != null
                && isInputViewShown();
    }

    // ---------------- 去掉识别结果里的标点 ----------------
    static String stripPunct(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == ' ') sb.append(c);
        }
        return sb.toString().trim();
    }

    // ---------------- 录音线程 ----------------
    void startWorker() {
        if (recRun) return;
        recRun = true;
        recThread = new Thread(new Runnable() {
            public void run() { recordLoop(); }
        });
        recThread.start();
    }

    void recordLoop() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            int minBuf = AudioRecord.getMinBufferSize(RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            Log.i(TAG, "minBuf=" + minBuf);
            ar = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf * 4, 8192));
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord 初始化失败");
                setStatus("麦克风初始化失败");
                recRun = false;
                return;
            }
            ar.startRecording();
            Log.i(TAG, "录音已启动");
            setStatus("麦克风就绪：按遥控器语音键说话");

            byte[] b = new byte[3200]; // 100ms
            while (recRun) {
                int n = ar.read(b, 0, b.length);
                if (n <= 0) { Thread.sleep(80); continue; }
                int peak = 0;
                for (int i = 0; i + 1 < n; i += 2) {
                    int v = (short) ((b[i] & 0xFF) | (b[i + 1] << 8));
                    int a = v < 0 ? -v : v;
                    if (a > peak) peak = a;
                }
                level = peak;
                long now = System.currentTimeMillis();

                if (peak > TH) {
                    if (speechStart < 0) {
                        speechStart = Math.max(0, buf.size() - PRE);
                        setStatus("听到了，请继续说…");
                    }
                    loudEndTime = now;
                }
                buf.write(b, 0, n);

                if (speechStart >= 0) {
                    long silence = now - loudEndTime;
                    if (silence > SILENCE_MS) {
                        byte[] all = buf.toByteArray();
                        int tail = (int) Math.min(all.length - speechStart,
                                silence * RATE * 2 / 1000);
                        int endPos = Math.max(speechStart + 1, all.length - tail);
                        byte[] seg = Arrays.copyOfRange(all, speechStart, endPos);
                        speechStart = -1;
                        buf.reset();
                        if (seg.length >= MIN_SEG) send(seg);
                        else setStatus("太短了，没送识别");
                    }
                } else if (buf.size() > RATE * 2 * 6) {
                    buf.reset();
                }

                if (++uiTick >= 3) {   // 约每 300ms 刷一次，别把主线程喂满
                    uiTick = 0;
                    final int lv = level;
                    h.post(new Runnable() { public void run() {
                        if (bar != null) bar.setLevel(lv);
                    }});
                }
            }
            // 面板收起时 stopWorker 可能已经 stop/release 过同一个 AudioRecord，
            // 这里再停会抛 IllegalStateException，包起来别让它污染日志和状态栏。
            try {
                if (ar != null) { ar.stop(); ar.release(); }
            } catch (Throwable t2) {
                Log.i(TAG, "收尾时录音已停止");
            }
            ar = null;
            recRun = false;
        } catch (Throwable t) {
            Log.e(TAG, "录音线程异常", t);
            setStatus("录音异常: " + t);
            recRun = false;
        }
    }

    void setStatus(final String s) {
        status = s;
        Log.i(TAG, "status: " + s);
        h.post(new Runnable() { public void run() {
            if (tvStatus != null) tvStatus.setText(s);
        }});
    }

    // ---------------- 识别 ----------------
    void send(final byte[] pcm) {
        sendCount++;
        final int idx = sendCount;
        setStatus("识别中…（第 " + idx + " 段，" + (pcm.length / 32) + "ms）");
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    String tok = token();
                    JSONObject o = new JSONObject();
                    o.put("format", "pcm");
                    o.put("rate", RATE);
                    o.put("channel", 1);
                    o.put("cuid", "xgimi-z4x-ime");
                    o.put("token", tok);
                    o.put("len", pcm.length);
                    o.put("speech", Base64.encodeToString(pcm, Base64.NO_WRAP));
                    String resp = post("https://vop.baidu.com/server_api", o.toString());
                    Log.i(TAG, "resp=" + resp);
                    JSONObject r = new JSONObject(resp);
                    int err = r.optInt("err_no", -999);
                    if (err == 0) {
                        JSONArray arr = r.optJSONArray("result");
                        String txt = (arr != null && arr.length() > 0) ? arr.getString(0) : "";
                        if (txt != null && txt.length() > 0) {
                            commit(txt);
                            setStatus("已输入：" + txt);
                        } else {
                            setStatus("没听懂，再说一次");
                        }
                    } else if (err == 3301) {
                        setStatus("音频质量差，再说一次");
                    } else {
                        setStatus("识别失败 err_no=" + err + " " + r.optString("err_msg"));
                    }
                } catch (Throwable e) {
                    Log.e(TAG, "识别异常", e);
                    setStatus("识别异常：" + e.getMessage());
                }
            }
        });
        t.start();
    }

    void commit(final String raw) {
        final String txt = stripPunct(raw);
        if (txt.length() == 0) { setStatus("识别结果只有标点，已丢弃"); return; }
        h.post(new Runnable() { public void run() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.commitText(txt, 1);
            if (tvResult != null) tvResult.setText(txt);
        }});
    }

    // ---------------- 网络 ----------------
    String token() throws Exception {
        SharedPreferences sp = getSharedPreferences(SP, MODE_PRIVATE);
        String t = sp.getString("token", null);
        long exp = sp.getLong("exp", 0);
        if (t != null && exp > System.currentTimeMillis() + 60000) return t;
        String url = "https://aip.baidubce.com/oauth/2.0/token"
                + "?grant_type=client_credentials"
                + "&client_id=" + URLEncoder.encode(AK, "UTF-8")
                + "&client_secret=" + URLEncoder.encode(SK, "UTF-8");
        String resp = post(url, "");
        JSONObject r = new JSONObject(resp);
        t = r.optString("access_token", null);
        if (t == null || t.length() == 0) throw new RuntimeException("取 token 失败: " + resp);
        long expIn = r.optLong("expires_in", 2592000);
        sp.edit().putString("token", t)
                .putLong("exp", System.currentTimeMillis() + expIn * 1000L).commit();
        Log.i(TAG, "token 已更新，有效期 " + expIn + "s");
        return t;
    }

    String post(String urlStr, String body) throws Exception {
        try {
            return post0(urlStr, body, false);
        } catch (javax.net.ssl.SSLException e) {
            Log.w(TAG, "TLS 默认失败，改用宽松信任重试: " + e);
            return post0(urlStr, body, true);
        }
    }

    String post0(String urlStr, String body, boolean trustAll) throws Exception {
        URL u = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        if (conn instanceof HttpsURLConnection) {
            HttpsURLConnection hs = (HttpsURLConnection) conn;
            SSLContext ctx;
            try { ctx = SSLContext.getInstance("TLSv1.2"); }
            catch (Throwable t) { ctx = SSLContext.getInstance("TLS"); }
            if (trustAll) {
                ctx.init(null, new TrustManager[]{new X509TrustManager() {
                    public void checkClientTrusted(X509Certificate[] c, String a) { }
                    public void checkServerTrusted(X509Certificate[] c, String a) { }
                    public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }}, new java.security.SecureRandom());
                hs.setHostnameVerifier(new HostnameVerifier() {
                    public boolean verify(String h, SSLSession s) { return true; }
                });
            } else {
                ctx.init(null, null, null);
            }
            hs.setSSLSocketFactory(ctx.getSocketFactory());
        }
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        byte[] data = body.getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(data.length);
        OutputStream os = conn.getOutputStream();
        os.write(data);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] tmp = new byte[2048];
        int n;
        while ((n = in.read(tmp)) > 0) bo.write(tmp, 0, n);
        in.close();
        conn.disconnect();
        String s = new String(bo.toByteArray(), "UTF-8");
        Log.i(TAG, "HTTP " + code + " <- " + urlStr);
        return s;
    }

    // ---------------- 电平条 ----------------
    class LevelBar extends View {
        Paint p = new Paint();
        int lv = 0;

        LevelBar(Context c) { super(c); p.setAntiAlias(true); }

        void setLevel(int v) { lv = v; invalidate(); }

        @Override
        protected void onDraw(Canvas cv) {
            cv.drawColor(Color.parseColor("#1E1E24"));
            float w = getWidth() * Math.min(1f, lv / 6000f);
            p.setColor(lv > TH ? Color.parseColor("#4CAF50") : Color.parseColor("#3A3A44"));
            cv.drawRect(0, 0, Math.max(w, 2), getHeight(), p);
        }
    }
}
