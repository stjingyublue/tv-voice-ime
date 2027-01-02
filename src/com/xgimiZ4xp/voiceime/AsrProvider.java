package com.xgimiZ4xp.voiceime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * v4.13.0：语音识别 provider 层。
 *
 * 目标：把"录音 → 识别 → 落字"里的识别那一段从百度专有实现里剥出来，
 * 变成"一组可排序、可启停、可轮换的 provider"：
 *   1) baidu  百度短语音（AK/SK 换 token，缓存 30 天，裸 PCM Base64）
 *   2) openai OpenAI 兼容（multipart 传 WAV，Bearer 鉴权，读 text）——硅基流动/Groq/官方都归这里
 *   3) local  本地或自建 whisper server（同一套 OpenAI 格式，Key 可空，走局域网 http）
 *
 * 铁律：这一层只负责"给我一段 PCM，返回文本或错误"。
 * 录音、VAD、蓝色提示、commitText 落字、菜单胶囊都不在这里，也不改它们的行为。
 * 识别结果仍然只经 VoiceIME.commit() 落地。
 *
 * Android 4.3 / SDK18 约束：不用 OkHttp、不用 Java 8 流式 API、JSON 走 org.json、
 * HTTPS 显式开 TLSv1.2 并在失败时降级信任重试一次（沿用 v4.8 起的老策略）。
 */
public class AsrProvider {

    static final String TAG = "VKIME";

    /** 和输入法共用同一份 SharedPreferences，避免多开文件 */
    static final String SP = "vkime_prefs";
    /** 整份配置以 JSON 字符串存这一格 */
    static final String K_CFG = "asr_cfg";
    /** 标点开关（默认 false = 保持老手感，把标点剥掉） */
    static final String K_PUNCT = "asr_punctKeep";
    /** token 缓存前缀（按 provider 名字分开存，换号不会串） */
    static final String K_TOKEN = "asr_token_";
    static final String K_TOKEN_EXP = "asr_token_exp_";

    static final String DIR_NAME = "voiceime";
    static final String F_CFG = "asr.json";
    static final String F_TPL = "asr_template.json";

    static final String DEF_BAIDU = "https://vop.baidu.com/server_api";
    static final String DEF_BAIDU_TOKEN = "https://aip.baidubce.com/oauth/2.0/token";
    static final String DEF_OPENAI = "https://api.siliconflow.cn/v1/audio/transcriptions";
    static final String DEF_OPENAI_MODEL = "FunAudioLLM/SenseVoiceSmall";
    static final String DEF_LOCAL = "http://192.168.31.2:8080/inference";

    // ------------------------------------------------------------------
    // 数据模型
    // ------------------------------------------------------------------

    /** 一条 provider 配置 */
    public static class P {
        public String name = "";
        public String type = "baidu";       // baidu / openai / local
        public boolean enabled = true;
        public int order = 0;
        public String endpoint = "";
        public String tokenUrl = "";
        public String model = "";
        public String key = "";
        public String secret = "";
        public String format = "pcm";       // pcm / wav
        public String lang = "zh";

        public String typeName() {
            if ("baidu".equals(type)) return "百度";
            if ("openai".equals(type)) return "OpenAI 兼容";
            if ("local".equals(type)) return "本地/自建";
            return type;
        }
    }

    /** 识别结果 / 测试结果 */
    public static class R {
        public boolean ok;            // 成功拿到文本（或"测试"下链路通）
        public boolean empty;         // 接口通了但没识别出字
        public String text = "";
        public String provider = "";
        public int code;
        public String msg = "";
        public boolean badToken;      // v4.13.9：token 被作废（3302），需要重换
        public String chain = "";     // 失败时的尝试链，如 "百度短语音:超时  OpenAI兼容:401"
    }

    /** 一次 HTTP 往返 */
    static class Net {
        int code;
        String body = "";
        String err = "";
    }

    // ------------------------------------------------------------------
    // 配置读写
    // ------------------------------------------------------------------

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static boolean punctKeep(Context c) {
        try { return sp(c).getBoolean(K_PUNCT, false); } catch (Throwable t) { return false; }
    }

    public static void setPunctKeep(Context c, boolean v) {
        try { sp(c).edit().putBoolean(K_PUNCT, v).commit(); } catch (Throwable t) {
            Log.w(TAG, "存标点开关失败 " + t);
        }
    }

    /** 取整份配置 JSON：没存过就落一份默认的（百度那条出厂只有占位符，真值从 asr.json 读） */
    public static String cfgJson(Context c) {
        String s = null;
        try { s = sp(c).getString(K_CFG, null); } catch (Throwable t) { s = null; }
        if (s == null || s.trim().length() == 0 || !validCfg(s)) {
            s = defaultCfg();
            saveCfg(c, s);
        }
        return s;
    }

    public static void saveCfg(Context c, String json) {
        try { sp(c).edit().putString(K_CFG, json).commit(); } catch (Throwable t) {
            Log.w(TAG, "存配置失败 " + t);
        }
    }

    static boolean validCfg(String s) {
        try {
            JSONObject o = new JSONObject(s);
            JSONArray a = o.optJSONArray("providers");
            return a != null && a.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static JSONObject prof(String name, String type, boolean enabled, int order,
                           String endpoint, String model, String key, String secret,
                           String format, String lang) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("type", type);
            o.put("enabled", enabled);
            o.put("order", order);
            o.put("endpoint", endpoint);
            o.put("model", model);
            o.put("key", key);
            o.put("secret", secret);
            o.put("format", format);
            o.put("lang", lang);
        } catch (Throwable t) {
            Log.w(TAG, "拼配置失败 " + t);
        }
        return o;
    }

    /** 默认三家：百度（占位符占位，真值读 asr.json） → OpenAI 兼容（Key 空） → 本地 whisper（停用） */
    public static String defaultCfg() {
        JSONArray arr = new JSONArray();
        JSONObject b = prof("百度短语音", "baidu", true, 1, DEF_BAIDU, "", VoiceIME.AK, VoiceIME.SK, "pcm", "zh");
        try { b.put("tokenUrl", DEF_BAIDU_TOKEN); } catch (Throwable t) { }
        arr.put(b);
        arr.put(prof("OpenAI兼容", "openai", true, 2, DEF_OPENAI, DEF_OPENAI_MODEL, "", "", "wav", "zh"));
        arr.put(prof("本地whisper", "local", false, 3, DEF_LOCAL, "whisper-1", "", "", "wav", "zh"));
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("punctKeep", false);
            root.put("providers", arr);
        } catch (Throwable t) { }
        return root.toString();
    }

    /** 解析当前配置 → 按 order 排好序的列表（含停用的，调用方自己看 enabled） */
    public static List<P> profiles(Context c) {
        List<P> list = new ArrayList<P>();
        String s = cfgJson(c);
        try {
            JSONObject root = new JSONObject(s);
            JSONArray a = root.optJSONArray("providers");
            if (a == null) return list;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                P p = new P();
                p.name = o.optString("name", "未命名" + (i + 1));
                p.type = o.optString("type", "baidu");
                p.enabled = o.optBoolean("enabled", true);
                p.order = o.optInt("order", i + 1);
                p.endpoint = o.optString("endpoint", "");
                p.tokenUrl = o.optString("tokenUrl", "");
                p.model = o.optString("model", "");
                p.key = o.optString("key", "");
                p.secret = o.optString("secret", "");
                p.format = o.optString("format", "baidu".equals(p.type) ? "pcm" : "wav");
                p.lang = o.optString("lang", "zh");
                list.add(p);
            }
        } catch (Throwable t) {
            Log.w(TAG, "解析配置失败 " + t);
        }
        Collections.sort(list, new Comparator<P>() {
            public int compare(P x, P y) {
                if (x.order != y.order) return x.order < y.order ? -1 : 1;
                return 0;
            }
        });
        return list;
    }

    /** 回写列表（顺序、启停改完保存用） */
    public static void saveProfiles(Context c, List<P> list) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < list.size(); i++) {
            P p = list.get(i);
            JSONObject o = prof(p.name, p.type, p.enabled, i + 1, p.endpoint, p.model,
                    p.key, p.secret, p.format, p.lang);
            try {
                if (p.tokenUrl != null && p.tokenUrl.length() > 0) o.put("tokenUrl", p.tokenUrl);
                o.put("order", i + 1);
            } catch (Throwable t) { }
            arr.put(o);
            p.order = i + 1;
        }
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("punctKeep", punctKeep(c));
            root.put("providers", arr);
        } catch (Throwable t) { }
        saveCfg(c, root.toString());
    }

    // ------------------------------------------------------------------
    // 主流程：按顺序试所有启用的 provider
    // ------------------------------------------------------------------

    public static R recognize(Context c, byte[] pcm, int rate) {
        R out = new R();
        List<P> list = profiles(c);
        StringBuilder chain = new StringBuilder();
        int tried = 0, empties = 0;
        for (int i = 0; i < list.size(); i++) {
            P p = list.get(i);
            if (!p.enabled) continue;
            if (unconfigured(p)) {
                Log.i(TAG, "跳过没填 Key 的接口: " + p.name);
                continue;                       // 没填 Key = 没配，不参与轮换
            }
            tried++;
            R one = recognizeOne(c, p, pcm, rate, false);
            if (one.ok && one.text.length() > 0) {
                out.ok = true;
                out.text = one.text;
                out.provider = p.name;
                out.code = one.code;
                Log.i(TAG, "识别成功 provider=" + p.name + " text=" + one.text);
                return out;
            }
            if (one.empty) {
                // 链路是通的，只是没识别出字：这时候换下一条重发同一段音频没意义，
                // 保持和以前一样直接告诉用户"没听懂"。
                empties++;
                break;
            }
            if (chain.length() > 0) chain.append("  ");
            chain.append(p.name).append(":").append(shortMsg(one));
        }
        out.ok = false;
        out.chain = chain.toString();
        if (tried == 0) {
            out.msg = "没有启用的语音接口，去【设置语音 API 】开一条";
        } else if (empties == tried) {
            out.msg = "没听懂，再说一次";
        } else {
            out.msg = "识别失败（" + out.chain + "）";
        }
        Log.w(TAG, "识别失败: " + out.msg);
        return out;
    }

    /** 只测某一条：发一段静音，只看"链路通不通"，不验证识别准确率 */
    public static R test(Context c, P p) {
        if (unconfigured(p)) {
            R no = new R();
            no.msg = "没填 Key/endpoint，先在 asr.json 里补上";
            return no;
        }
        int n = 16000;                        // 1 秒 16k/16bit 静音
        byte[] silence = new byte[n * 2];
        R one = recognizeOne(c, p, silence, 16000, true);
        if (one.ok) {
            one.msg = "通（" + (one.code > 0 ? "HTTP " + one.code : "已响应") + "）";
        }
        return one;
    }

    /** 没填凭据的接口视为未配置：不参与轮换，也不会在状态行刷一堆"Key 无效" */
    static boolean unconfigured(P p) {
        if (p == null) return true;
        if ("baidu".equals(p.type)) {
            return (p.key == null || p.key.length() == 0)
                    || (p.secret == null || p.secret.length() == 0);
        }
        if ("local".equals(p.type)) return p.endpoint == null || p.endpoint.length() == 0;
        return p.key == null || p.key.length() == 0 || p.endpoint == null || p.endpoint.length() == 0;
    }

    static String shortMsg(R r) {
        if (r == null) return "异常";
        if (r.empty) return "没听懂";
        if (r.msg != null && r.msg.length() > 0) {
            String m = r.msg;
            if (m.length() > 40) m = m.substring(0, 40) + "…";
            return m;
        }
        return "失败";
    }

    static R recognizeOne(Context c, P p, byte[] pcm, int rate, boolean silent) {
        try {
            if ("baidu".equals(p.type)) return baidu(c, p, pcm, rate, silent);
            return openaiLike(c, p, pcm, rate, silent);
        } catch (Throwable t) {
            R r = new R();
            r.msg = briefErr(t);
            Log.e(TAG, "provider " + p.name + " 异常", t);
            return r;
        }
    }

    static String briefErr(Throwable t) {
        String s = t.getClass().getSimpleName() + " " + (t.getMessage() == null ? "" : t.getMessage());
        String ls = s.toLowerCase();
        if (ls.indexOf("certificate") >= 0 || ls.indexOf("certpath") >= 0
                || ls.indexOf("trust anchor") >= 0 || ls.indexOf("sslhandshake") >= 0) {
            return "证书错（系统太旧，证书链不认）";
        }
        if (ls.indexOf("timed out") >= 0 || ls.indexOf("timeout") >= 0) return "超时";
        if (ls.indexOf("unable to resolve host") >= 0 || ls.indexOf("unknownhost") >= 0) return "域名解析失败";
        if (ls.indexOf("econnrefused") >= 0 || ls.indexOf("refused") >= 0) return "连接被拒";
        if (s.length() > 60) s = s.substring(0, 60) + "…";
        return s;
    }

    // ------------------------------------------------------------------
    // 百度短语音
    // ------------------------------------------------------------------

    static R baidu(Context c, P p, byte[] pcm, int rate, boolean silent) throws Exception {
        R r = baiduSend(c, p, pcm, rate, silent);
        if (!silent && r.badToken) {
            // v4.13.9：重置 AK/SK 后百度会把旧 token 作废，这里清缓存重取一次再试，用户不用管
            Log.w(TAG, "百度 token 已失效（3302），清缓存重新换票后重试一次");
            baiduDropToken(c, p);
            r = baiduSend(c, p, pcm, rate, silent);
        }
        return r;
    }

    static R baiduSend(Context c, P p, byte[] pcm, int rate, boolean silent) throws Exception {
        R r = new R();
        String tok = baiduToken(c, p);
        if (tok == null || tok.length() == 0) {
            r.msg = "取 token 失败（检查 AK/SK）";
            return r;
        }
        JSONObject o = new JSONObject();
        String fmt = (p.format == null || p.format.length() == 0) ? "pcm" : p.format;
        o.put("format", fmt);
        o.put("rate", rate);
        o.put("channel", 1);
        o.put("cuid", "xgimi-z4x-ime");
        o.put("token", tok);
        o.put("len", pcm.length);
        o.put("speech", Base64.encodeToString(pcm, Base64.NO_WRAP));
        if (p.lang != null && p.lang.length() > 0 && !"zh".equals(p.lang)) o.put("lan", p.lang);

        String url = (p.endpoint == null || p.endpoint.length() == 0) ? DEF_BAIDU : p.endpoint;
        Net n = post(url, "application/json", o.toString().getBytes("UTF-8"), null);
        r.code = n.code;
        if (n.err.length() > 0) { r.msg = n.err; return r; }
        Log.i(TAG, "百度 HTTP " + n.code + " resp=" + cut(n.body, 300));
        if (n.code != 200) {
            r.msg = "HTTP " + n.code + " " + cut(n.body, 60);
            return r;
        }
        JSONObject resp = null;
        try { resp = new JSONObject(n.body); } catch (Throwable t) { }
        if (resp == null) {
            if (silent) { r.ok = true; return r; }
            r.msg = "返回不是 JSON：" + cut(n.body, 60);
            return r;
        }
        int err = resp.optInt("err_no", -999);
        if (silent) {
            // 静音测试：只要协议对得上就算通（3301 静音质量差也说明接口是活的）
            r.ok = n.code == 200;
            if (!r.ok) r.msg = "HTTP " + n.code;
            return r;
        }
        if (err == 0) {
            JSONArray arr = resp.optJSONArray("result");
            String txt = (arr != null && arr.length() > 0) ? arr.optString(0, "") : "";
            txt = clean(txt);
            if (txt.length() == 0) { r.empty = true; r.msg = "返回空文本"; return r; }
            r.ok = true;
            r.text = txt;
            r.provider = p.name;
            return r;
        }
        if (err == 3301 || err == 3305) {
            r.empty = true;
            r.msg = "音频质量差/静音（err_no=" + err + "）";
            return r;
        }
        if (err == 3302 || err == 3303 || err == 3304 || err == 3307
                || err == 3309 || err == 3310 || err == 3311) {
            if (err == 3302) r.badToken = true;
            r.msg = "鉴权/额度错误 err_no=" + err + " " + resp.optString("err_msg", "");
            return r;
        }
        r.msg = "err_no=" + err + " " + resp.optString("err_msg", "");
        return r;
    }

    /** provider 的 AK/SK 指纹：换了密钥就换一套缓存，不抱着旧 token 不放（v4.13.9） */
    static String keyPrint(P p) {
        String k = p.key == null ? "" : p.key;
        String s = p.secret == null ? "" : p.secret;
        return Integer.toHexString((k + "|" + s).hashCode());
    }

    /** 丢掉某个 provider 的 token 缓存（带指纹的新键 + 老版本留下无指纹的旧键一起清） */
    static void baiduDropToken(Context c, P p) {
        String fp = keyPrint(p);
        sp(c).edit()
                .remove(K_TOKEN + p.name).remove(K_TOKEN_EXP + p.name)
                .remove(K_TOKEN + p.name + "_" + fp).remove(K_TOKEN_EXP + p.name + "_" + fp)
                .commit();
    }

    /** 百度 token：按 provider 名字 + AK/SK 指纹缓存，有效期 30 天，提前 60 秒续期 */
    static String baiduToken(Context c, P p) throws Exception {
        String fp = keyPrint(p);
        String ck = K_TOKEN + p.name + "_" + fp;
        String ek = K_TOKEN_EXP + p.name + "_" + fp;
        SharedPreferences prefs = sp(c);
        // 清掉 v4.8 时代留下的全局 token 缓存，免得和新键混淆（v4.13.9）
        if (prefs.contains("token") || prefs.contains("exp")) {
            prefs.edit().remove("token").remove("exp").commit();
        }
        String t = prefs.getString(ck, null);
        long exp = prefs.getLong(ek, 0);
        if (t != null && t.length() > 0 && exp > System.currentTimeMillis() + 60000) return t;

        String base = (p.tokenUrl == null || p.tokenUrl.length() == 0) ? DEF_BAIDU_TOKEN : p.tokenUrl;
        String url = base
                + "?grant_type=client_credentials"
                + "&client_id=" + URLEncoder.encode(p.key == null ? "" : p.key, "UTF-8")
                + "&client_secret=" + URLEncoder.encode(p.secret == null ? "" : p.secret, "UTF-8");
        Net n = post(url, "application/json", new byte[0], null);
        if (n.err.length() > 0) { Log.w(TAG, "取 token 失败 " + n.err); return null; }
        Log.i(TAG, "token HTTP " + n.code + " resp=" + cut(n.body, 200));
        JSONObject r = new JSONObject(n.body);
        t = r.optString("access_token", null);
        if (t == null || t.length() == 0) {
            Log.w(TAG, "token 响应异常: " + cut(n.body, 200));
            return null;
        }
        long expIn = r.optLong("expires_in", 2592000);
        prefs.edit().putString(ck, t).putLong(ek, System.currentTimeMillis() + expIn * 1000L).commit();
        Log.i(TAG, "token 已更新（" + p.name + "，fp=" + fp + "），有效期 " + expIn + "s");
        return t;
    }

    // ------------------------------------------------------------------
    // OpenAI 兼容 / 本地 whisper：multipart 上传 WAV，Bearer 鉴权，读 text
    // ------------------------------------------------------------------

    static R openaiLike(Context c, P p, byte[] pcm, int rate, boolean silent) throws Exception {
        R r = new R();
        String url = (p.endpoint == null || p.endpoint.length() == 0)
                ? ("local".equals(p.type) ? DEF_LOCAL : DEF_OPENAI) : p.endpoint;
        byte[] wav = pcmToWav(pcm, rate);
        String model = (p.model == null || p.model.length() == 0)
                ? ("local".equals(p.type) ? "whisper-1" : DEF_OPENAI_MODEL) : p.model;
        String boundary = "----vkime" + System.currentTimeMillis();

        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (model.length() > 0) {
            writeText(bo, "--" + boundary + "\r\n");
            writeText(bo, "Content-Disposition: form-data; name=\"model\"\r\n\r\n");
            writeText(bo, model + "\r\n");
        }
        String lang = p.lang == null ? "" : p.lang;
        if (lang.length() > 0 && !"auto".equals(lang)) {
            writeText(bo, "--" + boundary + "\r\n");
            writeText(bo, "Content-Disposition: form-data; name=\"language\"\r\n\r\n");
            writeText(bo, lang + "\r\n");
        }
        writeText(bo, "--" + boundary + "\r\n");
        writeText(bo, "Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n");
        writeText(bo, "Content-Type: audio/wav\r\n\r\n");
        bo.write(wav);
        writeText(bo, "\r\n--" + boundary + "--\r\n");

        String[] headers = null;
        if (p.key != null && p.key.length() > 0) headers = new String[]{"Authorization", "Bearer " + p.key};
        Net n = post(url, "multipart/form-data; boundary=" + boundary, bo.toByteArray(), headers);
        r.code = n.code;
        if (n.err.length() > 0) { r.msg = n.err; return r; }
        Log.i(TAG, "ASR HTTP " + n.code + " (" + p.name + ") resp=" + cut(n.body, 300));
        if (n.code == 401 || n.code == 403) {
            r.msg = "Key 无效或没权限（HTTP " + n.code + "）";
            return r;
        }
        if (n.code != 200) {
            r.msg = "HTTP " + n.code + " " + cut(n.body, 60);
            return r;
        }
        if (silent) { r.ok = true; return r; }

        String body = n.body == null ? "" : n.body.trim();
        String txt = "";
        if (body.startsWith("{") || body.startsWith("[")) {
            try {
                JSONObject o = new JSONObject(body);
                txt = o.optString("text", "");
                if (txt.length() == 0) {
                    JSONArray ch = o.optJSONArray("choices");
                    if (ch != null && ch.length() > 0) {
                        JSONObject c0 = ch.optJSONObject(0);
                        if (c0 != null) {
                            txt = c0.optString("text", "");
                            if (txt.length() == 0) {
                                JSONObject msg = c0.optJSONObject("message");
                                if (msg != null) txt = msg.optString("content", "");
                            }
                        }
                    }
                }
                if (txt.length() == 0) {
                    JSONObject data = o.optJSONObject("data");
                    if (data != null) txt = data.optString("text", "");
                }
                if (txt.length() == 0) {
                    JSONArray res = o.optJSONArray("result");
                    if (res != null && res.length() > 0) txt = res.optString(0, "");
                }
                if (txt.length() == 0) {
                    String errMsg = o.optString("error", "");
                    if (errMsg.length() > 0) { r.msg = "接口报错：" + cut(errMsg, 80); return r; }
                }
            } catch (Throwable t) {
                Log.w(TAG, "解析返回 JSON 失败，按纯文本处理 " + t);
                txt = body;
            }
        } else {
            // 本地 whisper server 有的版本直接回纯文本
            txt = body;
        }
        txt = clean(txt);
        if (txt.length() == 0) { r.empty = true; r.msg = "返回空文本"; return r; }
        r.ok = true;
        r.text = txt;
        r.provider = p.name;
        return r;
    }

    static void writeText(ByteArrayOutputStream bo, String s) throws Exception {
        bo.write(s.getBytes("UTF-8"));
    }

    // ------------------------------------------------------------------
    // 音频：PCM → WAV（只加 44 字节头，不动采样数据）
    // ------------------------------------------------------------------

    public static byte[] pcmToWav(byte[] pcm, int rate) {
        int ch = 1, bits = 16;
        int dataLen = pcm.length;
        int byteRate = rate * ch * bits / 8;
        byte[] h = new byte[44];
        h[0] = 'R'; h[1] = 'I'; h[2] = 'F'; h[3] = 'F';
        putInt(h, 4, 36 + dataLen);
        h[8] = 'W'; h[9] = 'A'; h[10] = 'V'; h[11] = 'E';
        h[12] = 'f'; h[13] = 'm'; h[14] = 't'; h[15] = ' ';
        putInt(h, 16, 16);
        h[20] = 1; h[21] = 0;                       // PCM
        h[22] = (byte) ch; h[23] = 0;
        putInt(h, 24, rate);
        putInt(h, 28, byteRate);
        h[32] = (byte) (ch * bits / 8); h[33] = 0;
        h[34] = (byte) bits; h[35] = 0;
        h[36] = 'd'; h[37] = 'a'; h[38] = 't'; h[39] = 'a';
        putInt(h, 40, dataLen);
        byte[] out = new byte[44 + dataLen];
        System.arraycopy(h, 0, out, 0, 44);
        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }

    // ------------------------------------------------------------------
    // 网络（沿用老策略：先正常 TLSv1.2，证书类失败再降级信任重试一次）
    // ------------------------------------------------------------------

    static Net post(String url, String ctype, byte[] body, String[] headers) {
        Net n = post0(url, ctype, body, headers, false);
        // 只在证书类失败时才降级信任重试（超时/拒绝再试一次只会让用户多等一倍时间）
        if (n.code == 0 && n.err != null && n.err.indexOf("证书") >= 0) {
            Net n2 = post0(url, ctype, body, headers, true);
            if (n2.code > 0 || n2.err.length() == 0) {
                Log.w(TAG, "TLS 常规校验失败，已用宽松信任重试成功: " + n.err);
                return n2;
            }
        }
        return n;
    }

    static Net post0(String url, String ctype, byte[] body, String[] headers, boolean trustAll) {
        Net n = new Net();
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) u.openConnection();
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
                    }}, new SecureRandom());
                    hs.setHostnameVerifier(new HostnameVerifier() {
                        public boolean verify(String h, SSLSession s) { return true; }
                    });
                } else {
                    ctx.init(null, null, null);
                }
                hs.setSSLSocketFactory(ctx.getSocketFactory());
            }
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", ctype);
            if (headers != null) {
                for (int i = 0; i + 1 < headers.length; i += 2) {
                    conn.setRequestProperty(headers[i], headers[i + 1]);
                }
            }
            if (body != null && body.length > 0) {
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            } else {
                conn.setFixedLengthStreamingMode(0);
                conn.getOutputStream().close();
            }
            n.code = conn.getResponseCode();
            InputStream in = n.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                byte[] tmp = new byte[2048];
                int k;
                while ((k = in.read(tmp)) > 0) bo.write(tmp, 0, k);
                in.close();
            }
            n.body = new String(bo.toByteArray(), "UTF-8");
            Log.i(TAG, "HTTP " + n.code + " <- " + url);
        } catch (Throwable t) {
            n.code = 0;
            n.err = briefErr(t);
            Log.w(TAG, "请求失败 " + url + " : " + t);
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable t) { }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------
    // 外部配置：sdcard 上的 asr.json 导入 / 模板导出
    // ------------------------------------------------------------------

    public static File dir(Context c) {
        File d = new File(Environment.getExternalStorageDirectory(), DIR_NAME);
        if (!d.exists()) {
            try { d.mkdirs(); } catch (Throwable t) { Log.w(TAG, "建目录失败 " + t); }
        }
        ensureReady(c, d);
        return d;
    }

    static boolean dirReady = false;

    /**
     * v4.13.8：目录首次可用时做两件事（后台跑，不挡界面）
     *  1丙：走设备内提权把目录 chmod 0777，电脑 adb push 才推得进来（失败静默，退回「推根目录再导入」）
     *  2甲：把根目录下的 asr.json / asr_template.json / asr.json.bak 复制进 voiceime 目录（旧文件保留不删）
     */
    static void ensureReady(final Context c, final File d) {
        if (dirReady) return;
        dirReady = true;
        new Thread(new Runnable() { public void run() {
            try {
                if (!d.exists()) d.mkdirs();
                String r = VkRoot.run("chmoddir");
                Log.i(TAG, "voiceime 目录 chmod 0777 = " + r);
                File root = Environment.getExternalStorageDirectory();
                copyIfMissing(new File(root, F_CFG), new File(d, F_CFG));
                copyIfMissing(new File(root, F_TPL), new File(d, F_TPL));
                copyIfMissing(new File(root, F_BAK), new File(d, F_BAK));
            } catch (Throwable t) {
                Log.w(TAG, "初始化 voiceime 目录失败 " + t);
            }
        }}).start();
    }

    static void copyIfMissing(File from, File to) {
        try {
            if (to.exists() && to.length() > 0) return;
            if (!from.exists() || from.length() == 0) return;
            copyFile(from, to);
            Log.i(TAG, "已迁移 " + from.getAbsolutePath() + " -> " + to.getAbsolutePath());
        } catch (Throwable t) {
            Log.w(TAG, "迁移失败 " + from.getAbsolutePath() + " : " + t);
        }
    }

    public static File cfgFile(Context c) {
        return new File(dir(c), F_CFG);
    }

    /**
     * v4.13.1：电脑推 asr.json 的候选路径，按优先级找。
     * v4.13.8：主位置改到 /sdcard/voiceime/asr.json。
     * 注意：App 建的 voiceime 目录默认 0775 属 media_rw，adb push 推不进去；
     * 所以在 dir() 里走一次提权 chmod 0777 放开（失败就退回「推根目录再点导入」）。
     */
    public static File[] cfgCandidates(Context c) {
        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
        return new File[]{
                new File(root, DIR_NAME + "/" + F_CFG),       // v4.13.8 主位置 /sdcard/voiceime/asr.json
                new File("/sdcard/" + DIR_NAME + "/" + F_CFG),
                new File(root, F_CFG),                        // 老位置 /sdcard/asr.json，兜底
                new File("/sdcard/" + F_CFG)
        };
    }

    /** 给界面/提示用：电脑该推到哪里 */
    public static String mainCfgPath(Context c) {
        return "/sdcard/" + DIR_NAME + "/" + F_CFG;
    }

    /** 从候选路径里找到第一份 asr.json 并导入。返回一句人话结果 */
    public static String importFile(Context c) {
        File[] fs = cfgCandidates(c);
        File f = null;
        for (int i = 0; i < fs.length; i++) {
            if (fs[i] != null && fs[i].exists()) { f = fs[i]; break; }
        }
        if (f == null) {
            return "没找到 asr.json。请推到这里：adb push asr.json "
                    + fs[0].getAbsolutePath() + "（或 " + mainCfgPath(c) + "）";
        }
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int k;
            while ((k = in.read(tmp)) > 0) bo.write(tmp, 0, k);
            in.close();
            String s = new String(bo.toByteArray(), "UTF-8").trim();
            if (!validCfg(s)) return "文件不是合法配置（缺 providers 数组）";
            saveCfg(c, s);
            try {
                JSONObject o = new JSONObject(s);
                if (o.has("punctKeep")) setPunctKeep(c, o.optBoolean("punctKeep", false));
            } catch (Throwable t) { }
            int n = profiles(c).size();
            // v4.13.8：不管从哪份导入，都在 voiceime 目录留一份归档
            try {
                File keep = new File(dir(c), F_CFG);
                if (!keep.getAbsolutePath().equals(f.getAbsolutePath())) writeTo(keep, s);
            } catch (Throwable t) {
                Log.w(TAG, "归档到 voiceime 目录失败 " + t);
            }
            Log.i(TAG, "已导入配置(" + f.getAbsolutePath() + ")，provider " + n + " 条");
            return "已导入 " + n + " 条接口（来源 " + f.getAbsolutePath() + "）";
        } catch (Throwable t) {
            Log.w(TAG, "导入失败 " + t);
            return "导入失败：" + briefErr(t);
        }
    }

    /** v4.13.8：模板统一写到 /sdcard/voiceime/asr_template.json */
    public static String writeTemplate(Context c) {
        String s = cfgJson(c);
        try {
            JSONObject o = new JSONObject(s);
            o.put("punctKeep", punctKeep(c));
            s = o.toString();
        } catch (Throwable t) { }
        String body = pretty(s);
        return writeTo(new File(dir(c), F_TPL), body);
    }

    static String writeTo(File f, String body) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(body.getBytes("UTF-8"));
            out.flush();
            out.close();
            return "已生成 " + f.getAbsolutePath();
        } catch (Throwable t) {
            Log.w(TAG, "写模板失败 " + f + " : " + t);
            return "写模板失败：" + briefErr(t);
        }
    }

    /** 老机器上 org.json 没有 toString(indent)，自己摊一下方便人读 */
    static String pretty(String json) {
        try {
            return new JSONObject(json).toString(2);
        } catch (Throwable t) {
            return json;
        }
    }

    // ------------------------------------------------------------------
    // v4.13.5：厂商名 / 配置文件写回 / 备份恢复
    // ------------------------------------------------------------------

    public static final String F_BAK = "asr.json.bak";

    /** 默认名（就是"没起名"的意思），出现这些名字时不算用户填的厂商名 */
    static boolean isDefaultName(String n) {
        if (n == null || n.trim().length() == 0) return true;
        String s = n.trim();
        return s.equals("百度短语音") || s.equals("OpenAI兼容") || s.equals("OpenAI 兼容")
                || s.equals("本地whisper") || s.equals("本地 whisper")
                || s.startsWith("未命名");
    }

    /**
     * 显示用的厂商名：
     * 配置里 name 不是默认名 → 就用 name（用户自己起的，最准）；
     * 否则按 endpoint 域名认（硅基流动 / DeepSeek / 月之暗面 …），认不出就露域名主体。
     */
    public static String vendorName(P p) {
        if (p == null) return "";
        if (!isDefaultName(p.name)) return p.name;
        String ep = p.endpoint == null ? "" : p.endpoint.toLowerCase();
        if (ep.length() == 0) return isDefaultName(p.name) ? "未命名" : p.name;
        String[][] map = {
                {"siliconflow", "硅基流动"}, {"deepseek", "DeepSeek"}, {"moonshot", "月之暗面"},
                {"dashscope", "阿里百炼"}, {"aliyun", "阿里云"}, {"openai.com", "OpenAI"},
                {"bigmodel", "智谱GLM"}, {"lingyiwanwu", "零一万物"}, {"volces", "火山引擎"},
                {"volcengine", "火山引擎"}, {"hunyuan", "腾讯混元"}, {"xfyun", "科大讯飞"},
                {"vop.baidu", "百度"}, {"aip.baidubce", "百度"}, {"groq", "Groq"},
                {"openrouter", "OpenRouter"}, {"together", "Together"}, {"fireworks", "Fireworks"},
                {"deepinfra", "DeepInfra"}, {"localhost", "本机"}, {"127.0.0.1", "本机"},
                {"192.168.", "本机"}, {"10.0.", "本机"}, {"gitee.ai", "GiteeAI"},
                {"modelscope", "魔搭"}, {"302.ai", "302.AI"}, {"aihubmix", "AiHubMix"},
                {"vertex", "Vertex"}, {"azure", "Azure"}
        };
        for (int i = 0; i < map.length; i++) if (ep.indexOf(map[i][0]) >= 0) return map[i][1];
        // 认不出：从 URL 里抠出主机名
        try {
            String t = p.endpoint.replace("https://", "").replace("http://", "");
            int k = t.indexOf('/');
            if (k > 0) t = t.substring(0, k);
            int c = t.indexOf(':');
            if (c > 0) t = t.substring(0, c);
            return t.length() > 0 ? t : "未命名";
        } catch (Throwable e) {
            return "未命名";
        }
    }

    /**
     * 把整份 JSON 写回 /sdcard/voiceime/asr.json，成功后刷新内存配置。
     * 5乙：每次保存前先把当前文件复制成 asr.json.bak（永远保留上一版）。
     */
    public static String saveJsonToFile(Context c, String json) {
        if (!validCfg(json)) return "配置不合法（providers 数组缺失或为空），没有保存";
        File d = dir(c);
        File main = new File(d, F_CFG);
        File bak = new File(d, F_BAK);
        String bakNote = "";
        try {
            if (main.exists() && main.length() > 0) {
                copyFile(main, bak);
                bakNote = "（上一版已存 " + F_BAK + "）";
            }
        } catch (Throwable t) {
            Log.w(TAG, "备份失败 " + t);
            bakNote = "（备份失败：" + briefErr(t) + "）";
        }
        String fileNote;
        try {
            String wr = writeTo(main, json);
            fileNote = wr.startsWith("已生成") ? ("已写 " + main.getAbsolutePath()) : wr;
        } catch (Throwable t) {
            Log.w(TAG, "写 asr.json 失败 " + t);
            fileNote = "文件写不进去（" + briefErr(t) + "）";
        }
        saveCfg(c, json);
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("punctKeep")) setPunctKeep(c, o.optBoolean("punctKeep", punctKeep(c)));
        } catch (Throwable t) { }
        Log.i(TAG, "配置已保存并生效，" + fileNote);
        return "已保存并生效" + bakNote + "；" + fileNote;
    }

    /** 用 asr.json.bak 恢复（写回内存配置 + 写回文件） */
    public static String restoreFromBak(Context c) {
        File root = Environment.getExternalStorageDirectory();
        File bak = new File(dir(c), F_BAK);
        if (!bak.exists() || bak.length() == 0) bak = new File(root, F_BAK);   // 旧位置兜底
        if (!bak.exists() || bak.length() == 0) {
            return "还没有备份：" + bak.getAbsolutePath() + " 不存在（第一次保存后才会生成）";
        }
        try {
            String s = readFile(bak);
            if (!validCfg(s)) return "备份文件内容不合法，没有恢复";
            String keep = s;                     // 先把备份原样存着，再写主文件
            File main = new File(dir(c), F_CFG);
            String wr = "";
            try { wr = writeTo(main, keep); } catch (Throwable t) { Log.w(TAG, "恢复写文件失败 " + t); }
            saveCfg(c, keep);
            try {
                JSONObject o = new JSONObject(keep);
                if (o.has("punctKeep")) setPunctKeep(c, o.optBoolean("punctKeep", punctKeep(c)));
            } catch (Throwable t) { }
            Log.i(TAG, "已用 asr.json.bak 恢复");
            return "已恢复成上一版" + (wr.startsWith("已生成") ? "" : "（但" + wr + "）");
        } catch (Throwable t) {
            Log.w(TAG, "恢复失败 " + t);
            return "恢复失败：" + briefErr(t);
        }
    }

    public static String readFile(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] tmp = new byte[4096];
        int k;
        while ((k = in.read(tmp)) > 0) bo.write(tmp, 0, k);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    static void copyFile(File from, File to) throws Exception {
        FileInputStream in = new FileInputStream(from);
        FileOutputStream out = new FileOutputStream(to);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
        out.close();
        in.close();
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** Key 打码：只露头尾各 4 位 */
    /** v4.13.6：标题统一成「自定义名称 · 厂商名」，名称空或与厂商同名时只显示一次 */
    public static String titleLine(P p) {
        if (p == null) return "";
        String nm = p.name == null ? "" : p.name.trim();
        String vn = vendorName(p);
        String head = nm.length() > 0 ? nm : p.typeName();
        if (vn.length() > 0 && !vn.equals(head)) head = head + " · " + vn;
        return head;
    }

    public static String maskKey(String k) {
        if (k == null || k.length() == 0) return "（空）";
        if (k.length() <= 10) return "****";
        return k.substring(0, 4) + "****" + k.substring(k.length() - 4);
    }

    static String cut(String s, int n) {
        if (s == null) return "";
        s = s.replace("\n", " ").replace("\r", " ");
        if (s.length() <= n) return s;
        return s.substring(0, n) + "…";
    }

    /** 顺手清一下各家都爱多给的空白/零宽字符，不动标点（是否剥标点由 VoiceIME.commit 决定） */
    static String clean(String s) {
        if (s == null) return "";
        s = s.replace("\u0000", "").replace("\u200b", "").replace("\ufeff", "");
        return s.trim();
    }
}
