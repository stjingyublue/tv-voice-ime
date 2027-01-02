package com.xgimiZ4xp.voiceime;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 拼音解码器封装（v4.6 新增，并联模块，语音与编辑链路完全不知道它的存在）。
 *
 * 引擎来自 AOSP packages/inputmethods/PinyinIME 的 native 解码器（Apache-2.0），
 * 由 NDK r21e 以 armv7 + API18 编译成 libpinyinime.so，词典 dict_pinyin.dat 约 1MB。
 * 首次使用时从 assets 解压到 files 目录再加载，避免依赖 /data/local/tmp。
 */
public class PinyinEngine {

    static final String TAG = "VKIME-PY";

    /** 每次解压前比对的版本标记，换词典/换 so 时改这里即可触发重新解压 */
    static final int ASSET_VER = 463;

    static boolean inited = false;
    static boolean failed = false;
    static String lastErr = "";
    static File dir = null;

    // 解码器 native 接口挂在 com.android.inputmethod.pinyin.PinyinDecoderService 上
    // （libpinyinime.so 里 JNI 注册的类名就是它，改不了），这里只做转发。

    /** 解压 assets/pinyin/ 下的 so 与词典并打开解码器。返回是否可用。 */
    public static synchronized boolean init(Context ctx) {
        if (inited) return true;
        // v4.11.2：本进程里失败过一次就不要再碰 native。
        // 老解码器 open 失败后全局状态没清干净，同进程里第二次 open 会 SIGSEGV
        // （nativeImOpenDecoder+88，fault addr 0x0000fe2c），直接把输入法进程崩掉。
        // 失败后统一标记 failed，等进程中一次重启再重新解压+打开。
        if (failed) return false;
        try {
            dir = new File(ctx.getFilesDir(), "pinyin");
            if (!dir.exists()) dir.mkdirs();

            File so = new File(dir, "libpinyinime.so");
            File dict = new File(dir, "dict_pinyin.dat");
            File mark = new File(dir, "ver.txt");

            // v4.11.3：每次都重新解压 so 与词典，不再依赖 ver.txt 跳过。
            // 实测规律：同一个词典文件"用过一次"后再 open 就会失败（openDecoder false），
            // 而重新从 APK 解压一份干净副本就必然成功 —— 说明老解码器 mmap 词典后会在
            // 文件里留下状态（进程被强杀/替换后尤其明显），脏文件再 open 就崩。
            // 拷贝只有 1MB、耗时约 50ms，放在输入法首次显示时做，用户无感。
            if (mark.exists()) { try { mark.delete(); } catch (Throwable ig) {} }
            copyAsset(ctx, "pinyin/libpinyinime.so", so);
            copyAsset(ctx, "pinyin/dict_pinyin.dat", dict);
            writeSmall(mark, String.valueOf(ASSET_VER));

            System.load(so.getAbsolutePath());
            Log.i(TAG, "so 已加载: " + so.getAbsolutePath() + " " + so.length());

            // v4.11.4：每次打开都用一个全新的用户词库文件名（u<时间>.dat）。
            // 实测：只要上一次用过解码器（选过候选），再打开就会 openDecoder=false，
            // 说明老解码器把状态写进了 pyuser.dat，脏文件再打开必失败。
            // 用全新的空路径就永远不会碰到脏文件；顺带清掉历史的 u*.dat / pyuser.dat。
            cleanOldUsr(dir);
            File usr = new File(dir, "u" + System.currentTimeMillis() + ".dat");
            Log.i(TAG, "准备 usr=" + usr.getName() + " 旧文件残留=" + countOldUsr(dir));
            boolean ok = openDecoder(dict, usr);
            Log.i(TAG, "openDecoder=" + ok + " (dict=" + dict.length() + "B so=" + so.length() + "B)");
            if (!ok) {
                // 词典/so 可能被上一次安装截断，清掉标记下次强制重新解压
                try { mark.delete(); } catch (Throwable ig) {}
                // 词典再删一次，下次进程重启必定重新解压
                try { dict.delete(); } catch (Throwable ig) {}
                failed = true; lastErr = "openDecoder false（重启输入法后可再试）"; return false;
            }
            inited = true;
            return true;
        } catch (Throwable t) {
            failed = true;
            lastErr = String.valueOf(t);
            Log.e(TAG, "拼音引擎初始化失败", t);
            return false;
        }
    }

    public static boolean ready() { return inited; }

    /** 打开解码器（dict=系统词库，usr=用户词库） */
    static boolean openDecoder(File dict, File usr) {
        try {
            // v4.11.5：关键修复 —— 路径必须以 NUL 结尾。
            // 老 JNI 用 GetByteArrayElements 拿到的缓冲区末尾不保证是 0，
            // native 却直接当 C 字符串用，会一路读越界：运气好恰好碰到 0 就成功，
            // 碰到垃圾就 fopen 失败（openDecoder=false）、甚至崩在 nativeImOpenDecoder。
            return com.android.inputmethod.pinyin.PinyinDecoderService.nativeImOpenDecoder(
                    cstr(dict), cstr(usr));
        } catch (Throwable t) {
            Log.e(TAG, "openDecoder 异常", t);
            return false;
        }
    }

    /** 路径转 UTF-8 字节并补 NUL 结尾（老 JNI 当 C 字符串用） */
    static byte[] cstr(File f) {
        try {
            byte[] b = f.getAbsolutePath().getBytes("UTF-8");
            byte[] out = new byte[b.length + 1];
            System.arraycopy(b, 0, out, 0, b.length);
            out[b.length] = 0;
            return out;
        } catch (Throwable t) {
            byte[] b = f.getAbsolutePath().getBytes();
            byte[] out = new byte[b.length + 1];
            System.arraycopy(b, 0, out, 0, b.length);
            out[b.length] = 0;
            return out;
        }
    }

    public static String status() { return inited ? "ok" : ("失败:" + lastErr); }

    /** 给一串拼音（小写字母，可带 ' 分隔）取前 max 个候选；失败返回 null。 */
    public static String[] candidates(String py, int max) {
        if (!inited || py == null) return null;
        try {
            byte[] b = py.getBytes("UTF-8");
            com.android.inputmethod.pinyin.PinyinDecoderService.nativeImResetSearch();
            int n = com.android.inputmethod.pinyin.PinyinDecoderService.nativeImSearch(b, b.length);
            if (n <= 0) return new String[0];
            int cnt = Math.min(n, max);
            String[] out = new String[cnt];
            for (int i = 0; i < cnt; i++) {
                String s = com.android.inputmethod.pinyin.PinyinDecoderService.nativeImGetChoice(i);
                out[i] = (s == null) ? "" : s;
            }
            return out;
        } catch (Throwable t) {
            Log.e(TAG, "候选查询失败", t);
            return null;
        }
    }

    /** 选中第 i 个候选，返回该候选消耗掉的拼音字母数（失败返回 -1）。 */
    public static int choose(int i) {
        if (!inited) return -1;
        try { return com.android.inputmethod.pinyin.PinyinDecoderService.nativeImChoose(i); } catch (Throwable t) { return -1; }
    }

    /** 已确定（已选）前缀的拼音字母数，-1 表示拿不到。
     *  用它做 choose 前后差值，比 nativeImChoose 的返回值可靠。 */
    public static int fixedLen() {
        if (!inited) return -1;
        try { return com.android.inputmethod.pinyin.PinyinDecoderService.nativeImGetFixedLen(); } catch (Throwable t) { return -1; }
    }

    public static void reset() {
        if (!inited) return;
        try { com.android.inputmethod.pinyin.PinyinDecoderService.nativeImResetSearch(); } catch (Throwable t) { }
    }

    // ---------- 小工具 ----------
    static void copyAsset(Context ctx, String name, File dst) throws Exception {
        AssetManager am = ctx.getAssets();
        InputStream is = am.open(name);
        FileOutputStream os = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        os.flush();
        os.close();
        is.close();
        Log.i(TAG, "解压 " + name + " -> " + dst.length());
    }

    /** 删掉目录里历史的用户词库文件（我们不做拼音用户词库持久化） */
    static void cleanOldUsr(File dir) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (int i = 0; i < fs.length; i++) {
                String n = fs[i].getName();
                if (n == null) continue;
                if (n.equals("pyuser.dat") || (n.startsWith("u") && n.endsWith(".dat"))) {
                    try { fs[i].delete(); } catch (Throwable ig) {}
                }
            }
        } catch (Throwable ig) {}
    }

    static int countOldUsr(File dir) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return 0;
            int c = 0;
            for (int i = 0; i < fs.length; i++) {
                String n = fs[i].getName();
                if (n != null && (n.equals("pyuser.dat") || (n.startsWith("u") && n.endsWith(".dat")))) c++;
            }
            return c;
        } catch (Throwable ig) { return -1; }
    }

    static String readSmall(File f) {
        try {
            if (!f.exists()) return null;
            InputStream is = new java.io.FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            return new String(bo.toByteArray(), "UTF-8").trim();
        } catch (Throwable t) { return null; }
    }

    static void writeSmall(File f, String s) {
        try {
            FileOutputStream os = new FileOutputStream(f);
            os.write(s.getBytes("UTF-8"));
            os.close();
        } catch (Throwable t) { }
    }
}
