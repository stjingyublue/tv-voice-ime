package com.xgimiZ4xp.voiceime;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * v4.10 英文联想引擎（和 PinyinEngine 平级，互不干扰）
 *
 * 词库：assets/en_words.txt，每行 "word<TAB>freq"，已按字典序排好（5 万级）。
 * 检索：字典序二分定位前缀起点，向后扫（上限 400 条），按词频取前 8 个；
 *       用户词（打过就记住）命中时加权，永远排在系统词前面。
 * 内存：String[] + int[]，5 万词约 3MB，加载在后台线程，加载完 ready=true。
 * 兼容：纯 Java 基础 API，SDK18 可用，不用 Java8 特性。
 */
public class EnglishEngine {

    static final String TAG = "VoiceIME/En";
    static final String PREF = "en_user_dict";
    static final int MAX_USER = 500;

    static volatile boolean ready = false;
    static boolean loading = false;
    static String[] words = new String[0];
    static int[] freqs = new int[0];

    static final HashMap<String, Integer> user = new HashMap<String, Integer>();
    static Context app;
    static String[] EMPTY = new String[0];

    // ---------- v4.11：下一词预测 / 常用短语 ----------
    // assets/en_next.txt 每行 "上一个词<TAB>下一个词（可含空格）<TAB>权重"
    static final String PREF_BI = "en_bigram";
    static final int MAX_BI = 800;
    static String[] phFirst = new String[0];
    static String[] phNext = new String[0];
    static int[] phFreq = new int[0];
    static final HashMap<String, ArrayList<Integer>> phIdx = new HashMap<String, ArrayList<Integer>>();
    /** 用户自己打过的搭配："上一个词^下一个词" -> 次数 */
    static final HashMap<String, Integer> bi = new HashMap<String, Integer>();

    // ---------- v4.11：缩写展开 ----------
    static final HashMap<String, String> ABBR = new HashMap<String, String>();
    static {
        ABBR.put("im", "I'm");
        ABBR.put("ive", "I've");
        ABBR.put("ill", "I'll");
        ABBR.put("id", "I'd");
        ABBR.put("youre", "you're");
        ABBR.put("youve", "you've");
        ABBR.put("youll", "you'll");
        ABBR.put("youd", "you'd");
        ABBR.put("weve", "we've");
        ABBR.put("hes", "he's");
        ABBR.put("shes", "she's");
        ABBR.put("its", "it's");
        ABBR.put("thats", "that's");
        ABBR.put("whats", "what's");
        ABBR.put("theres", "there's");
        ABBR.put("heres", "here's");
        ABBR.put("wheres", "where's");
        ABBR.put("whos", "who's");
        ABBR.put("theyre", "they're");
        ABBR.put("theyve", "they've");
        ABBR.put("theyll", "they'll");
        ABBR.put("lets", "let's");
        ABBR.put("dont", "don't");
        ABBR.put("doesnt", "doesn't");
        ABBR.put("didnt", "didn't");
        ABBR.put("cant", "can't");
        ABBR.put("couldnt", "couldn't");
        ABBR.put("wont", "won't");
        ABBR.put("wouldnt", "wouldn't");
        ABBR.put("shouldnt", "shouldn't");
        ABBR.put("isnt", "isn't");
        ABBR.put("arent", "aren't");
        ABBR.put("wasnt", "wasn't");
        ABBR.put("werent", "weren't");
        ABBR.put("hasnt", "hasn't");
        ABBR.put("havent", "haven't");
        ABBR.put("hadnt", "hadn't");
        ABBR.put("aint", "ain't");
    }

    public static void init(Context c) {
        if (c == null) return;
        app = c.getApplicationContext();
        loadUser();
        loadBi();
        if (loading || ready) return;
        loading = true;
        Thread th = new Thread(new Runnable() {
            public void run() {
                long t0 = System.currentTimeMillis();
                ArrayList<String> wl = new ArrayList<String>();
                ArrayList<Integer> fl = new ArrayList<Integer>();
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(
                            app.getAssets().open("en_words.txt"), "UTF-8"), 1 << 16);
                    String line;
                    while ((line = r.readLine()) != null) {
                        int t = line.indexOf('\t');
                        if (t <= 0) continue;
                        String w = line.substring(0, t);
                        int f = 0;
                        try { f = Integer.parseInt(line.substring(t + 1).trim()); } catch (Throwable ig) { }
                        wl.add(w);
                        fl.add(Integer.valueOf(f));
                    }
                    r.close();
                } catch (Throwable e) {
                    Log.e(TAG, "load fail: " + e);
                }
                int n = wl.size();
                String[] ws = new String[n];
                int[] fs = new int[n];
                for (int i = 0; i < n; i++) {
                    ws[i] = wl.get(i);
                    fs[i] = fl.get(i).intValue();
                }
                wl = null;
                fl = null;
                words = ws;
                freqs = fs;
                loadNext();
                ready = n > 0;
                loading = false;
                Log.i(TAG, "ready=" + ready + " words=" + n + " next=" + phNext.length
                        + " user=" + user.size() + " bi=" + bi.size()
                        + " in " + (System.currentTimeMillis() - t0) + "ms");
            }
        }, "en-dict-load");
        th.setPriority(Thread.MIN_PRIORITY);
        th.start();
    }

    public static boolean ready() { return ready; }

    // ---------- 用户词（打过就记住） ----------

    static void loadUser() {
        try {
            if (app == null) return;
            SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String all = sp.getString("d", "");
            if (all == null || all.length() == 0) return;
            String[] items = all.split("\\|");
            for (int i = 0; i < items.length; i++) {
                String it = items[i];
                int t = it.lastIndexOf('\t');
                if (t <= 0) continue;
                String w = it.substring(0, t);
                int c = 1;
                try { c = Integer.parseInt(it.substring(t + 1)); } catch (Throwable ig) { }
                if (w.length() > 0) user.put(w, Integer.valueOf(c));
            }
        } catch (Throwable e) {
            Log.e(TAG, "loadUser fail: " + e);
        }
    }

    static void saveUser() {
        try {
            if (app == null) return;
            StringBuilder sb = new StringBuilder();
            Iterator<Map.Entry<String, Integer>> it = user.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Integer> e = it.next();
                if (sb.length() > 0) sb.append('|');
                sb.append(e.getKey()).append('\t').append(e.getValue().intValue());
            }
            app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString("d", sb.toString()).commit();
        } catch (Throwable e) {
            Log.e(TAG, "saveUser fail: " + e);
        }
    }

    /** 记住一个打过的词（只认 3 字母以上的纯字母词） */
    public static void learn(String w) {
        try {
            if (w == null) return;
            String s = w.toLowerCase();
            if (s.length() < 3 || s.length() > 18) return;
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch < 'a' || ch > 'z') return;
            }
            Integer old = user.get(s);
            int c = (old == null) ? 1 : old.intValue() + 1;
            user.put(s, Integer.valueOf(c));
            if (user.size() > MAX_USER) trimUser();
            saveUser();
        } catch (Throwable e) {
            Log.e(TAG, "learn fail: " + e);
        }
    }

    static void trimUser() {
        try {
            while (user.size() > MAX_USER) {
                String worst = null;
                int wc = Integer.MAX_VALUE;
                Iterator<Map.Entry<String, Integer>> it = user.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Integer> e = it.next();
                    int c = e.getValue().intValue();
                    if (c < wc) { wc = c; worst = e.getKey(); }
                }
                if (worst == null) break;
                user.remove(worst);
            }
        } catch (Throwable ig) { }
    }

    // ---------- 检索 ----------

    static int lowerBound(String p) {
        int lo = 0, hi = words.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (words[mid].compareTo(p) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    /** 前缀补全：返回按优先级排好的候选（不含与输入完全相同的词） */
    public static String[] prefix(String input, int max) {
        if (!ready || input == null || input.length() == 0 || max <= 0) return EMPTY;
        String p = input.toLowerCase();
        String[] out = new String[max];
        int[] sc = new int[max];
        int cnt = 0;

        // 1) 用户词优先（加权压过系统词）
        try {
            Iterator<Map.Entry<String, Integer>> it = user.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Integer> e = it.next();
                String w = e.getKey();
                if (w.length() <= p.length()) continue;
                if (!w.startsWith(p)) continue;
                int s = 100000000 + e.getValue().intValue() * 100000;   // 压过任何系统词频
                cnt = push(out, sc, cnt, max, w, s);
            }
        } catch (Throwable ig) { }

        // 用户词可能和系统词同形，先记下来做去重
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (int i = 0; i < cnt; i++) seen.add(out[i]);

        // 2) 系统词：二分到前缀区间，顺扫最多 400 条
        int lo = lowerBound(p);
        int scanned = 0;
        for (int i = lo; i < words.length && scanned < 400; i++) {
            String w = words[i];
            if (!w.startsWith(p)) break;
            scanned++;
            if (w.length() == p.length()) continue;   // 已经完全打出来了，不算候选
            if (seen.contains(w)) continue;           // 用户词里已经有了，不重复列
            cnt = push(out, sc, cnt, max, w, freqs[i]);
        }

        int n = Math.min(cnt, max);
        String[] res = new String[n];
        for (int i = 0; i < n; i++) res[i] = out[i];
        // v4.11：缩写展开 —— 刚打完的正好是个缩写（im/cant/thats…），展开形式置顶
        String ex = ABBR.get(p);
        if (ex != null) {
            Log.i(TAG, "abbr " + p + " -> " + ex);
            int cap = res.length + 1;
            if (cap > max) cap = max;
            String[] tmp = new String[cap];
            int j = 0;
            tmp[j++] = ex;
            for (int i = 0; i < res.length && j < cap; i++) {
                if (ex.equals(res[i])) continue;
                tmp[j++] = res[i];
            }
            String[] r2 = new String[j];
            for (int i = 0; i < j; i++) r2[i] = tmp[i];
            return r2;
        }
        return res;
    }

    // ---------- v4.11：下一词预测（静态搭配 + 自己打过的搭配） ----------

    static void loadNext() {
        ArrayList<String> a1 = new ArrayList<String>();
        ArrayList<String> a2 = new ArrayList<String>();
        ArrayList<Integer> a3 = new ArrayList<Integer>();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    app.getAssets().open("en_next.txt"), "UTF-8"), 1 << 14);
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t");
                if (p == null || p.length < 2) continue;
                String f = p[0].trim().toLowerCase();
                String nx = p[1].trim();
                if (f.length() == 0 || nx.length() == 0) continue;
                int fq = 1;
                if (p.length >= 3) {
                    try { fq = Integer.parseInt(p[2].trim()); } catch (Throwable ig) { }
                }
                a1.add(f);
                a2.add(nx);
                a3.add(Integer.valueOf(fq));
            }
            r.close();
        } catch (Throwable e) {
            Log.e(TAG, "loadNext fail: " + e);
        }
        int n = a1.size();
        phFirst = new String[n];
        phNext = new String[n];
        phFreq = new int[n];
        phIdx.clear();
        for (int i = 0; i < n; i++) {
            phFirst[i] = a1.get(i);
            phNext[i] = a2.get(i);
            phFreq[i] = a3.get(i).intValue();
            ArrayList<Integer> lst = phIdx.get(phFirst[i]);
            if (lst == null) { lst = new ArrayList<Integer>(); phIdx.put(phFirst[i], lst); }
            lst.add(Integer.valueOf(i));
        }
    }

    static void loadBi() {
        try {
            if (app == null) return;
            SharedPreferences sp = app.getSharedPreferences(PREF_BI, Context.MODE_PRIVATE);
            String all = sp.getString("b", "");
            if (all == null || all.length() == 0) return;
            String[] items = all.split("\\|");
            for (int i = 0; i < items.length; i++) {
                String it = items[i];
                int t = it.lastIndexOf('\t');
                if (t <= 0) continue;
                String k = it.substring(0, t);
                int c = 1;
                try { c = Integer.parseInt(it.substring(t + 1)); } catch (Throwable ig) { }
                if (k.indexOf('^') > 0) bi.put(k, Integer.valueOf(c));
            }
        } catch (Throwable e) {
            Log.e(TAG, "loadBi fail: " + e);
        }
    }

    static void saveBi() {
        try {
            if (app == null) return;
            StringBuilder sb = new StringBuilder();
            Iterator<Map.Entry<String, Integer>> it = bi.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Integer> e = it.next();
                if (sb.length() > 0) sb.append('|');
                sb.append(e.getKey()).append('\t').append(e.getValue().intValue());
            }
            app.getSharedPreferences(PREF_BI, Context.MODE_PRIVATE)
                    .edit().putString("b", sb.toString()).commit();
        } catch (Throwable e) {
            Log.e(TAG, "saveBi fail: " + e);
        }
    }

    static void trimBi() {
        try {
            while (bi.size() > MAX_BI) {
                String worst = null;
                int wc = Integer.MAX_VALUE;
                Iterator<Map.Entry<String, Integer>> it = bi.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Integer> e = it.next();
                    int c = e.getValue().intValue();
                    if (c < wc) { wc = c; worst = e.getKey(); }
                }
                if (worst == null) break;
                bi.remove(worst);
            }
        } catch (Throwable ig) { }
    }

    /** 记住「上一个词 → 这个词」的搭配，下次打到上一个词就把这个词推出来 */
    public static void learnPair(String prev, String next) {
        try {
            if (prev == null || next == null) return;
            String a = prev.toLowerCase().trim();
            String b = next.toLowerCase().trim();
            if (a.length() == 0 || b.length() == 0) return;
            if (a.indexOf(' ') >= 0) {             // 上下文只记最后一个词
                a = a.substring(a.lastIndexOf(' ') + 1);
            }
            if (a.length() == 0 || b.length() > 20) return;
            for (int i = 0; i < b.length(); i++) {
                char ch = b.charAt(i);
                if (!((ch >= 'a' && ch <= 'z') || ch == '\'' || ch == ' ')) return;
            }
            String k = a + "^" + b;
            Integer old = bi.get(k);
            bi.put(k, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
            if (bi.size() > MAX_BI) trimBi();
            saveBi();
        } catch (Throwable e) {
            Log.e(TAG, "learnPair fail: " + e);
        }
    }

    /**
     * 下一词预测：prev 是刚才上屏的最后一个词（可以带前一个词，如 "i think"）。
     * 先试整段上下文，再退到最后一个词；用户自己打过的搭配优先。
     */
    public static String[] predict(String prev, int max) {
        if (prev == null || max <= 0) return EMPTY;
        String full = prev.toLowerCase().trim();
        if (full.length() == 0) return EMPTY;
        String shortw = full;
        int sp = full.lastIndexOf(' ');
        if (sp >= 0) shortw = full.substring(sp + 1);
        if (shortw.length() == 0) return EMPTY;

        String[] out = new String[max];
        int[] sc = new int[max];
        int cnt = 0;
        java.util.HashSet<String> seen = new java.util.HashSet<String>();

        // 1) 自己打过的搭配（权重压过静态表）
        cnt = collectBi(out, sc, cnt, max, full, seen);
        cnt = collectBi(out, sc, cnt, max, shortw, seen);

        // 2) 静态常用短语：先整段上下文，再退到最后一个词
        cnt = collectPh(out, sc, cnt, max, full, seen);
        cnt = collectPh(out, sc, cnt, max, shortw, seen);

        int n = Math.min(cnt, max);
        String[] res = new String[n];
        for (int i = 0; i < n; i++) res[i] = out[i];
        return res;
    }

    static int collectBi(String[] out, int[] sc, int cnt, int max,
                         String key, java.util.HashSet<String> seen) {
        try {
            String pre = key + "^";
            Iterator<Map.Entry<String, Integer>> it = bi.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Integer> e = it.next();
                String k = e.getKey();
                if (!k.startsWith(pre)) continue;
                String nx = k.substring(pre.length());
                if (nx.length() == 0) continue;
                if (seen.contains(nx)) continue;
                seen.add(nx);
                cnt = push(out, sc, cnt, max, nx, 100000000 + e.getValue().intValue() * 100000);
            }
        } catch (Throwable ig) { }
        return cnt;
    }

    static int collectPh(String[] out, int[] sc, int cnt, int max,
                         String key, java.util.HashSet<String> seen) {
        ArrayList<Integer> lst = phIdx.get(key);
        if (lst == null) return cnt;
        for (int k = 0; k < lst.size(); k++) {
            int i = lst.get(k).intValue();
            if (i < 0 || i >= phNext.length) continue;
            String nx = phNext[i];
            if (nx == null || nx.length() == 0) continue;
            if (seen.contains(nx)) continue;
            seen.add(nx);
            cnt = push(out, sc, cnt, max, nx, phFreq[i]);
        }
        return cnt;
    }

    /** 缩写展开形式（没有就返回 null） */
    public static String abbr(String w) {
        if (w == null) return null;
        return ABBR.get(w.toLowerCase());
    }

    /** 插入排序维护 top-N（按分数降序） */
    static int push(String[] out, int[] sc, int cnt, int max, String w, int score) {
        if (cnt >= max && score <= sc[max - 1]) return cnt;
        int pos = cnt;
        if (cnt < max) cnt++;
        else pos = max - 1;
        while (pos > 0 && sc[pos - 1] < score) {
            sc[pos] = sc[pos - 1];
            out[pos] = out[pos - 1];
            pos--;
        }
        sc[pos] = score;
        out[pos] = w;
        return cnt;
    }
}
