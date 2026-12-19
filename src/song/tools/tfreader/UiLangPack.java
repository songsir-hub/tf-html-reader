package song.tools.tfreader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 2026-12-19 全语言菜单（A 方案）：非中英系统语言的 39 条 JS 朗读栏文案运行时翻译。
 *
 * 流程：MainActivity.onCreate 里异步调 {@link #ensure(Context, String, String[])}；
 *   1) 先看 SharedPreferences 是否已有该 tag 的词典缓存（键 tf_reader / ui_lang_dict_<tag>）；
 *   2) 无缓存则联网：以英文基准词表 enLabels[] 逐条 POST 到 MyMemory（免费）；
 *   3) 成功（失败条数 <= 5%）才落 SharedPreferences 缓存；失败静默保留英文回退。
 * JS 侧每次启动通过 AndroidTts.getUiDict() 取回 JSON 串，注入 UI_DICT[UI_LANG]。
 * 内置三语（zh-CN/en/zh-TW）不触发本类任何网络请求。
 */
public final class UiLangPack {
    private UiLangPack() {}

    private static final String PREF = "tf_reader";
    private static final String KEY_PREFIX = "ui_lang_dict_";

    /** JS 朗读栏 39 条的键名（与 assets/tts_bridge.js UI_DICT['en'] 同键同序）。 */
    public static String[] enKeys() {
        return new String[]{
            "playZh",
            "pause",
            "resume",
            "restart",
            "stop",
            "done",
            "stateReading",
            "stateStopped",
            "optAuto",
            "groupZh",
            "groupOther",
            "labelSpeed",
            "labelVoice",
            "labelExpand",
            "blackout",
            "blackoutOn",
            "blackoutTitle",
            "sessions",
            "seqPlay",
            "btnNote",
            "addBm",
            "addHl",
            "exportHl",
            "saved",
            "noSel",
            "bmList",
            "hlList",
            "empty",
            "jump",
            "del",
            "close",
            "resumed",
            "exportFail",
            "exportTitle",
            "bookLabel",
            "timeLabel",
            "hlEmpty",
            "langZh",
            "langEn"
        };
    }

    /** JS 朗读栏 39 条英文基准文案（与 UI_DICT['en'] 同序）。 */
    public static String[] enLabels() {
        return new String[]{
            "Read Chinese",
            "Pause",
            "Resume",
            "Re-read",
            "Stop",
            "Finished",
            "Reading · ",
            "Double-tap text to read · Reading stopped",
            "Auto",
            "Chinese zh",
            "Other",
            "Speed",
            "Voice",
            "Show reading controls / or double-tap the text",
            "Background playback",
            "Background playback ✓",
            "Screen stays on while reading by default; when on, audio continues with the screen off. Tap the screen to wake.",
            " languages",
            "Read in order",
            "Notes",
            "Bookmark",
            "Highlight",
            "Export highlights",
            "Saved",
            "Long-press to select text first",
            "Bookmarks",
            "Highlights",
            "(empty)",
            "Go",
            "Delete",
            "Close",
            "Resumed last reading position",
            "Export failed - check storage space",
            "Boya Reader - highlights",
            "Book: ",
            "Exported: ",
            "No highlights yet",
            "Chinese",
            "English"
        };
    }

    /** 该 tag 是否已有缓存词典 JSON（非空对象）。 */
    public static String cached(Context ctx, String tag) {
        if (ctx == null || tag == null || tag.length() == 0) return "";
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String s = sp.getString(KEY_PREFIX + tag, "");
            if (s == null) return "";
            if (s.trim().length() < 3) return "";
            return s;
        } catch (Throwable t) { return ""; }
    }

    /** 同步联网翻译并缓存。返回 {JS键: 译文} JSON 或 ""（失败）。须在后台线程调用。 */
    public static String fetchAndCache(Context ctx, String tag, String[] labels) {
        if (ctx == null || tag == null || tag.length() == 0 || labels == null || labels.length == 0) return "";
        String target = tag.split("-")[0].toLowerCase();
        if ("en".equals(target) || "zh".equals(target)) return "";
        String[] keys = enKeys();
        int n = Math.min(labels.length, keys.length);
        JSONObject dict = new JSONObject();
        int ok = 0, fail = 0;
        for (int i = 0; i < n; i++) {
            String label = labels[i];
            if (label == null || label.length() == 0) continue;
            String tr = translateOne(label, "en", target);
            try {
                if (tr != null && tr.length() > 0) {
                    dict.put(keys[i], tr);
                    ok++;
                } else {
                    dict.put(keys[i], label);
                    fail++;
                }
            } catch (Throwable ignored) { fail++; }
            try { Thread.sleep(120); } catch (InterruptedException ignored) {}
            if (fail >= 12 && fail * 10 > ok) break; // 配额耗尽早退
        }
        if (ok == 0) return "";
        if (fail * 20 > (ok + fail)) return ""; // 失败超 5%，不缓存半成品
        try {
            String json = dict.toString();
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_PREFIX + tag, json).commit();
            return json;
        } catch (Throwable t) { return ""; }
    }

    private static String translateOne(String text, String from, String to) {
        HttpURLConnection conn = null;
        try {
            String url = "https://api.mymemory.translated.net/get?q=" + URLEncoder.encode(text, "UTF-8")
                    + "&langpair=" + URLEncoder.encode(from + "|" + to, "UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Accept", "application/json");
            InputStream is = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONObject o = new JSONObject(sb.toString());
            Object rd = o.opt("responseData");
            if (!(rd instanceof JSONObject)) return null;
            String t = ((JSONObject) rd).optString("translatedText", "");
            if (t.length() == 0) return null;
            String lower = t.toLowerCase();
            if (lower.contains("mymemory warning") || lower.contains("query length limit") || lower.contains("used all available")) return null;
            return t;
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }
}
