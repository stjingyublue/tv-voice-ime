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
import android.view.ViewParent;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.view.WindowManager;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.FrameLayout;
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
    static final String AK = "wRHXquWE7kVlXaQOcqiFUPbi";
    static final String SK = "DCjE3FEk0LrOJBF7fcScGiuJrxYsGrlJ";
    static final String SP = "vkime_prefs";

    static final int PADX = 20;         // 面板左右内边距（px），键盘行的可用宽度据此计算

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
    static final String[] CAPS_ACT = {"选择", "全选", "复制", "剪切", "粘贴", "剪贴板"};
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
    // v4.12.3：高亮键改成"认按钮"而不是"认下标"——候选带着/消失会重建 keys，
    // 只按下标记住的话，视觉高亮会停在旧按钮上（看着像焦点卡在 q），按键却按新下标走，
    // 于是就出现点 c 之后 ↑ 不动、↓ 第一下不动这些问题。
    Button selBtn = null;

    // ---- v4.6 拼音层（并联新增，默认关闭；语音与编辑链路不走这里）----
    // v4.6.1：按用户要求砍掉 T9，只留 26 键；键盘改成标准 QWERTY 四行 + 大小写/数字/符号/中英
    static final int PY_OFF = 0, PY_ABC = 1;
    static final String SEC_PY = "vkime_py", SEC_PYQ = "vkime_pyq";
    volatile int pyMode = PY_OFF;              // 0 关 / 1 二十六键
    volatile int pyPage = 0;                   // 0 字母页 / 1 数字页 / 2 符号页
    volatile boolean pyUpper = false;          // 大小写
    volatile boolean pyEn = false;             // false 中文拼音 / true 英文直出
    // v4.10：英文态当前正在打的词（字母已经直上屏，这里记一份用于联想回改）
    final StringBuilder enWord = new StringBuilder();
    // v4.11：下一词预测的上下文（最近上屏的两个英文词）+ 双空格出句号状态
    volatile String lastWord1 = "";            // 最近一个上屏的英文词（小写）
    volatile String lastWord2 = "";            // 再往前一个
    volatile boolean lastWasSpace = false;
    volatile long lastSpaceAt = 0L;
    final StringBuilder pyBuf = new StringBuilder();
    String[] pyCands = new String[0];
    int pyIdx = 0;
    boolean pyOnCand = true;
    LinearLayout rootBox, pyBox, pyCandRow, pyBar, pyQWBox, pyNumBox, pySymBox, symRow, row1Box;
    Button btnPy, btnShift, btnPage, btnEn, btnComma, btnDot, btnSp, btnDel, btnEnter, btnVoice;
    Button btnBack1, btnBack2;
    final ArrayList<Button> gBar = new ArrayList<Button>();
    TextView tvPyStr;
    TextView tvMenuHint;
    TextView tvMenuHint2;              // v4.12.6：第二行灰提示（长按语音键可语音输入）
    LinearLayout pyHintBox;            // 两行提示的容器，一起显隐
    final ArrayList<Button> gBase = new ArrayList<Button>();
    final ArrayList<Button> gSym = new ArrayList<Button>();
    final ArrayList<Button> gQW = new ArrayList<Button>();
    final ArrayList<Button> gNum = new ArrayList<Button>();
    final ArrayList<Button> gSymPg = new ArrayList<Button>();
    final ArrayList<Button> gCand = new ArrayList<Button>();
    static volatile VoiceIME inst;
    static volatile boolean panelVisible = false;
    boolean accChecked = false;

    // ---------------- 生命周期 ----------------
    @Override
    public void onCreate() {
        Log.i(TAG, "onCreate");
        super.onCreate();
        // v4.10：英文联想的词库在后台线程加载，加载完才能出英文候选
        EnglishEngine.init(this);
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
        h.post(new Runnable() { public void run() { hideVoiceHud(); } });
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
        rootBox = root;
        voiceHudText = null;
        voiceHud = null;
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

        // 行一（v3.4 恢复原样）：空格 / 删除 / 回车 / 键盘 [+ v4.6 拼音开关]
        keys.clear();
        gBase.clear(); gSym.clear(); gQW.clear(); gNum.clear(); gSymPg.clear(); gCand.clear(); gBar.clear();
        LinearLayout row1 = row(c);
        row1Box = row1;
        row1.addView(mb(gBase, "空格", 26, new Runnable() { public void run() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.commitText(" ", 1);
        }}), lp());
        row1.addView(mb(gBase, "⌫ 删除", 26, new Runnable() { public void run() {
            doDelete();
        }}), lp());
        row1.addView(mb(gBase, "↵ 回车", 26, new Runnable() { public void run() {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            if (ic != null) ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
        }}), lp());
        btnPy = mb(gBase, "拼音", 26, new Runnable() { public void run() {
            setPyMode(PY_ABC);
        }});
        row1.addView(btnPy, lp());
        root.addView(row1);

        // 行二：14 个数字符号键（拼音层打开时整行隐藏，数字键让给拼音）
        symRow = row(c);
        String[] syms = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".", ":", "/", "-"};
        for (final String sym : syms) {
            symRow.addView(mb(gSym, sym, 30, new Runnable() { public void run() {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.commitText(sym, 1);
            }}), lp());
        }
        root.addView(symRow);

        // ---- v4.6 拼音层（默认隐藏；只新加这一块，上面的语音条与面板一行没改）----
        // 布局照标准 QWERTY 四行来：字母 10 / 9 / 大小写+7字母+删除 / 123 符 , 空格 。 中英 回车
        pyBox = new LinearLayout(c);
        pyBox.setOrientation(LinearLayout.VERTICAL);
        pyBox.setVisibility(View.GONE);

        pyBar = row(c);
        tvPyStr = new TextView(c);
        tvPyStr.setTextColor(Color.parseColor("#1B5E20"));
        tvPyStr.setTextSize(20);
        tvPyStr.setText("拼音：—");
        pyBar.addView(tvPyStr, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // v4.9.11：右上角灰色常驻说明，出候选时自动让位（否则拼音串一长会挤掉）
        // v4.12.6：改成上下两行（第二行是"长按语音键可语音输入"），两行一起显隐
        pyHintBox = new LinearLayout(c);
        pyHintBox.setOrientation(LinearLayout.VERTICAL);
        pyHintBox.setGravity(Gravity.RIGHT);
        tvMenuHint = new TextView(c);
        tvMenuHint.setTextColor(Color.parseColor("#8A8A8A"));
        tvMenuHint.setTextSize(15);
        tvMenuHint.setSingleLine(true);
        tvMenuHint.setText("按【菜单】可 「选择 / 复制 / 粘贴 」");
        tvMenuHint.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        pyHintBox.addView(tvMenuHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // v4.12.7：麦克风不再用 emoji（老字体可能没这个字），改成和蓝色"语音输入中"提示
        // 同一个自绘麦克风图标（VoiceHudMic），只是描边颜色跟这行灰字一致
        LinearLayout micLine = new LinearLayout(c);
        micLine.setOrientation(LinearLayout.HORIZONTAL);
        micLine.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        tvMenuHint2 = new TextView(c);
        tvMenuHint2.setTextColor(Color.parseColor("#8A8A8A"));
        tvMenuHint2.setTextSize(15);
        tvMenuHint2.setSingleLine(true);
        tvMenuHint2.setText("长按遥控器 ");
        tvMenuHint2.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        micLine.addView(tvMenuHint2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        VoiceHudMic micMini = new VoiceHudMic(this, Color.parseColor("#8A8A8A"));
        LinearLayout.LayoutParams mmlp = new LinearLayout.LayoutParams(dp(13), dp(17));
        mmlp.leftMargin = dp(1);
        mmlp.rightMargin = dp(5);
        micLine.addView(micMini, mmlp);
        TextView micTail = new TextView(c);
        micTail.setTextColor(Color.parseColor("#8A8A8A"));
        micTail.setTextSize(15);
        micTail.setSingleLine(true);
        micTail.setText(" 可语音输入");
        micTail.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        micLine.addView(micTail, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pyHintBox.addView(micLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pyBar.addView(pyHintBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // v4.7：拼音面板不再放「键盘」「拼」两个按钮，回语音面板走第二行末端的【语音】键
        // v4.9.7：黄色“拼音：xx 候选 N 个”提示行按用户要求重新显示
        pyBar.setVisibility(View.VISIBLE);
        pyBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams pybp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        pybp.setMargins(0, dp(2), 0, 0);
        pyBox.addView(pyBar, pybp);

        pyCandRow = fixedRow(c, 32);
        for (int i = 0; i < 8; i++) {
            final int ci = i;
            Button cb = mb(gCand, "", 28, new Runnable() { public void run() { commitCand(ci); }});
            cb.setVisibility(View.GONE);
            pyCandRow.addView(cb, lp());
        }
        pyCandRow.setVisibility(View.GONE);
        // v4.9.5：提示胶囊和候选行叠在同一个框里（FrameLayout），提示出现时铺满这一格、
        // 候选暂时让位。窗高一格不变，老固件不会因为改窗大小把提示弄丢。
        FrameLayout candWrap = new FrameLayout(c);
        candWrap.addView(pyCandRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout hud = new LinearLayout(c);
        hud.setOrientation(LinearLayout.HORIZONTAL);
        hud.setGravity(Gravity.CENTER);
        hud.setPadding(dp(14), 0, dp(26), 0);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setCornerRadius(dp(22));
        hbg.setColor(Color.parseColor("#E61E5FD0"));
        hud.setBackground(hbg);
        VoiceHudMic hmic = new VoiceHudMic(this);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(20), dp(26));
        mlp.rightMargin = dp(10);
        hud.addView(hmic, mlp);
        voiceHudText = new TextView(c);
        voiceHudText.setText("语音输入中.");
        voiceHudText.setTextColor(Color.WHITE);
        voiceHudText.setTypeface(Typeface.DEFAULT_BOLD);
        voiceHudText.setTextSize(19);
        voiceHudText.setSingleLine(true);
        hud.addView(voiceHudText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hfp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hfp.gravity = Gravity.CENTER;
        candWrap.addView(hud, hfp);
        voiceHud = hud;

        LinearLayout.LayoutParams cwp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        cwp.setMargins(0, dp(2), 0, 0);
        pyBox.addView(candWrap, cwp);

        // ---------- 字母页 ----------
        pyQWBox = new LinearLayout(c);
        pyQWBox.setOrientation(LinearLayout.VERTICAL);

        LinearLayout q1 = fixedRow(c, 38);
        for (final String ch : new String[]{"q","w","e","r","t","y","u","i","o","p"})
            addFlex(q1, letterKey(ch), 1f, 10f, 10);
        addRow(pyQWBox, q1, 38);

        LinearLayout q2 = fixedRow(c, 38);
        addFlex(q2, spacer(c), 0.5f, 10f, 11);
        for (final String ch : new String[]{"a","s","d","f","g","h","j","k","l"})
            addFlex(q2, letterKey(ch), 1f, 10f, 11);
        // v4.9：语音键挪到最底一行末端，这里恢复原来的右空位
        addFlex(q2, spacer(c), 0.5f, 10f, 11);
        addRow(pyQWBox, q2, 38);

        LinearLayout q3 = fixedRow(c, 38);
        btnShift = mb(gQW, "小写", 21, new Runnable() { public void run() { toggleShift(); }});
        addFlex(q3, btnShift, 1.5f, 10f, 9);
        for (final String ch : new String[]{"z","x","c","v","b","n","m"})
            addFlex(q3, letterKey(ch), 1f, 10f, 9);
        btnDel = mb(gQW, "删除", 21, new Runnable() { public void run() { doDelete(); }});
        addFlex(q3, btnDel, 1.5f, 10f, 9);
        addRow(pyQWBox, q3, 38);

        LinearLayout q4 = fixedRow(c, 38);
        btnPage = mb(gQW, "123", 20, new Runnable() { public void run() { setPyPage(1); }});
        addFlex(q4, btnPage, 1f, 9.2f, 8);
        addFlex(q4, mb(gQW, "符", 20, new Runnable() { public void run() { setPyPage(2); }}), 1f, 9.2f, 8);
        btnComma = mb(gQW, "，", 23, new Runnable() { public void run() { commitPunct(pyEn ? "," : "，"); }});
        addFlex(q4, btnComma, 0.8f, 9.2f, 8);
        btnSp = mb(gQW, "空格", 20, new Runnable() { public void run() { commitSpace(); }});
        addFlex(q4, btnSp, 1.8f, 9.2f, 8);       // v4.9：空格从 3.2 缩到 1.8，让出位置给【语音】
        btnDot = mb(gQW, "。", 23, new Runnable() { public void run() { commitPunct(pyEn ? "." : "。"); }});
        addFlex(q4, btnDot, 0.8f, 9.2f, 8);
        btnEn = mb(gQW, "中", 20, new Runnable() { public void run() { toggleLang(); }});
        addFlex(q4, btnEn, 1f, 9.2f, 8);
        btnEnter = mb(gQW, "回车", 20, new Runnable() { public void run() { doEnter(); }});
        addFlex(q4, btnEnter, 1.2f, 9.2f, 8);
        // v4.9：最底一行末端的大号【语音】键（一键切回纯语音面板）
        btnVoice = mb(gQW, "语音", 26, new Runnable() { public void run() {
            setPyMode(PY_OFF);
        }});
        addFlex(q4, btnVoice, 1.6f, 9.2f, 8);
        addRow(pyQWBox, q4, 38);
        pyBox.addView(pyQWBox);

        // ---------- 数字页 ----------
        pyNumBox = new LinearLayout(c);
        pyNumBox.setOrientation(LinearLayout.VERTICAL);
        String[][] numRows = {
                {"1","2","3","4","5","6","7","8","9","0"},
                {"-","+","=","/",":",";","(",")","￥","@"},
                {"ABC",",","？","!","#","%","&","*","（","）"}};
        for (int ri = 0; ri < numRows.length; ri++) {
            LinearLayout r = fixedRow(c, 38);
            float sum = 0;
            for (String lab : numRows[ri]) sum += lab.equals("ABC") ? 1.2f : 1f;
            if (ri == 2) sum += 1.4f;
            int n = numRows[ri].length + (ri == 2 ? 1 : 0);
            for (final String lab : numRows[ri]) {
                if (lab.equals("ABC")) addFlex(r, mb(gNum, "ABC", 18, new Runnable() { public void run() { setPyPage(0); }}), 1.2f, sum, n);
                else addFlex(r, mb(gNum, lab, 20, new Runnable() { public void run() { commitCh(lab); }}), 1f, sum, n);
            }
            if (ri == 2) addFlex(r, mb(gNum, "删除", 18, new Runnable() { public void run() { doDelete(); }}), 1.4f, sum, n);
            addRow(pyNumBox, r, 38);
        }
        pyBox.addView(pyNumBox);

        // ---------- 符号页 ----------
        pySymBox = new LinearLayout(c);
        pySymBox.setOrientation(LinearLayout.VERTICAL);
        String[][] symRows = {
                {"，","。","？","！","：","；","、","“","”","…"},
                {"《","》","（","）","—","·","％","～","【","】"},
                {"ABC","‘","’","¥","^","_","|","\\","<",">"}};
        for (int ri = 0; ri < symRows.length; ri++) {
            LinearLayout r = fixedRow(c, 38);
            float sum = 0;
            for (String lab : symRows[ri]) sum += lab.equals("ABC") ? 1.2f : 1f;
            if (ri == 2) sum += 1.4f;
            int n = symRows[ri].length + (ri == 2 ? 1 : 0);
            for (final String lab : symRows[ri]) {
                if (lab.equals("ABC")) addFlex(r, mb(gSymPg, "ABC", 18, new Runnable() { public void run() { setPyPage(0); }}), 1.2f, sum, n);
                else addFlex(r, mb(gSymPg, lab, 20, new Runnable() { public void run() { commitCh(lab); }}), 1f, sum, n);
            }
            if (ri == 2) addFlex(r, mb(gSymPg, "删除", 18, new Runnable() { public void run() { doDelete(); }}), 1.4f, sum, n);
            addRow(pySymBox, r, 38);
        }
        pyBox.addView(pySymBox);
        root.addView(pyBox);

        root.setMinimumHeight(dp(200));
        Log.i(TAG, "pyQW rows=" + pyQWBox.getChildCount() + " q3kids=" + ((LinearLayout) pyQWBox.getChildAt(2)).getChildCount()
                + " q4kids=" + ((LinearLayout) pyQWBox.getChildAt(3)).getChildCount()
                + " density=" + getResources().getDisplayMetrics().density);
        // 上次的拼音模式记着（默认关：一进来就是纯语音，和 v4.5 一样）
        int pm = getSharedPreferences(SP, MODE_PRIVATE).getInt(SEC_PY, PY_OFF);
        if (pm != PY_OFF) {
            pyMode = pm;
            boolean okPy = PinyinEngine.init(this);
            Log.i(TAG, "恢复拼音模式=" + pm + " 引擎=" + PinyinEngine.status());
            if (!okPy) pyMode = PY_OFF;
        }
        applyViews();
        applyKeys();
        selectKey(0);
        Log.i(TAG, "buildPanel ok, 按键数=" + keys.size() + " pyMode=" + pyMode);
        startWorker();
        return root;
    }

    int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }


    /** 固定行高的键盘行：绕开 WRAP_CONTENT 测量异常（极米 4.3 上第 3/4 行曾被量成 0 高） */
    LinearLayout fixedRow(Context c, int h) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(h));
        p.setMargins(0, dp(2), 0, 0);
        l.setLayoutParams(p);
        return l;
    }

    void addRow(LinearLayout parent, LinearLayout r, int h) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(h));
        p.setMargins(0, dp(2), 0, 0);
        parent.addView(r, p);
    }

    LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(2), 0, 0);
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
            public void onClick(View v) { focusOn((Button) v); action.run(); }
        });
        keys.add(b);
        b.setFocusable(false);
        return b;
    }

    // ================= v4.6 拼音层（并联新增，默认关） =================
    /** 老系统的 Button 默认背景是 9-patch，content insets 会把文字挤出格子中心（字母画在格子右边），
     *  换成自绘圆角背景后文字必然居中，焦点态给蓝底，遥控上看得很清楚。 */
    void styleBtn(Button b) {
        try {
            android.graphics.drawable.StateListDrawable sd = new android.graphics.drawable.StateListDrawable();
            sd.addState(new int[]{android.R.attr.state_focused}, roundBg(0xFF2F6FDE));
            sd.addState(new int[]{}, roundBg(0xFF3C3C3C));
            b.setBackgroundDrawable(sd);
        } catch (Throwable ig) { }
        b.setGravity(android.view.Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(0, 0, 0, 0);
    }

    /** v4.12.6：第二行提示的文字。老系统字体不一定有 🎤（U+1F3A4），
     *  这里先量一下宽度：缺字时会跟"必然没有的字"(U+E000) 一样宽，那就退回文字写法，绝不让它显示成方块。 */
    String micHintText() {
        String mic = "";
        try {
            android.graphics.Paint p = new android.graphics.Paint();
            p.setTextSize(40);
            float wMic = p.measureText("\uD83C\uDFA4");
            float wTofu = p.measureText("\uE000");
            if (wMic > 0f && Math.abs(wMic - wTofu) > 0.5f) mic = "\uD83C\uDFA4 ";
        } catch (Throwable ig) { }
        if (mic.length() > 0) return "长按遥控器 " + mic + "可语音输入";
        return "长按遥控器【语音键】 可语音输入";
    }

    android.graphics.drawable.GradientDrawable roundBg(int color) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(10));
        return g;
    }

    /** 建按钮但不进 keys，先归到某个组，切换模式时由 applyKeys() 重建导航表。 */
    Button mb(final ArrayList<Button> g, String label, int sp, final Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(sp);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setFocusableInTouchMode(true);
        b.setMinHeight(dp(46));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { focusOn((Button) v); action.run(); }
        });
        b.setFocusable(false);
        styleBtn(b);
        if (g != null) g.add(b);
        return b;
    }

    View spacer(Context c) {
        View v = new View(c);
        return v;
    }

    void addW(LinearLayout r, View v, float w) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, w);
        p.setMargins(dp(2), 0, dp(2), 0);
        r.addView(v, p);
    }

    /** 固定像素宽度加子 View：老系统上 weight 会让绘制区和点击区错位（字母画在格子右边），
     *  这里按屏宽直接算好每格像素宽，绘制和点击必然一致。 */
    void addFlex(LinearLayout r, View v, float w, float sum, int n) {
        // 注意：rootBox 左右各有 PADX 的内边距，键盘行只能用到 widthPixels - 2*PADX
        int sw = getResources().getDisplayMetrics().widthPixels - PADX * 2;
        int gap = dp(2);
        int avail = sw - gap * 2 * n;
        if (avail <= n) avail = sw;
        int px = (int) (avail * w / sum);
        if (px < dp(18)) px = dp(18);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(px,
                ViewGroup.LayoutParams.MATCH_PARENT);
        p.setMargins(gap, 0, gap, 0);
        r.addView(v, p);
    }

    /** 26 个字母键，点一下按当前中英/大小写处理 */
    Button letterKey(final String lower) {
        return mb(gQW, upperOf(lower), 28, new Runnable() { public void run() {
            if (pyEn) enAddLetter(upperOf(lower));
            else addPyLetter(lower);
        }});
    }

    String upperOf(String lower) {
        return pyUpper ? lower.toUpperCase() : lower;
    }

    void toggleShift() {
        pyUpper = !pyUpper;
        if (btnShift != null) btnShift.setText(pyUpper ? "大写" : "小写");
        for (int i = 0; i < gQW.size(); i++) {
            String t = gQW.get(i).getText().toString();
            if (t.length() == 1 && Character.isLetter(t.charAt(0))) {
                gQW.get(i).setText(pyUpper ? t.toUpperCase() : t.toLowerCase());
            }
        }
        setStatus(pyUpper ? "大写（只对这一下有效，打完自动回小写）" : "小写");
    }

    void toggleLang() {
        pyEn = !pyEn;
        enWord.setLength(0);
        lastWasSpace = false;
        lastWord1 = "";
        lastWord2 = "";
        if (btnEn != null) btnEn.setText(pyEn ? "英" : "中");
        pyBuf.setLength(0);
        if (btnComma != null) btnComma.setText(pyEn ? "," : "，");
        if (btnDot != null) btnDot.setText(pyEn ? "." : "。");
        refreshCand();
        setStatus(pyEn ? "英文：字母直接上屏，不打拼音候选" : "中文：打字母出拼音候选");
    }

    void setPyPage(int pg) {
        pyPage = pg;
        applyViews();
        applyKeys();
        selectKey(0);
        if (pg == 0) setStatus("字母页");
        else if (pg == 1) setStatus("数字页，按【ABC】回字母");
        else setStatus("符号页，按【ABC】回字母");
    }

    /** v4.10：英文候选的形态（跟当前大小写开关、以及是否句首一致）
     *  v4.11：短语只大写首字母；缩写展开（带 ' 的 I'm 之类）原样照上屏 */
    String enShape(String w) {
        if (w == null || w.length() == 0) return w;
        if (w.indexOf('\'') >= 0) return w;
        boolean phrase = w.indexOf(' ') > 0;
        if (pyUpper) {
            if (phrase) return Character.toUpperCase(w.charAt(0)) + w.substring(1);
            return w.toUpperCase();
        }
        if (enWord.length() > 0 && Character.isUpperCase(enWord.charAt(0))) {
            return Character.toUpperCase(w.charAt(0)) + w.substring(1);
        }
        return w;
    }

    /** v4.11：记住上屏的词，给下一词预测当上下文 */
    void pushWord(String word) {
        if (word == null) return;
        String w = word.trim().toLowerCase();
        int sp = w.lastIndexOf(' ');
        if (sp >= 0) w = w.substring(sp + 1);
        if (w.length() == 0) return;
        String prev = lastWord1;
        if (w.equals(lastWord1)) return;   // 同一个词连打（如 "very very"）不重复推上下文
        lastWord2 = lastWord1;
        lastWord1 = w;
        if (prev != null && prev.length() > 0) EnglishEngine.learnPair(prev, w);
    }

    /** v4.11：当前上下文（最近一个词；有前一个词时给两词上下文，能命中短语表） */
    String enContext() {
        String a = lastWord1;
        String b = lastWord2;
        if (a == null) a = "";
        if (b == null || b.length() == 0) return a;
        return b + " " + a;
    }

    /** v4.11：英文打一个字母 —— 字母照旧直上屏，同时记进 enWord 用于联想 */
    void enAddLetter(String ch) {
        if (ch == null || ch.length() == 0) return;
        enWord.append(ch);
        lastWasSpace = false;
        commitCh(ch, true);
        refreshCand();
    }

    /** v4.11：一个英文词打完（空格/标点/回车/数字）时，记住它 */
    void enEndWord() {
        if (!pyEn) return;
        String w = enWord.toString().toLowerCase();
        if (w.length() > 0) {
            if (w.length() >= 3) EnglishEngine.learn(w);
            pushWord(w);
        }
        enWord.setLength(0);
    }

    /** v4.11：空格键 —— 英文双击空格变「. 」 */
    void commitSpace() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        long now = System.currentTimeMillis();
        if (pyEn && enWord.length() == 0 && lastWasSpace && (now - lastSpaceAt) < 3000L) {
            boolean ok = false;
            try { ok = ic.deleteSurroundingText(1, 0); } catch (Throwable ig) { ok = false; }
            if (!ok) {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
            }
            ic.commitText(". ", 1);
            lastWasSpace = false;
            lastWord1 = "";
            lastWord2 = "";
            setStatus("双空格 → “. ”");
            refreshCand();
            return;
        }
        if (pyEn) enEndWord();
        ic.commitText(" ", 1);
        lastWasSpace = pyEn;
        lastSpaceAt = now;
        if (pyBuf.length() > 0) {
            pyBuf.setLength(0);
            PinyinEngine.reset();
        }
        refreshCand();
    }

    /** v4.11：标点键 —— 英文态自动补一个空格，下一个词直接接着打 */
    void commitPunct(String p) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || p == null || p.length() == 0) return;
        if (pyEn) {
            enEndWord();
            ic.commitText(p + " ", 1);
            lastWasSpace = false;   // 自动补的空格不算“按了空格键”，不让它被双空格逻辑吃掉
            lastSpaceAt = System.currentTimeMillis();
            if (pyBuf.length() > 0) {
                pyBuf.setLength(0);
                PinyinEngine.reset();
            }
            setStatus("上屏：" + p + " （已自动补空格）");
        } else {
            ic.commitText(p, 1);
            lastWasSpace = false;
            if (pyBuf.length() > 0) {
                pyBuf.setLength(0);
                PinyinEngine.reset();
            }
        }
        refreshCand();
    }

    /**
     * v4.10：点英文候选 —— 把已上屏的那几个字母删掉，换成候选词，再自动补一个空格。
     * 删除用 KEYCODE_DEL 逐字发，比 deleteSurroundingText 在老 App 上更可靠。
     */
    void commitEnCand(int i) {
        if (i < 0 || i >= pyCands.length) return;
        String w = pyCands[i];
        if (w == null || w.length() == 0) return;
        String shaped = enShape(w);
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        int n = enWord.length();
        boolean okDel = false;
        try { okDel = (n > 0) ? ic.deleteSurroundingText(n, 0) : true; } catch (Throwable ig) { okDel = false; }
        if (!okDel) {
            // 少数老 App 不认 deleteSurroundingText，退回逐字发删除键
            for (int k = 0; k < n; k++) {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
                try { Thread.sleep(45); } catch (Throwable ig) { }
            }
        }
        ic.commitText(shaped + " ", 1);
        if (w.indexOf(' ') < 0) EnglishEngine.learn(w);
        pushWord(w);                       // v4.11：记上下文，顺便学搭配
        enWord.setLength(0);
        lastWasSpace = false;   // 候选自带空格，别和双空格逻辑打架
        lastSpaceAt = System.currentTimeMillis();
        setStatus("上屏：" + shaped + " ");
        refreshCand();
    }

    void commitCh(String ch) { commitCh(ch, false); }

    void commitCh(String ch, boolean keepBuf) {
        // v4.10：英文态，非字母字符代表一个英文词结束，先把它记进用户词表
        if (!keepBuf && pyEn && ch != null && ch.length() > 0) {
            char c0 = ch.charAt(0);
            if (!(c0 >= 'a' && c0 <= 'z') && !(c0 >= 'A' && c0 <= 'Z')) enEndWord();
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText(ch, 1);
        if (!keepBuf) {
            // 打了标点/数字，说明这句拼音到此为止
            if (pyBuf.length() > 0) {
                pyBuf.setLength(0);
                PinyinEngine.reset();
                refreshCand();
            }
        }
    }

    void doEnter() {
        if (pyEn) enEndWord();   // v4.10：回车也算一个英文词结束
        lastWasSpace = false;
        lastWord1 = "";          // v4.11：换行后下一句重新开始，不再预测上一句的词
        lastWord2 = "";
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            if (pyBuf.length() > 0) { pyBuf.setLength(0); refreshCand(); }
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
        }
    }

    void togglePy() {
        setPyMode(pyMode == PY_OFF ? PY_ABC : PY_OFF);
    }

    void setPyMode(int m) {
        String fail = null;
        if (m != PY_OFF && !PinyinEngine.init(this)) {
            fail = "拼音引擎没起来：" + PinyinEngine.status();
            m = PY_OFF;
        }
        Log.i(TAG, "setPyMode m=" + m + " eng=" + PinyinEngine.status());
        pyMode = m;
        pyPage = 0;
        pyBuf.setLength(0);
        enWord.setLength(0);
        lastWasSpace = false;
        lastWord1 = "";
        lastWord2 = "";
        pyCands = new String[0];
        pyIdx = 0;
        getSharedPreferences(SP, MODE_PRIVATE).edit().putInt(SEC_PY, m).commit();
        applyViews();
        applyKeys();
        selectKey(0);
        if (fail != null) setStatus(fail);
        else if (m == PY_ABC) setStatus("拼音面板：方向键挑字母、OK 输入；↑ 到候选行；语音键照旧可说话");
        else setStatus("已回到语音面板");
    }

    /** 视图可见性 + 开关标签 */
    void applyViews() {
        if (symRow == null || pyBox == null) return;
        boolean off = (pyMode == PY_OFF);
        // v4.7 两态互斥：语音面板（状态行 / 电平条 / 结果行 / 第一行 / 数字符号行）整块收起，
        // 拼音面板独占窗口；回语音面板走拼音面板第二行末端的【语音】键。
        if (tvStatus != null) tvStatus.setVisibility(off ? View.VISIBLE : View.GONE);
        if (bar != null) bar.setVisibility(off ? View.VISIBLE : View.GONE);
        if (tvResult != null) tvResult.setVisibility(off ? View.VISIBLE : View.GONE);
        symRow.setVisibility(off ? View.VISIBLE : View.GONE);
        pyBox.setVisibility(off ? View.GONE : View.VISIBLE);
        if (row1Box != null) row1Box.setVisibility(off ? View.VISIBLE : View.GONE);
        if (pyQWBox != null) pyQWBox.setVisibility(pyPage == 0 ? View.VISIBLE : View.GONE);
        if (pyNumBox != null) pyNumBox.setVisibility(pyPage == 1 ? View.VISIBLE : View.GONE);
        if (pySymBox != null) pySymBox.setVisibility(pyPage == 2 ? View.VISIBLE : View.GONE);
        if (btnPy != null) btnPy.setText("拼音");
        if (btnEn != null) btnEn.setText(pyEn ? "英" : "中");
        if (btnShift != null) btnShift.setText(pyUpper ? "大写" : "小写");
        if (btnComma != null) btnComma.setText(pyEn ? "," : "，");
        if (btnDot != null) btnDot.setText(pyEn ? "." : "。");
        if (rootBox != null) rootBox.setPadding(PADX, off ? dp(12) : dp(4), PADX, off ? dp(12) : dp(4));
        // 拼音态把语音那三行收掉后腾出了屏高，字母键统一放大一点，遥控焦点更好认
        int mh = dp(off ? 52 : 38);
        for (int i = 0; i < gQW.size(); i++) gQW.get(i).setMinHeight(mh);
        for (int i = 0; i < gNum.size(); i++) gNum.get(i).setMinHeight(mh);
        for (int i = 0; i < gSymPg.size(); i++) gSymPg.get(i).setMinHeight(mh);
        for (int i = 0; i < gCand.size(); i++) gCand.get(i).setMinHeight(dp(off ? 52 : 30));
        if (!off) {
            for (int i = 0; i < gQW.size(); i++) gQW.get(i).setPadding(0, 0, 0, 0);
            for (int i = 0; i < gNum.size(); i++) gNum.get(i).setPadding(0, 0, 0, 0);
            for (int i = 0; i < gSymPg.size(); i++) gSymPg.get(i).setPadding(0, 0, 0, 0);
        }
        for (int i = 0; i < gBar.size(); i++) gBar.get(i).setMinHeight(dp(off ? 52 : 34));
        if (tvPyStr != null) tvPyStr.setTextSize(20);
        applyTheme();
        refreshCandInner();
    }

    // ---------------- v4.9 主题（语音面板黑底 / 拼音面板白底）----------------
    boolean lightTheme() { return pyMode != PY_OFF; }
    int panelBgColor() { return lightTheme() ? Color.parseColor("#FFFFFF") : Color.parseColor("#0E0E12"); }
    int keyBgNormal() { return lightTheme() ? Color.parseColor("#E6E6EC") : Color.parseColor("#3C3C3C"); }
    int keyBgFocus()  { return Color.parseColor("#2E7D32"); }
    int keyTextColor() { return lightTheme() ? Color.parseColor("#1B1B20") : Color.WHITE; }

    void themeBtn(Button b) {
        if (b == null) return;
        try {
            android.graphics.drawable.StateListDrawable sd = new android.graphics.drawable.StateListDrawable();
            if (b == btnVoice) {
                // v4.9.11：【语音】键蓝底白字，遥控上一眼能找到
                sd.addState(new int[]{android.R.attr.state_selected}, roundBg(0xFF0D47A1));
                sd.addState(new int[]{android.R.attr.state_focused}, roundBg(0xFF0D47A1));
                sd.addState(new int[]{}, roundBg(0xFF1565C0));
            } else if (b == btnPy) {
                // v4.12.5：【拼音】键改成蓝底白字（和【语音】键同一套蓝，一眼配对）
                // 选中/聚焦再多压一层深蓝，遥控上仍看得出高亮在哪
                sd.addState(new int[]{android.R.attr.state_selected}, roundBg(0xFF0D47A1));
                sd.addState(new int[]{android.R.attr.state_focused}, roundBg(0xFF0D47A1));
                sd.addState(new int[]{}, roundBg(0xFF1565C0));
            } else {
                sd.addState(new int[]{android.R.attr.state_selected}, roundBg(keyBgFocus()));
                sd.addState(new int[]{android.R.attr.state_focused}, roundBg(keyBgFocus()));
                sd.addState(new int[]{}, roundBg(keyBgNormal()));
            }
            b.setBackgroundDrawable(sd);
        } catch (Throwable ig) { }
        if (b == btnVoice) b.setTextColor(Color.WHITE);
        else if (b == btnPy) b.setTextColor(Color.WHITE);
        else b.setTextColor(keyTextColor());
    }

    /** 按当前主题给所有面板按键换色（拼音态白底黑字，语音态黑底白字） */
    void applyTheme() {
        if (rootBox != null) rootBox.setBackgroundColor(panelBgColor());
        themeGroup(gBase); themeGroup(gSym); themeGroup(gQW);
        themeGroup(gNum); themeGroup(gSymPg); themeGroup(gCand); themeGroup(gBar);
    }

    void themeGroup(java.util.ArrayList<Button> g) {
        if (g == null) return;
        for (int i = 0; i < g.size(); i++) themeBtn(g.get(i));
    }

    /** 按当前模式重建方向键导航表（keys），语音/编辑链路不受影响 */
    void applyKeys() {
        keys.clear();
        // v4.8：焦点表只收当前真正可见的按键
        // （拼音态下第一行“空格/删除/回车/拼音”整行是收起的，以前还留在表里，
        //   按实体↓/↑ 焦点会在看不见的键上游走，反馈成空格、删除、回车，这里彻底剔除）
        if (pyMode == PY_OFF) {
            keys.addAll(gBase);
            keys.addAll(gSym);
        } else {
            int shown = Math.min(pyCands.length, gCand.size());
            for (int i = 0; i < shown; i++) keys.add(gCand.get(i));
            if (pyPage == 0) keys.addAll(gQW);
            else if (pyPage == 1) keys.addAll(gNum);
            else keys.addAll(gSymPg);
        }
        // v4.12.3：重建表之后按"按钮"重新解出下标，并且立刻重刷一次高亮，
        // 这样候选带出现/消失时焦点不会留在旧键上，也不会出现"按了没反应"的第一下空键。
        sel = (selBtn == null) ? -1 : keys.indexOf(selBtn);
        if (sel < 0) {
            sel = 0;
            java.util.ArrayList<java.util.ArrayList<Button>> rows = keyGrid();
            for (int i = 0; i < rows.size() && !rows.get(i).isEmpty(); i++) {
                int k = keys.indexOf(rows.get(i).get(0));
                if (k >= 0) { sel = k; break; }
            }
            if (!keys.isEmpty()) selBtn = keys.get(sel);
        }
        updateVisuals();
    }

    void refreshCandInner() {
        if (pyBox == null) return;
        String py = pyBuf.toString();
        if (pyMode != PY_OFF && pyEn) {
            // v4.10：英文态用它自己的前缀补全，中文拼音引擎完全不参与
            // v4.11：一个词都没在打的时候，改为「下一词预测」（上下文来自刚落屏的词）
            int cap = gCand.size();
            if (enWord.length() == 0) {
                String ctx = enContext();
                String[] ps = (ctx.length() == 0) ? null : EnglishEngine.predict(ctx, cap);
                pyCands = (ps == null) ? new String[0] : ps;
            } else {
                String[] cs = EnglishEngine.prefix(enWord.toString(), cap);
                pyCands = (cs == null) ? new String[0] : cs;
            }
        } else if (pyMode != PY_OFF && !pyEn && py.length() > 0 && PinyinEngine.ready()) {
            String[] cs = PinyinEngine.candidates(py, gCand.size());
            pyCands = (cs == null) ? new String[0] : cs;
        } else {
            pyCands = new String[0];
        }
        if (pyIdx >= pyCands.length) pyIdx = 0;
        int shown = 0;
        for (int i = 0; i < gCand.size(); i++) {
            Button b = gCand.get(i);
            if (i < pyCands.length && pyCands[i] != null && pyCands[i].length() > 0) {
                String ct = pyEn ? enShape(pyCands[i]) : pyCands[i];
                b.setText(ct);
                if (pyEn) b.setTextSize(ct.length() > 9 ? 19 : 28);   // v4.11：长短语自动缩字号
                b.setVisibility(View.VISIBLE);
                shown++;
            } else {
                b.setVisibility(View.INVISIBLE);
            }
        }
        // v4.9：候选行永远占位，没候选时把按钮设 INVISIBLE 而不是整行 GONE，
        // 这样输入框上方的输入法高度恒定，不会出现“选完字键盘上下伸缩”的抖动。
        if (pyCandRow != null) pyCandRow.setVisibility(View.VISIBLE);
        if (voiceHudOn) {
            for (int i = 0; i < gCand.size(); i++) gCand.get(i).setVisibility(View.INVISIBLE);
            if (voiceHud != null) voiceHud.setVisibility(View.VISIBLE);
        }
        if (pyHintBox != null) {
            pyHintBox.setVisibility(pyCands.length > 0 ? View.GONE : View.VISIBLE);
        }
        if (tvPyStr != null && pyMode != PY_OFF) {
            if (pyEn) {
                if (enWord.length() == 0) {
                    if (pyCands.length > 0) {
                        tvPyStr.setText("英文 · 下一词（接着 " + lastWord1 + "）：" + pyCands.length + " 个");
                    } else {
                        tvPyStr.setText("英文 · " + (pyUpper ? "大写" : "小写")
                                + "　双击空格出「. 」");
                    }
                } else {
                    String ex = EnglishEngine.abbr(enWord.toString());
                    tvPyStr.setText("英文：" + enWord.toString() + "   候选 " + pyCands.length + " 个"
                            + (ex != null ? "　缩写→" + ex : ""));
                }
            }
            else if (py.length() == 0) tvPyStr.setText("拼音：—");
            else tvPyStr.setText("拼音：" + py + "   候选 " + pyCands.length + " 个");
        }
        if (rootBox != null) rootBox.setBackgroundColor(panelBgColor());
    }

    void refreshCand() {
        refreshCandInner();
        applyKeys();
    }

    void commitCand(int i) {
        if (i < 0 || i >= pyCands.length) return;
        String w = pyCands[i];
        if (w == null || w.length() == 0) return;
        if (pyMode != PY_OFF && pyEn) { commitEnCand(i); return; }
        int before = PinyinEngine.fixedLen();
        PinyinEngine.choose(i);                 // 交给引擎推进状态，返回值不可靠，不用它
        int after = PinyinEngine.fixedLen();
        // 一条中文词一个字一个音节，按候选字数从拼音串开头切掉对应音节最可靠
        int used = SylTable.cutLen(pyBuf.toString(), w.length());
        if (used <= 0 && before >= 0 && after > before) used = after - before;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText(w, 1);
        if (used > 0 && used <= pyBuf.length()) pyBuf.delete(0, used);
        else pyBuf.setLength(0);
        PinyinEngine.reset();
        setStatus("上屏：" + w + (pyBuf.length() > 0 ? "（还剩 " + pyBuf.toString() + "）" : ""));
        refreshCand();
    }

    void addPyLetter(String ch) {
        if (pyMode == PY_OFF) return;
        if (pyBuf.length() >= 24) { setStatus("拼音串太长了，先上屏"); return; }
        pyBuf.append(ch);
        // 打完一个字母顺便回小写（和手机键盘一样）
        if (pyUpper) {
            pyUpper = false;
            if (btnShift != null) btnShift.setText("小写");
            for (int i = 0; i < gQW.size(); i++) {
                String t = gQW.get(i).getText().toString();
                if (t.length() == 1 && Character.isLetter(t.charAt(0))) gQW.get(i).setText(t.toLowerCase());
            }
        }
        refreshCand();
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
    /** 自己和所有祖先都 VISIBLE 才算"真的看得见"（老系统 getVisibility 只报自己那一层） */
    boolean effVisible(View v) {
        if (v == null) return false;
        View p = v;
        while (p != null) {
            if (p.getVisibility() != View.VISIBLE) return false;
            ViewParent vp = p.getParent();
            p = (vp instanceof View) ? (View) vp : null;
        }
        return true;
    }

    /** 面板上所有按键统一刷一次高亮态：只有 selBtn 是绿底白字，其他回到常态 */
    void updateVisuals() {
        java.util.ArrayList<Button> all = new java.util.ArrayList<Button>();
        all.addAll(gBase); all.addAll(gSym); all.addAll(gQW);
        all.addAll(gNum); all.addAll(gSymPg); all.addAll(gCand); all.addAll(gBar);
        for (int i = 0; i < all.size(); i++) {
            Button b = all.get(i);
            boolean on = (b == selBtn);
            try { b.setSelected(on); } catch (Throwable ig) { }
            if (b == btnVoice) b.setTextColor(Color.WHITE);
            else if (b == btnPy) b.setTextColor(Color.WHITE);
            else b.setTextColor(on ? Color.WHITE : keyTextColor());
        }
    }

    void selectKey(int i) {
        int n = keys.size();
        if (n == 0) return;
        sel = ((i % n) + n) % n;
        selBtn = keys.get(sel);
        updateVisuals();
    }

    /** 手指/遥控点某个键时，高亮也跟着落到它身上，跟遥控方向键走的结果一致 */
    void focusOn(Button b) {
        if (b == null) return;
        int k = keys.indexOf(b);
        if (k < 0) return;
        sel = k;
        selBtn = b;
        updateVisuals();
    }

    /**
     * 上下键：跳到上一行 / 下一行里"横向位置最接近"的那个按钮（按列对齐），
     * 而不是像以前那样当左右键用（一行一行地顺序挪）。
     */
    /**
     * v4.12.2：把当前可见按键整理成「网格」——父容器就是一行，行内按 x 排、行间按 y 排。
     * 以前靠按钮像素坐标算最近行，一旦候选带出现/消失把行距挤到比"半个按钮高"还小，
     * 就会出现：↑ 从第三行 c 跳到第一行 t、↓ 第一下不动第二下才走、删除按 → 跳到下一行回车。
     * 改成结构化分行后就与像素无关了。
     */
    java.util.ArrayList<java.util.ArrayList<Button>> keyGrid() {
        java.util.ArrayList<java.util.ArrayList<Button>> rows =
                new java.util.ArrayList<java.util.ArrayList<Button>>();
        java.util.ArrayList<ViewGroup> groups = new java.util.ArrayList<ViewGroup>();
        java.util.HashMap<ViewGroup, java.util.ArrayList<Button>> map =
                new java.util.HashMap<ViewGroup, java.util.ArrayList<Button>>();
        for (int i = 0; i < keys.size(); i++) {
            Button b = keys.get(i);
            if (b == null || !effVisible(b)) continue;
            if (b.getWidth() <= 0 || b.getHeight() <= 0) continue;
            ViewParent vp = b.getParent();
            if (!(vp instanceof ViewGroup)) continue;
            ViewGroup g = (ViewGroup) vp;
            java.util.ArrayList<Button> l = map.get(g);
            if (l == null) {
                l = new java.util.ArrayList<Button>();
                map.put(g, l);
                groups.add(g);
            }
            l.add(b);
        }
        // 行内按 x 排
        for (int i = 0; i < groups.size(); i++) {
            final java.util.ArrayList<Button> l = map.get(groups.get(i));
            java.util.Collections.sort(l, new java.util.Comparator<Button>() {
                public int compare(Button x, Button y) {
                    int[] a = new int[2];
                    int[] b2 = new int[2];
                    x.getLocationInWindow(a);
                    y.getLocationInWindow(b2);
                    return a[0] - b2[0];
                }
            });
        }
        // 行间按 y 排
        for (int i = 0; i + 1 < groups.size(); i++) {
            for (int j = 0; j + 1 < groups.size() - i; j++) {
                int[] a1 = new int[2];
                int[] a2 = new int[2];
                groups.get(j).getLocationInWindow(a1);
                groups.get(j + 1).getLocationInWindow(a2);
                if (a1[1] > a2[1]) {
                    ViewGroup t = groups.get(j);
                    groups.set(j, groups.get(j + 1));
                    groups.set(j + 1, t);
                }
            }
        }
        for (int i = 0; i < groups.size(); i++) rows.add(map.get(groups.get(i)));
        return rows;
    }

    /** 在当前网格里定位高亮键，返回 {行, 列}；找不到返回 null */
    int[] gridPos(java.util.ArrayList<java.util.ArrayList<Button>> rows, Button cur) {
        if (cur == null) return null;
        for (int i = 0; i < rows.size(); i++) {
            int k = rows.get(i).indexOf(cur);
            if (k >= 0) return new int[]{i, k};
        }
        return null;
    }

    /** 高亮键这一帧不可见（例如候选刚消失）时，落到第一行第一个可见键 */
    void selectFirstVisible(java.util.ArrayList<java.util.ArrayList<Button>> rows) {
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).isEmpty()) {
                int k = keys.indexOf(rows.get(i).get(0));
                if (k >= 0) selectKey(k);
                return;
            }
        }
    }

    /**
     * v4.10.1 左右键：只在"同一行"里横向找最近的按钮，到端点就停住。
     * v4.12.2：改成按网格列号走，行尾就是停，绝不跨到别的行（以前端点会跳到下一行的回车）。
     */
    void selectHorizontal(final int dir) {
        if (keys.isEmpty()) return;
        java.util.ArrayList<java.util.ArrayList<Button>> rows = keyGrid();
        if (rows.isEmpty()) return;
        Button cur = (sel >= 0 && sel < keys.size()) ? keys.get(sel) : null;
        int[] pos = gridPos(rows, cur);
        if (pos == null) { selectFirstVisible(rows); return; }
        int ri = pos[0], ci = pos[1];
        int nc = ci + (dir > 0 ? 1 : -1);
        if (nc < 0 || nc >= rows.get(ri).size()) return;   // 行端点：停住，不跨行
        int k = keys.indexOf(rows.get(ri).get(nc));
        if (k >= 0) selectKey(k);
    }

    /**
     * 上下键：走"相邻行"，行内取横向位置最接近的那一个（按列对齐）。
     * v4.12.2：行序来自结构而不是像素，所以不会出现跳行、按一下不动的问题。
     */
    void selectVertical(final int dir) {
        if (keys.isEmpty()) return;
        java.util.ArrayList<java.util.ArrayList<Button>> rows = keyGrid();
        if (rows.isEmpty()) return;
        Button cur = (sel >= 0 && sel < keys.size()) ? keys.get(sel) : null;
        int[] pos = gridPos(rows, cur);
        if (pos == null) { selectFirstVisible(rows); return; }
        int ri = pos[0];
        int[] a = new int[2];
        cur.getLocationInWindow(a);
        int cx = a[0] + cur.getWidth() / 2;

        int nr = ri;
        while (true) {
            nr += (dir > 0 ? 1 : -1);
            if (nr < 0 || nr >= rows.size()) return;        // 已经是最上/最下一行
            if (!rows.get(nr).isEmpty()) break;
        }
        int best = -1, bestDx = Integer.MAX_VALUE;
        for (int k = 0; k < rows.get(nr).size(); k++) {
            Button b = rows.get(nr).get(k);
            int[] p = new int[2];
            b.getLocationInWindow(p);
            int bx = p[0] + b.getWidth() / 2;
            int dx = Math.abs(bx - cx);
            if (dx < bestDx) { bestDx = dx; best = k; }
        }
        if (best >= 0) {
            int k = keys.indexOf(rows.get(nr).get(best));
            if (k >= 0) selectKey(k);
        }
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
                h.post(new Runnable() { public void run() { selectHorizontal(1); } });
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                h.post(new Runnable() { public void run() { selectHorizontal(-1); } });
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
        lastWasSpace = false;   // v4.11：删了东西就不再算“刚打过空格”
        // v4.10：英文态先退 enWord 里的字母，屏幕上的字母照后面的逻辑真删掉
        if (pyMode != PY_OFF && pyEn && enWord.length() > 0) {
            enWord.deleteCharAt(enWord.length() - 1);
            refreshCand();
        }
        // v4.6：拼音串非空时，删除键退一个字母（串空后照旧删汉字，原逻辑一行没动）
        if (pyMode != PY_OFF && pyBuf.length() > 0) {
            pyBuf.deleteCharAt(pyBuf.length() - 1);
            refreshCand();
            setStatus("退一个字母，还剩：" + (pyBuf.length() == 0 ? "—" : pyBuf.toString()));
            return;
        }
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
                capLabels = new String[]{"（剪贴板为空）", "返回"};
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
                        : ("剪贴板 " + Math.min(capHist.size(), MAX_CLIP) + " 条（竖排）：↑↓ 挑一条粘贴，最后是【返回】"));
            } else {
                int n = 0;
                InputConnection ic0 = getCurrentInputConnection();
                if (ic0 != null) {
                    CharSequence cur0 = ic0.getSelectedText(0);
                    n = (cur0 == null) ? 0 : cur0.length();
                }
                setStatus(n > 0
                        ? ("已选 " + n + " 字：←→ 挑【选择/全选/复制/剪切/粘贴/剪贴板】")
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
     * vertical=false：动作条，单行 6 项（选择/全选/复制/剪切/粘贴/剪贴板）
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
                showCapsuleMode(1, false);   // 剪贴板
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
        // 关键：只有“键盘真的在屏幕上、且确实有输入框”时才吃方向键。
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
     * 面板是否处于“可以接管方向键”的状态：可见 + 有编辑框 + 有按钮 + 上面没有系统对话框。
     * v4.1：最后那条是必须的——长按电源弹出的关机菜单这类系统对话框出现时，软键盘还在屏上、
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
                        h.post(new Runnable() { public void run() { showVoiceHud(); } });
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
                        else { setStatus("太短了，没送识别");
                            h.post(new Runnable() { public void run() { hideVoiceHud(); } }); }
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
                            h.post(new Runnable() { public void run() { hideVoiceHud(); } });
                        }
                    } else if (err == 3301) {
                        setStatus("音频质量差，再说一次");
                    } else {
                        setStatus("识别失败 err_no=" + err + " " + r.optString("err_msg"));
                        h.post(new Runnable() { public void run() { hideVoiceHud(); } });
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
            // v4.6：语音结果直接落字；如果拼音串还没上屏，先把它清掉，避免组合残留在面板上。
            // 这一段只在 commit 里加了个 if，语音链路本身（录音→VAD→百度→commitText）没改。
            if (pyMode != PY_OFF && pyBuf.length() > 0) {
                pyBuf.setLength(0);
                PinyinEngine.reset();
                refreshCand();
            }
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.commitText(txt, 1);
            lastWasSpace = false;      // v4.11：语音落字后清掉“刚打过空格”状态
            if (pyEn) { enWord.setLength(0); lastWord1 = ""; lastWord2 = ""; }
            if (tvResult != null) tvResult.setText(txt);
            hideVoiceHud();          // 后台识别完成，撤销“语音输入中”提示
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

    // ---------------- v4.8 拼音态语音提示（蓝色：麦克风 + 语音输入中…）----------------
    // v4.9.3：不用独立浮窗了（老固件会把 TYPE_PHONE 浮窗收掉/不合成），
    //         改成画在拼音面板的“候选行”那一格里：窗高恒定，抖动和丢窗都避免。
    android.view.View voiceHud;
    Runnable voiceHudAnim;
    TextView voiceHudText;
    int voiceHudDots = 1;
    boolean voiceHudGrow = true;
    boolean voiceHudOn;

    void showVoiceHud() { showVoiceHud(false); }

    void showVoiceHud(boolean force) {
        if (pyMode == PY_OFF && !force) return;
        if (voiceHudOn) return;
        if (voiceHud == null || voiceHudText == null || pyCandRow == null) return;
        try {
            for (int i = 0; i < gCand.size(); i++) gCand.get(i).setVisibility(View.INVISIBLE);
            voiceHudText.setText("语音输入中.");
            voiceHud.setVisibility(View.VISIBLE);
            voiceHudOn = true;
            voiceHudDots = 1;
            voiceHudGrow = true;
            voiceHudAnim = new Runnable() { public void run() {
                if (!voiceHudOn || voiceHudText == null) return;
                if (voiceHudGrow) {
                    voiceHudDots++;
                    if (voiceHudDots >= 9) { voiceHudDots = 9; voiceHudGrow = false; }
                } else {
                    voiceHudDots--;
                    if (voiceHudDots <= 1) { voiceHudDots = 1; voiceHudGrow = true; }
                }
                StringBuilder sb = new StringBuilder("语音输入中");
                for (int d = 0; d < voiceHudDots; d++) sb.append('.');
                voiceHudText.setText(sb.toString());
                h.postDelayed(this, 320);
            }};
            h.postDelayed(voiceHudAnim, 320);
            Log.i(TAG, "语音提示已显示");
        } catch (Throwable t) {
            Log.w(TAG, "语音提示显示失败 " + t);
            voiceHudOn = false;
        }
    }

    void hideVoiceHud() {
        if (!voiceHudOn) return;
        voiceHudOn = false;
        try { if (voiceHudAnim != null) h.removeCallbacks(voiceHudAnim); } catch (Throwable t) { }
        voiceHudAnim = null;
        try { if (voiceHud != null) voiceHud.setVisibility(View.GONE); } catch (Throwable t) { }
        try { refreshCandInner(); } catch (Throwable t) { }
    }

    /** 小麦克风图标（线稿）：胶囊身 + 下方半圆支架 + 底座 */
    class VoiceHudMic extends View {
        Paint p = new Paint();
        VoiceHudMic(Context c) { this(c, Color.WHITE); }
        VoiceHudMic(Context c, int color) {
            super(c);
            p.setAntiAlias(true);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(3));
            p.setStrokeCap(Paint.Cap.ROUND);
        }
        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight();
            float r = w * 0.30f;
            android.graphics.RectF body = new android.graphics.RectF(
                    w * 0.5f - r, hh * 0.05f, w * 0.5f + r, hh * 0.55f);
            cv.drawRoundRect(body, r, r, p);
            android.graphics.RectF arc = new android.graphics.RectF(
                    w * 0.5f - r * 1.9f, hh * 0.26f, w * 0.5f + r * 1.9f, hh * 0.80f);
            cv.drawArc(arc, 0, 180, false, p);
            cv.drawLine(w * 0.5f, hh * 0.80f, w * 0.5f, hh * 0.92f, p);
        }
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
