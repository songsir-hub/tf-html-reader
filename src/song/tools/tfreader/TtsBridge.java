package song.tools.tfreader;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * JavascriptInterface exposed as window.AndroidTts, backed by native TextToSpeech.
 * The JS layer drives ONE utterance at a time; this class never owns a queue.
 */
public class TtsBridge {

    public interface StateListener {
        void onState(String text);
        /** No usable on-device TTS engine (or it supports neither Chinese nor
            English): the host should hide the reading UI entirely. */
        void onTtsUnavailable(String reason);
    }

    private final Activity act;
    private final WebView web;
    private final StateListener listener;
    private TextToSpeech tts;
    private volatile boolean ready = false;
    /* True only when the device actually has a TTS engine we can use. Cheap API-19
       boxes often ship none at all, so the reading UI must not be shown there. */
    private volatile boolean enginePresent = false;
    /* 2026-12-19 Song: 读取到的当前默认引擎包名（initEngine 绑定后回填）。 */
    private volatile String boundEnginePkg = "";
    private volatile String boundEngineLabel = "";
    /** 2026-12-19 Song: 实际绑定到的引擎是否 MultiTTS（离线神经音色来源）。
        看 getDefaultEngine() 的实际结果，不看 tts_default_synth（系统禁用后
        该设置可能仍指向 MultiTTS，但 bind 已回落到讯飞）。 */
    private volatile boolean multiTtsBound = false;
    /* API-19 compatibility flag. speak(String,int,Bundle,String), getVoices(),
       setVoice() and Voice were all added in API 21. On Android 4.4 a working
       engine (e.g. 讯飞语音引擎 3.0) can still speak, but calling those methods
       throws NoSuchMethodError. Guard them here instead of excluding the whole
       device by SDK version, so an installed engine is actually usable. */
    private static final boolean LEGACY =
            android.os.Build.VERSION.SDK_INT < 21;
    private final List<String[]> waiting = new ArrayList<String[]>();
    private final Set<String> live = new HashSet<String>();
    /* 2026-12-17 Song: onEnd 乱序保护。MultiTTS 引擎 onEnd 回调可能比 JS 侧
       fillWindow 的 speak 调用顺序还乱序到达（段 22 的 onEnd 先于段 20），
       导致 JS route() 里 s.queue[0].id !== id 不匹配 → 同段被重发 → 重复朗读。
       修法：按 speak 调用顺序记录 liveOrder，onEnd 只放行"最早未完成的段"；
       乱序到达的 onEnd 暂存到 outOfOrder，等最早段 complete 后再重放，
       保证 JS 收到的完成事件严格是 speak 顺序。 */
    private final LinkedHashSet<String> liveOrder = new LinkedHashSet<String>();
    private final Set<String> outOfOrder = new HashSet<String>();
    private final Set<String> cancelled = new HashSet<String>();
    private volatile String voiceOverride = null;
    /* Reconfiguring the engine (especially setLanguage) on EVERY sentence is a
       common source of audible gaps: some engines reload voice data there.
       Cache the effective configuration and reconfigure only when it changes. */
    private volatile String appliedCfg = null;
    private volatile float appliedRate = -1f;

    /* Voice choice persists in the SAME SharedPreferences the activity uses, so a
       picked neural voice (e.g. from TTS Server) survives app restart. Prefix with
       tts_ to avoid colliding with the activity's theme/tree/last_file keys. */
    private static final String PREF = "tf_reader";
    private static final String KEY_VOICE = "tts_voice_name";
    private static final String KEY_RATE = "tts_rate_idx";
    /* 1.6.5: per-language preferred voices, so a user can pick a male Chinese
       voice and a female English voice at the same time.
       Empty string = "auto" (let the engine match the sentence's own locale).
       2026-12-31: generalized from zh/en only to ANY base language
       (zh/en/ja/ko/ru/...); key = "tts_voice_" + base language code. The old
       tts_voice_zh / tts_voice_en keys stay valid (same naming). */
    private static final String KEY_VOICE_ZH = "tts_voice_zh";
    private static final String KEY_VOICE_EN = "tts_voice_en";
    private static final String KEY_VOICE_LANG_PREFIX = "tts_voice_";
    private final java.util.HashMap<String, String> langVoices = new java.util.HashMap<String, String>();
    /* 2026-12-31: 已提示过「引擎不支持该语言」的语种，避免每句都弹。 */
    private final Set<String> langWarned = new HashSet<String>();

    /** Base language code: "ja-JP"/"ja_JP" -> "ja", "zh-CN" -> "zh". */
    private static String baseLang(String lang) {
        if (lang == null) return "";
        String s = lang.trim().toLowerCase(Locale.US).replace('_', '-');
        int i = s.indexOf('-');
        if (i > 0) s = s.substring(0, i);
        return s;
    }

    /** Saved per-language default voice ("" = auto) for the sentence's language. */
    private String langVoice(String lang) {
        String v = langVoices.get(baseLang(lang));
        return v == null ? "" : v;
    }

    public TtsBridge(Activity act, WebView web, StateListener listener) {
        this.act = act;
        this.web = web;
        this.listener = listener;
        /* Restore the last picked voice before any speech is attempted. The JS
           layer also reads it to preselect the dropdown, but applying it here
           closes the race where the user hits play before the page script runs. */
        try {
            String saved = act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .getString(KEY_VOICE, "");
            if (saved != null && saved.length() > 0) voiceOverride = saved;
        } catch (Throwable ignored) {}
        /* 1.6.5: restore per-language preferred voices (empty = auto).
           2026-12-31: load ANY tts_voice_<lang> key (zh/en/ja/...). The legacy
           global key tts_voice_name (KEY_VOICE) is excluded — it is the old
           single-voice override, not a language bucket. */
        try {
            android.content.SharedPreferences sp =
                    act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE);
            java.util.Map<String, ?> all = sp.getAll();
            if (all != null) {
                for (java.util.Map.Entry<String, ?> e : all.entrySet()) {
                    String k = e.getKey();
                    if (k == null || !k.startsWith(KEY_VOICE_LANG_PREFIX)) continue;
                    if (KEY_VOICE.equals(k)) continue;
                    Object v = e.getValue();
                    if (!(v instanceof String)) continue;
                    String code = baseLang(k.substring(KEY_VOICE_LANG_PREFIX.length()));
                    if (code.length() > 0) langVoices.put(code, (String) v);
                }
            }
            /* 兼容旧字段读取：确保 zh/en 两个键一定被读进来。 */
            if (!langVoices.containsKey("zh")) {
                String zh = sp.getString(KEY_VOICE_ZH, "");
                langVoices.put("zh", zh == null ? "" : zh);
            }
            if (!langVoices.containsKey("en")) {
                String en = sp.getString(KEY_VOICE_EN, "");
                langVoices.put("en", en == null ? "" : en);
            }
        } catch (Throwable ignored) {}
        /* 2026-11-30 (Song): Android 4.4 is NO LONGER excluded by SDK version.
           A 讯飞语音引擎 3.0 install on a 4.4 handset was verified working in the
           system TTS settings, so the old blanket ban could only hide a working
           engine. A device with NO engine still takes the same hide-UI path via
           detectEngine() below, so the "no dead read buttons" guarantee holds. */
        /* Detect an engine BEFORE constructing TextToSpeech: on a device with no
           engine, construction only produces an error and a useless toast. Asking
           the PackageManager is synchronous and works on API 19. */
        enginePresent = detectEngine(act);
        if (!enginePresent) {
            notifyUnavailable("no-engine");
            return;
        }
        initEngine();
    }

    /* 2026-12-16 Song: 掉线自愈节流时间戳（见 restartEngine）。 */
    private volatile long lastRestartAt = 0L;

    /** 2026-12-19 Song: 重建代次。只有 restartEngine() 发起的那次 onInit 才回调
        __tfEngineReady；语言/音色变更经 stopEngine 走的是同一次 initEngine，
        waiting 重放已足够，不能再来一次 __tfEngineReady。 */
    private volatile boolean pendingRestart = false;

    /** 2026-12-16 Song: 创建/重建 TextToSpeech 绑定（构造函数与掉线自愈共用）。 */
    private void initEngine() {
        try {
            /* 2026-12-19 Song: 绑定后回填当前引擎包名（getDefaultEngine 返回实际
               绑定的引擎；settings 里的 tts_default_synth 可能已失效，仅作兜底）。 */
            tts = new TextToSpeech(act.getApplicationContext(), new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS) {
                        ready = true;
                        try { updateBoundEngineInfo(); } catch (Throwable ignored) {}
                        boolean wasRestart = pendingRestart;
                        pendingRestart = false;
                        /* Warm the engine up so getVoices() returns the full set on
                           implementations that lazy-load voice data. */
                        try { tts.setLanguage(Locale.getDefault()); } catch (Throwable ignored) {}
                        boolean replayed = false;
                        synchronized (waiting) {
                            for (String[] p : waiting) {
                                doSpeak(p[0], p[1], p[2], Float.parseFloat(p[3]));
                                replayed = true;
                            }
                            waiting.clear();
                        }
                        /* Push the now-available voice list to any page that has
                           already built its reading bar.
                           ★ 2026-12-19: waiting 重放与 __tfEngineReady 只能走一条。
                           restartEngine 期间 JS 已把当前 head 重发 → speak 进 waiting
                           （ready=false）→ 这里重放即可，若再调 __tfEngineReady，
                           JS 会把同一句再发一遍 → 双发/重复。
                           只有真正有在途会话且 waiting 为空时才需要 JS 补发。 */
                        try {
                            final String js = "if(window.__tfRefreshVoices)window.__tfRefreshVoices();"
                                    + (!isMultiTtsBound() ? "if(window.__tfNotMultiTts)window.__tfNotMultiTts();" : "")
                                    + (wasRestart && !replayed
                                        ? "if(window.__tfEngineReady)window.__tfEngineReady();" : "");
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {}
                                }
                            });
                        } catch (Throwable ignored) {}
                    } else {
                        /* An engine advertised itself but refuses to start (voice
                           data wiped, package disabled). Treat it as absent so the
                           UI hides the reading controls instead of tapping into
                           silence. */
                        enginePresent = false;
                        notifyUnavailable("init-failed");
                        return;
                    }
                    /* The engine exists but may ship no voice data at all: then
                       both Chinese and English synthesis run silently. Warn once,
                       but never hide the controls for this -- the page may be in
                       a language our probe never asked about. */
                    if (!languageUsable()) {
                        toast(I18n.t(R.string.tts_no_lang_pack));
                    }
                }
            });
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                /* The JS state machine does not need onStart. Dropping it removes
                   one UI-thread post + evaluateJavascript per sentence. */
                public void onStart(String id) { }
                public void onDone(String id) { complete(id, "end", ""); }
                public void onError(String id) { complete(id, "error", "synthesis-failed"); }
                public void onError(String id, int code) { complete(id, "error", "synthesis-failed"); }
            });
        } catch (Exception e) {
            enginePresent = false;
            notifyUnavailable("init-error");
            toast(I18n.t(R.string.tts_init_fail) + e.getMessage());
        }
    }

    /** 2026-12-16 Song: TTS 连接掉了就重建。华为/EMUI 省电会杀后台的 MultiTTS，
       阅读器还活着的 TextToSpeech 变成死连接（logcat: "not bound to TTS engine"：
       getVoices 空 → 设置下拉只剩「自动」；speak 全失败 → 读一两句就不读）。
       Android 的 TextToSpeech 不会自己重连，这里 shutdown 旧的再 new 一个新的
       （4 秒内最多一次，防止失败循环）。 */
    private void restartEngine() {
        long now = System.currentTimeMillis();
        if (now - lastRestartAt < 4000L) return;
        lastRestartAt = now;
        debugLog("restartEngine: TextToSpeech binding lost -> recreating");
        ready = false;
        appliedCfg = null;
        appliedRate = -1f;
        /* ★ 2026-12-19 断续重复根治（华为 MultiTTS 实测 restartEngine 连发）。
           重建前把在途的 id 全部记为"已取消"并清空 live/liveOrder/outOfOrder，
           否则旧引擎 tts.stop() 之后的 onDone/onError 会以 suppressed=false
           走到 complete → JS route 推进 → 又排下一句；同时 waiting 里积压的
           请求在 onInit 后会被重放 → 同一句念两遍（断续+重复）。
           重建期间的 speak 一律丢弃，交给 JS watchdog / 下一句正常推进处理。 */
        synchronized (live) {
            cancelled.addAll(live);
            live.clear();
            liveOrder.clear();
            outOfOrder.clear();
        }
        synchronized (waiting) { waiting.clear(); }
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Throwable ignored) {}
        tts = null;
        pendingRestart = true;
        initEngine();
    }

    @JavascriptInterface
    public void speak(final String id, final String text, final String lang, final double rate) {
        if (text == null || text.length() == 0) { complete(id, "end", ""); return; }
        if (!ready) {
            synchronized (waiting) {
                waiting.add(new String[]{id, text, lang, String.valueOf(rate)});
            }
            return;
        }
        doSpeak(id, text, lang, (float) rate);
    }

    /** 2026-12-19 Song: 读当前引擎身份。先用 getDefaultEngine()（Android 8+，
        实际绑定到的引擎）；老 API 或异常时回退到 settings 的 tts_default_synth。
        同时取包标签作显示名（查不到就用包名）。best effort，失败不抛。 */
    private void updateBoundEngineInfo() {
        String pkg = null;
        try {
            if (tts != null) pkg = tts.getDefaultEngine();
        } catch (Throwable ignored) {}
        if (pkg == null || pkg.length() == 0) {
            try {
                pkg = android.provider.Settings.Secure.getString(
                        act.getContentResolver(), "tts_default_synth");
            } catch (Throwable ignored) {}
        }
        if (pkg == null) pkg = "";
        boundEnginePkg = pkg;
        String label = pkg;
        if (pkg.length() > 0) {
            try {
                android.content.pm.PackageManager pm = act.getPackageManager();
                android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                CharSequence cs = pm.getApplicationLabel(ai);
                if (cs != null && cs.length() > 0) label = cs.toString();
            } catch (Throwable ignored) {}
        }
        boundEngineLabel = label;
        multiTtsBound = pkg.toLowerCase(Locale.US).startsWith("org.nobody.multitts");
    }

    /** 2026-12-19 Song: 当前是否 MultiTTS 引擎（本机离线神经音色来源）。 */
    private boolean isMultiTtsBound() {
        String p = boundEnginePkg == null ? "" : boundEnginePkg.toLowerCase(Locale.US);
        return p.startsWith("org.nobody.multitts");
    }

    /** Real system voices, grouped by language in the injected reading bar. */
    @JavascriptInterface
    public String getVoices() {
        JSONArray arr = new JSONArray();
        /* getVoices()/Voice are API 21+. On API 19 the engine still speaks via
           its language setting; an empty list keeps the JS bar on "Auto" rather
           than offering voices the platform cannot enumerate or select. */
        if (LEGACY) return arr.toString();
        try {
            if (ready && tts != null) {
                Set<Voice> vs = tts.getVoices();
                /* 2026-12-16 Song: 连接掉了 getVoices() 也返回 null（logcat:
                   "getVoices failed: not bound to TTS engine"）→ 触发重建。 */
                if (vs == null) restartEngine();
                else {
                    /* 2026-12-10: 「仅用离线音色」开关。
                       难点在于 Voice 对象**没有可靠的"是否联网"字段**——
                       getFeatures() 不含这项，isNetworkConnectionRequired()
                       在多数引擎上不可信（TTS Server 报 false 却要联网）。
                       所以不去识别"哪个音色联网"，而是换一个判据：
                         · 先问系统：当前默认 TTS 引擎是哪个包
                         · 若该引擎是 TTS Server 这类**外挂桥接引擎**，它的音色
                           全部来自远端，开启离线模式时一律不列
                         · 讯飞等**本机引擎**的音色照常列出
                       判断"是否桥接引擎"用包名白名单：已知的联网桥接器拉黑，
                       其余一律视为本机引擎（宁可多列，不误伤用户真能用的音色）。 */
                    boolean offlineOnly = isOfflineOnly();
                    /* 2026-12-12 修复 12-10 遗留编译错误：旧代码调用 isLocalEngine()，
                       但该方法已重构为 isLocalVoice(Voice)，调用点没跟着改，javac 报 cannot find symbol。
                       语义不变：离线模式关→全列；开→只列本机引擎的 voice（逐个判断）。 */
                    /* 2026-12-25 Song: MultiTTS neural 音色 getName() 返回空串
                       （音色信息在 getTagSet()/getLanguage()，name 字段没填）。
                       旧逻辑 vnm.length()==0 直接 continue → 4 个 neural 音色
                       （云希/晓晓/Aria/Guy）全被过滤，下拉只剩 generic zh 占位。
                       修：MultiTTS 引擎下空 name 用 locale 当 name（MultiTTS 每个
                       neural 音色 locale 唯一：zh-CN→云希、zh-TW→晓晓、en-US→Aria），
                       并记 tagSet 第 1 项作辅助标识。非 MultiTTS 引擎保持原过滤。 */
                    boolean multi = isMultiTtsBound();
                    for (Voice v : vs) {
                        if (offlineOnly && !isLocalVoice(v)) continue;
                        String vnm = v.getName();
                        Locale vloc = v.getLocale();
                        if (vnm == null || vnm.length() == 0 || "NOT_SET".equals(vnm)) {
                            /* NOT_SET 哨兵：任何引擎都跳过（OPPO 实测选中没声音） */
                            if ("NOT_SET".equals(vnm)) continue;
                            /* 空 name：MultiTTS neural 音色兜底，非 MultiTTS 保持过滤 */
                            if (!multi) continue;
                            if (vloc == null) continue;
                            vnm = "microsoft_" + vloc.toString() + "Neural";
                        }
                        JSONObject o = new JSONObject();
                        o.put("name", vnm);
                        o.put("lang", vloc == null ? "" : vloc.toString());
                        o.put("voiceURI", vnm);
                        o.put("localService", true);
                        /* getTagSet() 是 API 26+ 方法，而 CI 用较低 API 的 android.jar 编译；
                           静态调用会 javac "cannot find symbol"（即使包在 try/catch 里）。
                           改走反射：编译期不依赖该符号，运行时支持就取标签，不支持安全跳过。 */
                        try {
                            java.lang.reflect.Method gm = v.getClass().getMethod("getTagSet");
                            Object tagObj = gm.invoke(v);
                            if (tagObj instanceof java.util.Set) {
                                java.util.Set<?> tags = (java.util.Set<?>) tagObj;
                                if (!tags.isEmpty()) {
                                    Object first = tags.iterator().next();
                                    if (first != null) o.put("tag", String.valueOf(first));
                                }
                            }
                        } catch (Throwable ignored) {}
                        arr.put(o);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    /* ===== 2026-12-10: 「仅用离线音色」开关 =====
       用户诉求：把联网音色"模糊处理"掉，让不联网也能用。实现取的是更诚实的路子——
       不隐藏功能、不伪造能力，只是**在音色列表里不列出联网引擎的音色**，并在设置里
       如实说明。这样用户装了 TTS Server 也不会困惑"为什么音色少了"，因为他自己
       开了这个开关。

       已知的联网桥接引擎包名。这个名单不追求完备——列在这里的都是"音色全靠远端
       合成"的桥接器；不在名单里的一律按本机引擎处理（宁可多列，不误伤）。
       若日后发现新的桥接器，往这里加一行即可。 */
    private static final String[] ONLINE_BRIDGE_PKGS = {
            "com.github.jing332.tts_server_android",   /* TTS Server */
            "com.github.jing332.ttsserver",
            "jing332.tts",
    };

    private static final String KEY_OFFLINE_ONLY = "tts_offline_only";

    /** Is the "offline voices only" switch on? Default OFF so existing users see
        no change until they opt in. */
    private boolean isOfflineOnly() {
        try {
            return act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .getBoolean(KEY_OFFLINE_ONLY, false);
        } catch (Throwable e) { return false; }
    }

    /** True when the default TTS engine is NOT a known online bridge. An engine we
        cannot identify is treated as local: showing one extra voice is harmless,
        hiding a voice the user actually needs is not. */
    private boolean isLocalVoice(Voice v) {
        try {
            String def = android.provider.Settings.Secure.getString(
                    act.getContentResolver(), "tts_default_synth");
            if (def == null || def.length() == 0) return true;
            String d = def.toLowerCase(Locale.US);
            for (String bad : ONLINE_BRIDGE_PKGS) {
                if (d.equals(bad) || d.startsWith(bad)) {
                    /* The default engine IS the bridge -> none of its voices are
                       local, whatever the Voice object claims. */
                    return false;
                }
            }
            return true;
        } catch (Throwable e) { return true; }
    }

    @JavascriptInterface
    public boolean getOfflineOnly() { return isOfflineOnly(); }

    /** Persist the switch. The page calls this, then re-reads getVoices() so the
        dropdown rebuilds against the new filter immediately. */
    @JavascriptInterface
    public void setOfflineOnly(boolean on) {
        try {
            act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_OFFLINE_ONLY, on).commit();
        } catch (Throwable ignored) {}
    }

    @JavascriptInterface
    public void setVoice(String name) {
        /* 1.6.6: the reading-bar voice dropdown is a TEMPORARY override for the
           current session only -- it must NOT clobber the per-language default
           the user set in the settings panel. So setVoice writes memory state
           only (no commit). The remembered default lives in setVoiceFor()
           (KEY_VOICE_ZH / KEY_VOICE_EN) and survives restarts. doSpeak() applies
           a temporary voiceOverride ahead of the per-language default. */
        voiceOverride = (name == null || name.length() == 0) ? null : name;
    }

    /** JS reads this once at startup to preselect the voice dropdown. Returns ""
        when the user never picked one (Auto). */
    @JavascriptInterface
    public String getSavedVoice() {
        try {
            android.content.SharedPreferences sp = act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE);
            String g = sp.getString(KEY_VOICE, "");
            if (g != null && g.length() > 0) return g;
            /* 1.6.6: the global temp voice is no longer persisted (setVoice is
               memory-only), so preselect from the settings-panel default instead.
               Chinese default wins when both are set; otherwise English. */
            String zh = sp.getString(KEY_VOICE_ZH, "");
            if (zh != null && zh.length() > 0) return zh;
            String en = sp.getString(KEY_VOICE_EN, "");
            if (en != null && en.length() > 0) return en;
            return "";
        } catch (Throwable e) { return ""; }
    }

    /* 1.6.5: per-language preferred voice. JS settings panel calls this with
       a base language code (zh/en/ja/ko/...) and a voice name ("" = auto).
       Persisted under tts_voice_<lang> and applied in doSpeak() ahead of the
       legacy global voiceOverride. 2026-12-31 generalized from zh/en only. */
    @JavascriptInterface
    public void setVoiceFor(String lang, String name) {
        String code = baseLang(lang);
        if (code.length() == 0) return;
        String n = (name == null) ? "" : name;
        langVoices.put(code, n);
        try {
            act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_VOICE_LANG_PREFIX + code, n)
                    .commit();
        } catch (Throwable ignored) {}
    }

    /** Returns the persisted per-language voice for any base language code ("" = auto). */
    @JavascriptInterface
    public String getSavedVoiceFor(String lang) {
        String code = baseLang(lang);
        if (code.length() == 0) return "";
        String v = langVoices.get(code);
        if (v != null) return v;
        try {
            return act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .getString(KEY_VOICE_LANG_PREFIX + code, "");
        } catch (Throwable e) { return ""; }
    }

    /** Persist the reading rate index so the whole reading setup is remembered. */
    @JavascriptInterface
    public void saveRate(int idx) {
        try {
            act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .edit().putInt(KEY_RATE, idx).commit();
        } catch (Throwable ignored) {}
    }

    @JavascriptInterface
    public int getSavedRate() {
        try {
            return act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .getInt(KEY_RATE, -1);
        } catch (Throwable e) { return -1; }
    }

    /** v1.5.0: UI language for the injected JS bar. Book text language is separate.
     *  2026-12-19 全语言：返回完整 BCP-47 tag（ja-JP、de-DE…），不再只认三语。 */
    @JavascriptInterface
    public String getUiLanguage() {
        String setting = "";
        try {
            setting = act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .getString("ui_lang", "");
        } catch (Throwable ignored) {}
        return I18n.langCode(act, setting);
    }

    /* ===== 2026-12-01: reading state store (P0 resume / P1 bookmarks / P2 highlights) =====
       A single string-keyed store inside the existing tf_reader preferences.
       The JS layer owns the JSON format; native code only persists opaque text.
       This keeps API 19 compatible (no androidx / no new Android APIs). */
    @JavascriptInterface
    public String getStore(String key) {
        try {
            if (key == null || key.length() == 0) return "";
            String v = act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .getString("store_" + key, "");
            return v == null ? "" : v;
        } catch (Throwable e) { return ""; }
    }

    @JavascriptInterface
    public void setStore(String key, String value) {
        try {
            if (key == null || key.length() == 0) return;
            /* apply(), not commit(): this is written on every spoken sentence, and
               a synchronous disk flush there is a visible stutter on old phones.
               Losing the last position on a hard kill is harmless. */
            act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .edit().putString("store_" + key, value == null ? "" : value).apply();
        } catch (Throwable ignored) {}
    }

    /** Export highlighted passages as a UTF-8 .md file in the app's external
        files directory (no storage permission required on any API level).
        Returns the absolute path so the page can show it to the user. */
    @JavascriptInterface
    public String exportText(String name, String text) {
        try {
            /* getExternalFilesDir() is null when no external storage is mounted
               (some 4.4 phones boot without one); fall back to internal storage
               instead of failing the export outright. */
            File base = act.getExternalFilesDir(null);
            if (base == null) base = act.getFilesDir();
            File dir = new File(base, "notes");
            if (!dir.exists()) dir.mkdirs();
            /* Build the file name by hand instead of with a regex. A hyphen inside
               a Java character class needs a double backslash, and backslash-u
               sequences are translated by the COMPILER before parsing, even in
               comments -- a trap worth avoiding entirely. Plain char tests have
               no such hazard and stay readable. */
            String src = (name == null || name.length() == 0) ? "highlights" : name;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < src.length() && sb.length() < 80; i++) {
                char c = src.charAt(i);
                boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9') || c == '_' || c == '-'
                        || (c >= 0x4e00 && c <= 0x9fff);
                sb.append(ok ? c : '_');
            }
            if (sb.length() == 0) sb.append("highlights");
            String safe = sb.toString();
            File out = new File(dir, safe + ".md"); // 2026-12-22: Markdown export
            FileOutputStream fos = new FileOutputStream(out, false);
            try { fos.write((text == null ? "" : text).getBytes("UTF-8")); }
            finally { fos.close(); }
            final String msg = out.getAbsolutePath();
            act.runOnUiThread(new Runnable() {
                public void run() { Toast.makeText(act, msg, Toast.LENGTH_LONG).show(); }
            });
            return msg;
        } catch (Throwable e) { return ""; }
    }

    /** Lets the injected bar mirror its state into the native status line. */
    @JavascriptInterface
    public void onState(final String text) {
        if (listener == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() { listener.onState(text); }
        });
    }

    /* v1.3.9: the activity's "黑屏朗读" switch is the single source of truth.
       lastKeepOn remembers what the page last asked for, so waking the screen
       restores the flag immediately instead of waiting for the next event. */
    private volatile boolean blackout = false;
    private volatile boolean lastKeepOn = false;

    /** Called by MainActivity when the global black-screen switch changes, and
        by the injected bridge button through the same JS interface. */
    @JavascriptInterface
    public void setBlackout(boolean on) {
        blackout = on;
        if (on) clearScreenLock();
        else setScreenLock(lastKeepOn);
    }

    /** Keep the screen on while reading / playing, or release it so the device
        can sleep. The global black-screen switch always wins.
        2026-12-08 (Song): the page reports "is a session playing" on every state
        change, but TTS Server's async 401 retry can make a session flap to
        false for a moment while audio is actually still flowing, and that flap
        briefly cleared FLAG_KEEP_SCREEN_ON -> the screen slept mid-reading. So
        we LATCH: once a playing session has turned the screen lock on, we only
        release it on an EXPLICIT stop request that is NOT followed by a new
        "playing=true" within the grace window. A simple latch that only turns
        OFF when the page says playing=false AND no utterance is in flight. */
    private volatile boolean readingLatched = false;
    @JavascriptInterface
    public void setScreenLock(final boolean keepOn) {
        lastKeepOn = keepOn;
        /* Latch ON as soon as the page says a session is playing. */
        if (keepOn) readingLatched = true;
        /* Only release when the page says stop AND the engine has no live
           utterance in flight (avoids the 401-retry flap from sleeping us). */
        if (!keepOn && engineIdle()) {
            readingLatched = false;
        }
        final boolean effective = (readingLatched || keepOn) && !blackout;
        if (act == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    android.view.Window w = act.getWindow();
                    if (w == null) return;
                    if (effective) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } catch (Throwable ignored) {}
            }
        });
    }
    /* Timestamp of the last doSpeak(), so the keep-on latch only releases when
       the engine has been quiet for a while (a TTS-Server 401 retry keeps the
       watchdog re-reading, so "quiet" is a reliable "really stopped" signal). */
    private volatile long lastSpeakAt = 0L;
    /** True when no utterance is in the native queue AND we have not spoken in
        the last 30s -- i.e. genuinely stopped, not mid-401-retry. A transient
        playing=false during a 401 retry does NOT count as idle (live may be
        empty for a beat while the next utterance is queued), so the latch holds
        and the screen does not sleep mid-reading. */
    private boolean engineIdle() {
        try {
            long quietMs = System.currentTimeMillis() - lastSpeakAt;
            if (quietMs < 30000L) return false;   /* spoke recently -> not idle */
            synchronized (live) {
                return live.isEmpty();
            }
        } catch (Throwable t) {
            return true;
        }
    }

    /** Release the keep-screen-on flag from the native side (page navigation / destroy). */
    public void clearScreenLock() {
        if (act == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    android.view.Window w = act.getWindow();
                    if (w != null) w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } catch (Throwable ignored) {}
            }
        });
    }

    private void doSpeak(String id, String text, String lang, float rate) {
        try {
            /* 1.6.5: prefer a per-language voice when the user set one in the
               settings panel (Chinese voice for Chinese sentences, English voice
               for English sentences). Empty = auto, so fall back to the legacy
               single global voiceOverride, then to engine auto-matching. */
            /* 1.6.6: a TEMPORARY voice picked in the reading bar (voiceOverride,
               memory-only, set by setVoice()) wins for the current session. When
               the user has not picked a temporary voice this session, fall back
               to the per-language default set in the settings panel
               (setVoiceFor() -> zhVoiceOverride/enVoiceOverride, persisted), then
               to engine auto-matching. */
            String langKey = (lang == null) ? "" : lang;
            /* 2026-12-30 Song: 日语等非中英语种。旧代码 isZh=false → 走
               enVoiceOverride（空），MultiTTS 引擎在 setLanguage(ja-JP) 后
               仍用中文 voice 合成日语文本 → 日语念成中文腔。
               修（2026-12-31 泛化）：任何语种都按自己语种取「设置里为该语种
               选定的默认音色」（langVoices，key=base lang），没有再交给引擎
               setLanguage 自动匹配。中文音色只对中文句生效，不会串台。 */
            String perLang = (voiceOverride == null)
                    ? langVoice(langKey)
                    : voiceOverride;
            String override = (perLang != null && perLang.length() > 0) ? perLang : null;
            Locale loc = parseLocale(lang);
            /* 2026-11-16 fix: the cache key must carry BOTH the voice AND the
               language. The old "V:" + override form was constant for a whole
               app session once the user picked a concrete voice, so a language
               switch never reconfigured the engine: English paragraphs were
               read by a Chinese voice, which spells short Latin tokens out
               letter by letter. Language now always wins; a chosen voice is a
               preference WITHIN its own language only. */
            String cfgKey = "L:" + langKey + "|V:" + (override == null ? "" : override);

            /* setLanguage()/setVoice() can reload voice data synchronously on some
               engines. Re-running them for every sentence inserts an audible gap
               between sentences. Only reconfigure when the key actually changes
               (new session, new voice, or a language switch). */
            if (!cfgKey.equals(appliedCfg)) {
                /* 2026-12-16 Song: 新装机「未设置旁白发音人」一劳永逸修复。
                   旧代码不管有没有真的挑到音色都 appliedCfg=cfgKey，于是首句
                   getVoices() 还没就绪 / 存档音色名在新引擎里找不到时，后面所有句子
                   都跳过选声，永远卡在未设置旁白。这里记录本次是否真的解析成功，
                   没成功就留着 cfg 不标记，下一句重试；找到替代音色后还会写回存档。 */
                boolean voiceResolved = true;
                /* Establish the language first and UNCONDITIONALLY. A Voice carries
                   its own locale; applying it afterwards can undo this. The voice
                   block below therefore only applies a voice that is not known to
                   be of a different language — see the graded rules there. */
                /* 2026-12-31: setLanguage() 返回码必须检查——引擎缺该语种数据时不抛异常，
                   只返回 LANG_MISSING_DATA(-1)/LANG_NOT_SUPPORTED(-2)。旧代码 try/catch
                   只看异常 → 静默沿用上一语种（如选印地语却用中文音）。判 < LANG_AVAILABLE
                   即不支持：回退 en（目标为 zh 则回退 zh），并每语种提示一次。 */
                boolean langSupported = false;
                try {
                    int lr = tts.setLanguage(loc);
                    langSupported = lr >= TextToSpeech.LANG_AVAILABLE;
                } catch (Throwable t) {
                    langSupported = false;
                }
                if (!langSupported) {
                    try {
                        int lr2 = tts.setLanguage("zh".equals(loc.getLanguage()) ? Locale.US : Locale.CHINA);
                        if (lr2 < TextToSpeech.LANG_AVAILABLE) {
                            try { tts.setLanguage(Locale.US); } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                    warnLangUnsupported(loc);
                }
                /* 2026-12-10 (Song): 用户报「联网的英文音色不可选，英文念成中文腔」。
                   根因是 11-16 那次修复设的规则——「音色的 locale 必须和句子语种一致，
                   否则不套用」——假定了音色的 locale 声明可信。但 TTS Server 转发微软
                   神经语音时，英文音色常被报成 zh-CN 或空 locale，于是被这条规则拦在
                   英文句子之外，回落到系统中文引擎，反而又变回中文腔。

                   同一症状修过一次却换个引擎就复发，是因为判据依赖上游"诚实上报"。
                   现改为**分级降级**，不再用单一判据一票否决：
                     ① locale 明确一致                —— 最可信，直接用
                     ② locale 未声明（空/无）         —— 用户既然在设置里显式选中了它，
                        就认这个选择；引擎自己会按 setLanguage 的结果合成
                     ③ locale 明确不一致              —— 不套用（11-16 的教训：中文音色
                        念英文会把字母逐个拼读），交给引擎按 setLanguage 自行匹配
                   即：只在「明确说了是别的语言」时才否决，不再因为「没说清楚」就丢弃。
                   这既保住 11-16 的成果，又不再误杀 locale 报错的英文音色。 */
                if (!LEGACY && ready) {
                    try {
                        Set<Voice> vs = tts.getVoices();
                        /* 引擎刚绑定时音色表可能还是空的：本句不标记已配置，下句重试，
                           避免"首句没挑到音色 → 以后再也不挑"。 */
                        if (vs == null || vs.isEmpty()) voiceResolved = false;
                        if (override != null) {
                            if (vs != null) {
                                Voice pick = null;        /* ① locale 明确一致 */
                                Voice undeclared = null;  /* ② locale 为空，认用户的选择 */
                                Voice multiPick = null;   /* 2026-12-25: MultiTTS 空 name 按 locale 匹配 */
                                boolean multi = isMultiTtsBound();
                                for (Voice v : vs) {
                                    if ("NOT_SET".equals(v.getName())) continue; /* 2026-12-19: 哨兵占位 */
                                    String vn = v.getName() == null ? "" : v.getName();
                                    Locale vl = v.getLocale();
                                    boolean localeEmpty = (vl == null || vl.getLanguage() == null
                                            || vl.getLanguage().isEmpty());
                                    /* 2026-12-25 Song: MultiTTS neural 音色 name 为空，
                                       按「microsoft_<locale>Neural」约定名匹配；
                                       匹配后取该 voice 对象（setVoice 用对象，不用名字）。 */
                                    if (multi && vn.length() == 0 && !localeEmpty) {
                                        String want = "microsoft_" + vl.toString() + "Neural";
                                        if (want.equals(override) || vl.getLanguage().equalsIgnoreCase(loc.getLanguage())) {
                                            multiPick = v;
                                        }
                                    }
                                    if (!override.equals(vn)) continue;
                                    if (localeEmpty) {
                                        undeclared = v;
                                    } else if (vl.getLanguage().equalsIgnoreCase(loc.getLanguage())) {
                                        pick = v;
                                    }
                                    /* locale 明确是别的语言：两个变量都不设，等于否决（③）。 */
                                    break;   /* 同名音色只有一个，找到即止 */
                                }
                                if (pick != null) tts.setVoice(pick);
                                else if (multiPick != null) tts.setVoice(multiPick);
                                else if (undeclared != null) tts.setVoice(undeclared);
                                else if (!vs.isEmpty()) {
                                    /* 2026-12-16 Song: 存档音色名在当前引擎不存在（常见于
                                       新装机 / 换了 TTS 引擎，旧名是 TTS Server 的
                                       microsoft_xxx），旧代码静默不设 voice → 引擎弹
                                       「未设置旁白发音人」。挑一个同语种的，并写回存档，
                                       下次启动直接用正确的名字。 */
                                    Voice auto = pickAutoVoice(vs, loc);
                                    if (auto != null) {
                                        tts.setVoice(auto);
                                        /* 2026-12-30 Song: 旧代码 isZh ? "zh" : "en" 会把
                                           ja-KO 等自动挑到的音色写进 en 存档，污染英文设置。
                                           2026-12-31：langVoices 已泛化为按语种分键
                                           (tts_voice_<base>)，任何语种回写都写进自己
                                           语种的键，不会再污染英文设置。 */
                                        try {
                                            String al = loc.getLanguage();
                                            if ("zh".equalsIgnoreCase(al)) setVoiceFor("zh", auto.getName());
                                            else if ("en".equalsIgnoreCase(al)) setVoiceFor("en", auto.getName());
                                            else if (al != null && al.length() > 0) setVoiceFor(al, auto.getName());
                                        } catch (Throwable ignored) {}
                                    } else voiceResolved = false;
                                }
                            }
                        } else if (vs != null) {
                            /* 2026-12-15 Song: 「自动」兜底。MultiTTS 这类引擎在没设过
                               音色（也没设「旁白发音人」）时没有可用的默认 voice：
                               setLanguage 之后 getVoice() 仍为空 / NOT_SET 哨兵，
                               speak 要么静默失败、要么弹「未设置旁白发音人」。这里替
                               用户从引擎音色里挑一个与句子语种一致的 setVoice() 一次；
                               引擎已给出正常当前音色时原样不动，保持「自动」语义。 */
                            Voice cur = null;
                            try { cur = tts.getVoice(); } catch (Throwable ignored) {}
                            boolean curBad = (cur == null);
                            if (!curBad) {
                                String cn = cur.getName() == null ? "" : cur.getName();
                                Locale cl = cur.getLocale();
                                if (cn.toUpperCase(Locale.US).contains("NOT_SET")
                                        || cl == null || cl.getLanguage() == null
                                        || cl.getLanguage().isEmpty()
                                        || !cl.getLanguage().equalsIgnoreCase(loc.getLanguage())) {
                                    curBad = true;
                                }
                            }
                            if (curBad) {
                                Voice auto = pickAutoVoice(vs, loc);
                                if (auto != null) tts.setVoice(auto);
                                else if (!vs.isEmpty()) voiceResolved = false;
                            }
                        }
                    } catch (Throwable ignored) {
                        voiceResolved = false;   /* 取音色出错也留待下句重试 */
                    }
                }
                /* 没解析到可用音色就不标记已配置：下一句会重新 pickAutoVoice，
                   直到引擎音色表就绪 / 换到能用的音色为止（新装机关键修复）。 */
                if (voiceResolved) appliedCfg = cfgKey;
            }

            float r = rate;
            if (r < 0.5f) r = 0.5f;
            /* 2026-12-16 Song: RATES 加了 3.0× 档，上限从 2.0 放到 3.0
               （不改这里的话 3.0 会被钳回 2.0，选了等于没选）。 */
            if (r > 3.0f) r = 3.0f;
            if (r != appliedRate) {
                tts.setSpeechRate(r);
                appliedRate = r;
            }
            synchronized (live) {
                live.add(id);
                liveOrder.add(id);          /* 记录 speak 调用顺序，供 onEnd 乱序保护 */
            }
            lastSpeakAt = System.currentTimeMillis();   /* keeps the screen-on latch alive */
            int res;
            if (LEGACY) {
                /* speak(String,int,Bundle,String) is API 21+. API 19 must use the
                   deprecated HashMap overload; KEY_PARAM_UTTERANCE_ID still carries
                   our id into UtteranceProgressListener callbacks, so the JS state
                   machine sees end/error exactly as it does on modern devices. */
                HashMap<String, String> params = new HashMap<String, String>();
                params.put(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id);
                res = tts.speak(text, TextToSpeech.QUEUE_ADD, params);
            } else {
                Bundle b = new Bundle();
                res = tts.speak(text, TextToSpeech.QUEUE_ADD, b, id);
            }
            if (res != TextToSpeech.SUCCESS) {
                /* 2026-12-16 Song: speak 返回错误（连接死了就是 "not bound to TTS
                   engine"）→ 报本句失败并重建连接；JS watchdog 重试时用新绑定。 */
                complete(id, "error", "synthesis-failed");
                restartEngine();
            }
        } catch (Throwable e) {
            /* Throwable, not Exception: an engine that dies on a pathological
               sentence can surface as an Error (AssertionError from a broken
               vendor engine, OOME on a huge span). Letting that escape would
               crash the whole app — which is what "读了几段之后系统弹出错" looks
               like. A failed sentence is survivable: report it and let the JS
               queue move on. */
            debugLog("doSpeak failed: " + e);
            complete(id, "error", "synthesis-failed");
            restartEngine();
        }
    }

    /** Parse a BCP-47 (or legacy underscore) locale tag into a Locale, with
        sensible fallbacks so an unknown tag never crashes the engine. */
    private static Locale parseLocale(String lang) {
        if (lang == null || lang.length() == 0) return Locale.CHINA;
        try {
            Locale l = Locale.forLanguageTag(lang.replace('_', '-'));
            if (l != null && !l.getLanguage().isEmpty()) return l;
        } catch (Throwable ignored) {}
        String low = lang.toLowerCase(Locale.US);
        if (low.startsWith("en")) return Locale.US;
        if (low.startsWith("ja")) return Locale.JAPAN;
        if (low.startsWith("ko")) return Locale.KOREA;
        if (low.startsWith("zh")) return Locale.CHINA;
        if (low.startsWith("fr")) return Locale.FRANCE;
        if (low.startsWith("de")) return Locale.GERMANY;
        if (low.startsWith("ru")) return new Locale("ru", "RU");
        if (low.startsWith("es")) return new Locale("es", "ES");
        if (low.startsWith("el")) return new Locale("el", "GR");
        if (low.startsWith("pt")) return new Locale("pt", "PT");
        if (low.startsWith("hi")) return new Locale("hi", "IN");
        if (low.startsWith("ar")) return new Locale("ar", "SA");
        if (low.startsWith("th")) return new Locale("th", "TH");
        if (low.startsWith("he")) return Locale.forLanguageTag("he-IL");
        return Locale.CHINA;
    }

    /** 2026-12-31: 引擎不支持该语种时提示用户（每语种一次）。 */
    private void warnLangUnsupported(Locale loc) {
        final String code = (loc == null || loc.getLanguage() == null) ? "" : loc.getLanguage();
        synchronized (langWarned) {
            if (!langWarned.add(code)) return;
        }
        debugLog("setLanguage unsupported: " + code + " -> fallback");
        try {
            final String msg = String.format(I18n.t(R.string.toast_lang_unsupported), code);
            act.runOnUiThread(new Runnable() {
                public void run() { Toast.makeText(act, msg, Toast.LENGTH_LONG).show(); }
            });
        } catch (Throwable ignored) {}
    }

    /** 2026-12-31: 空 locale 音色的名字/标签线索→语种（如 Xiaoxiao→zh、Keita→ja）。
        用于 pickAutoVoice 弱候选的语种校验，避免印地语段落挑到中文空 locale 音色。 */
    private static boolean voiceHintsLang(Voice v, String want) {
        String nm = v.getName() == null ? "" : v.getName();
        String tag = "";
        try {
            java.lang.reflect.Method gm = v.getClass().getMethod("getTagSet");
            Object tagObj = gm.invoke(v);
            if (tagObj instanceof java.util.Set) {
                for (Object o : (java.util.Set<?>) tagObj) { if (o != null) { tag = String.valueOf(o); break; } }
            }
        } catch (Throwable ignored) {}
        String s = (nm + " " + tag).toLowerCase(Locale.US).trim();
        if (s.length() == 0) return false;
        String w = want == null ? "" : want.toLowerCase(Locale.US);
        if ("zh".equals(w)) return s.contains("zh") || s.contains("chinese") || s.contains("xiaoxiao") || s.contains("yunxi") || s.contains("huihui") || s.contains("yaoyao") || s.contains("kangkang");
        if ("en".equals(w)) return s.contains("en-") || s.contains("en_") || s.contains("english") || s.contains("aria") || s.contains("guy") || s.contains("jenny") || s.contains("andrew") || s.contains("david") || s.contains("zira");
        if ("ja".equals(w)) return s.contains("ja-") || s.contains("ja_") || s.contains("japanese") || s.contains("keita") || s.contains("nanami") || s.contains("haruka");
        if ("ko".equals(w)) return s.contains("ko-") || s.contains("ko_") || s.contains("korean") || s.contains("heami") || s.contains("sunhi");
        if ("ru".equals(w)) return s.contains("ru-") || s.contains("ru_") || s.contains("russian") || s.contains("svetlana") || s.contains("dmitry");
        if ("el".equals(w)) return s.contains("el-") || s.contains("el_") || s.contains("greek") || s.contains("athina");
        if ("fr".equals(w)) return s.contains("fr-") || s.contains("fr_") || s.contains("french") || s.contains("denise") || s.contains("henri");
        if ("de".equals(w)) return s.contains("de-") || s.contains("de_") || s.contains("german") || s.contains("katja") || s.contains("conrad");
        if ("es".equals(w)) return s.contains("es-") || s.contains("es_") || s.contains("spanish") || s.contains("elvira") || s.contains("alvaro");
        if ("ar".equals(w)) return s.contains("ar-") || s.contains("ar_") || s.contains("arabic") || s.contains("hoda") || s.contains("naayf");
        if ("hi".equals(w)) return s.contains("hi-") || s.contains("hi_") || s.contains("hindi") || s.contains("kalpana") || s.contains("hemant");
        if ("pt".equals(w)) return s.contains("pt-") || s.contains("pt_") || s.contains("portuguese") || s.contains("raquel") || s.contains("helia");
        if ("th".equals(w)) return s.contains("th-") || s.contains("th_") || s.contains("thai") || s.contains("achara");
        if ("he".equals(w)) return s.contains("he-") || s.contains("he_") || s.contains("hebrew") || s.contains("asaf");
        return s.contains(w);
    }

    /** 2026-12-15: 「自动」兜底用的音色挑选。从引擎音色表里找与本句语种一致的
       音色（排 NOT_SET 哨兵）。语种相同优先「地区也一致」的，其次第一个。
       2026-12-30 Song: MultiTTS 的中音色 locale 声明为空（引擎未上报 BCP-47），
       旧代码 vlang 为空直接 continue → 中语句自动兜底挑不到音色，读中文出错。
       按 12-10 分级降级原则：locale 空不作否决，收进弱候选（排在明确同语种之后），
       实在没有明确候选时才用，仍强于引擎默认回落。 */
    private static Voice pickAutoVoice(Set<Voice> vs, Locale loc) {
        if (vs == null || loc == null || loc.getLanguage() == null) return null;
        String want = loc.getLanguage();
        String cty = loc.getCountry() == null ? "" : loc.getCountry();
        Voice langOnly = null;
        Voice emptyMatch = null;   /* 2026-12-31: 空 locale 但名字/标签 hint 对得上目标语种 */
        Voice emptyAny = null;
        boolean anyExplicit = false;
        for (Voice v : vs) {
            if (v == null) continue;
            String nm = v.getName() == null ? "" : v.getName();
            if (nm.toUpperCase(Locale.US).contains("NOT_SET")) continue;
            Locale vl = v.getLocale();
            if (vl == null) continue;
            String vlang = vl.getLanguage();
            if (vlang == null || vlang.isEmpty()) {
                if (emptyMatch == null && voiceHintsLang(v, want)) emptyMatch = v;
                if (emptyAny == null) emptyAny = v;
                continue;
            }
            anyExplicit = true;
            if (!vlang.equalsIgnoreCase(want)) continue;
            String vcty = vl.getCountry() == null ? "" : vl.getCountry();
            if (!vcty.isEmpty() && vcty.equalsIgnoreCase(cty)) return v;
            if (langOnly == null) langOnly = v;
        }
        if (langOnly != null) return langOnly;
        if (emptyMatch != null) return emptyMatch;
        /* 2026-12-31: 弱候选只放行两种情况——
           ① 引擎所有音色都没声明语种（anyExplicit=false，无从判断，只能弱兜底）；
           ② 目标就是中文（MultiTTS 的晓晓/云希 locale 为空是已知历史坑，必须兜住）。
           其余（如印地语段落且引擎有中/英/日等明确语种音色）一律不跨语种乱挑。 */
        if (!anyExplicit && emptyAny != null) return emptyAny;
        if ("zh".equalsIgnoreCase(want) && emptyAny != null) return emptyAny;
        return null;
    }

    @JavascriptInterface
    public void cancel() { stopEngine(true); }

    @JavascriptInterface
    public void pause() { stopEngine(true); }

    @JavascriptInterface
    public void resume() { /* the JS bridge re-speaks the paused utterance */ }

    @JavascriptInterface
    public boolean isReady() { return ready; }

    private void stopEngine(boolean markCancelled) {
        synchronized (live) {
            if (markCancelled) cancelled.addAll(live);
            live.clear();
            liveOrder.clear();          /* onEnd 乱序保护：停止时清空顺序记录 */
            outOfOrder.clear();
            /* 2026-12-07: cancelled only ever shrank via complete()'s remove, so a
               long reading session grew it without bound — one entry per sentence
               cancelled by a rate change, a voice change or a file switch. The set
               exists solely to swallow the in-flight callbacks of what we just
               stopped, and those all land within moments; keeping thousands of
               dead ids around is pure leak. Cap it: the engine's own callbacks for
               anything older are already consumed by definition. */
            if (cancelled.size() > 256) cancelled.clear();
        }
        synchronized (waiting) { waiting.clear(); }
        /* Reconfigure once at the start of the next session, never per sentence. */
        appliedCfg = null;
        appliedRate = -1f;
        try { if (tts != null) tts.stop(); } catch (Exception ignored) {}
    }

    public void stopAll() { stopEngine(true); }

    private void complete(String id, String type, String err) {
        /* Wrapped end to end: this is reached from the engine's callback thread,
           where any escaping throwable terminates the process (Android shows its
           own crash dialog, exactly the symptom Song reported).
           2026-12-17 Song: onEnd 乱序保护。MultiTTS 引擎 onEnd 回调可能比 speak 调用顺序
           还乱序到达（段 22 的 onEnd 先于段 20），JS 侧 fillWindow 的 nextIdx 被乱序
           推进打乱 → 同一段被重发 → 用户听到重复朗读。
           这里按 liveOrder（speak 调用顺序）只放行"最早未完成的段"；乱序到达的
           onEnd 暂存到 outOfOrder，等最早段 complete 后再重放，保证 JS 收到的
           完成事件严格是 speak 顺序。 */
        try {
            boolean suppressed;
            boolean shouldEmit;
            synchronized (live) {
                live.remove(id);
                suppressed = cancelled.remove(id);
                /* 乱序判定：只有 liveOrder 里最早未完成的那段能立即 emit，
                   其他段（即使 onEnd 先到）暂存到 outOfOrder 等重放。 */
                if (!suppressed && type.equals("end")) {
                    liveOrder.remove(id);
                    /* 2026-12-17 Song: WINDOW=1 串行下 liveOrder 通常只有这一段，
                       remove(id) 后集合为空 → iterator().next() 抛
                       NoSuchElementException（被 catch 吞掉，event 发不出去，
                       高亮/进度全断，表现为"重复念、不往下走"）。
                       判空：空集合说明这是最后一段，直接放行不参与乱序暂存。 */
                    if (liveOrder.isEmpty()) {
                        shouldEmit = true;
                    } else {
                        String earliest = liveOrder.iterator().next();
                        if (earliest == null || !earliest.equals(id)) {
                            outOfOrder.add(id);
                            shouldEmit = false;
                        } else {
                            shouldEmit = true;
                        }
                    }
                } else {
                    /* error / suppressed 直接处理，不参与乱序保护 */
                    liveOrder.remove(id);
                    outOfOrder.remove(id);
                    shouldEmit = !suppressed;
                }
            }
            if (suppressed) return;
            if (shouldEmit) {
                event(id, type, err);
                /* 重放所有暂存的乱序 onEnd（按 liveOrder 原顺序，这里 outOfOrder
                   是 HashSet，重放前已按最早优先判定过，顺序性由 liveOrder 保证） */
                String[] replay;
                synchronized (live) {
                    if (outOfOrder.isEmpty()) {
                        replay = null;
                    } else {
                        replay = outOfOrder.toArray(new String[0]);
                        outOfOrder.clear();
                    }
                }
                if (replay != null) {
                    for (String rid : replay) {
                        event(rid, "end", "");
                    }
                }
            }
        } catch (Throwable t) {
            debugLog("complete failed: " + t);
        }
    }

    /* 2026-12-07 Song: "读了几段之后停止，系统单独弹出错" — that is Android's own
       crash dialog, not one of our toasts, so something on a NON-UI thread threw
       and took the process down.

       The two posting helpers below are called from the TTS engine's callback
       thread (UtteranceProgressListener -> complete -> event/toast). Both used
       act.runOnUiThread without a guard, and that call throws
       IllegalStateException once the activity is finishing or destroyed — a race
       that IS reachable here, because the engine keeps firing completion
       callbacks for a while after onDestroy shut it down. An exception thrown on
       an engine thread is uncaught by definition, so the whole app dies and the
       system shows the crash dialog. Every other posting site in this class was
       already wrapped; these two were the gap. */
    private void event(final String id, final String type, final String err) {
        if (id == null) return;
        if (act == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    if (web == null) return;
                    String js = "window.__ttsEvent&&window.__ttsEvent(" + q(id) + ",'" + type
                            + "'," + q(err) + ")";
                    web.evaluateJavascript(js, null);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static String q(String s) {
        try { return JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    private void toast(final String msg) {
        if (act == null) return;
        try {
            act.runOnUiThread(new Runnable() {
                public void run() {
                    try { Toast.makeText(act, msg, Toast.LENGTH_LONG).show(); }
                    catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    /** True when the device has a TTS engine we can actually drive. Cheap API-19
        boxes and bare Android builds often ship none at all; the host must then
        hide the reading UI instead of letting every tap fail silently. */
    @JavascriptInterface
    public boolean isEnginePresent() { return enginePresent; }

    /** 2026-12-19 Song: 引擎身份查询（「音色下拉为何只剩语种码」的判据来源）。
        返回 JSON：{pkg, label, multi, usable}。不可用时返回空包名。 */
    @JavascriptInterface
    public String getEngineInfo() {
        JSONObject o = new JSONObject();
        try {
            String pkg = boundEnginePkg == null ? "" : boundEnginePkg;
            String label = boundEngineLabel == null ? "" : boundEngineLabel;
            o.put("pkg", pkg);
            o.put("label", label.length() > 0 ? label : pkg);
            o.put("multi", isMultiTtsBound());
            /* usable：当前绑定引擎还有没有音色可列（voices 非空）。 */
            boolean usable = false;
            try {
                if (!LEGACY && ready && tts != null) {
                    Set<Voice> vs = tts.getVoices();
                    usable = vs != null && !vs.isEmpty();
                }
            } catch (Throwable ignored) {}
            o.put("usable", usable);
        } catch (Throwable ignored) {}
        return o.toString();
    }

    /** 2026-12-19 Song: 打开系统「文字转语音」设置页。OPPO/ColorOS 只认厂商专属
        action com.android.settings.TTS_SETTINGS（普通 TTS_SETTINGS 会被带到
        Settings 首页）；先试厂商 action，再退回标准 action，最后退回应用详情页。 */
    @JavascriptInterface
    public void openTtsSettings() {
        act.runOnUiThread(new Runnable() {
            public void run() {
                boolean ok = false;
                String[] actions = new String[] {
                        "com.android.settings.TTS_SETTINGS",
                        "android.settings.TTS_SETTINGS"
                };
                for (int i = 0; i < actions.length && !ok; i++) {
                    try {
                        android.content.Intent it = new android.content.Intent(actions[i]);
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        act.startActivity(it);
                        ok = true;
                    } catch (Throwable ignored) {}
                }
                if (!ok) {
                    try {
                        android.content.Intent it = new android.content.Intent(
                                android.provider.Settings.ACTION_SETTINGS);
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        act.startActivity(it);
                    } catch (Throwable ignored) {}
                }
            }
        });
    }

    /** Does ANY TextToSpeech engine exist on this device? Asked synchronously via
        the PackageManager, which works on API 19 (unlike getEngines(), which is
        API 14+ but only reports the default). A Settings fallback covers stripped
        vendor ROMs whose engine never registered the intent filter.

        2026-12-07 hardening — Song reported "下午演示时朗读按钮整条消失，重装后又好了".
        Two independent failure modes can produce a false negative here:

        (a) PackageManager cache lag. Right after an install/upgrade the package
            index may still report the TTS service set from before, so
            queryIntentServices returns empty even though the engine is fine. The
            old code resolved the engine set exactly once in onCreate and, on a
            miss, dropped the reading UI for the whole process lifetime — the
            engine never got a second look, so the only cure was reinstalling.
        (b) queryIntentServices is subject to package visibility filtering. The
            current targetSdk is 29 so it is not filtered yet, but the moment the
            target is raised to 30+ every query without a matching <queries> entry
            returns empty and ALL devices lose the read button in one go.

        Both are answered by the same shape: never let a single empty result be
        final. Probe a few times with a short backoff, and record what happened so
        a future field report can be diagnosed instead of guessed at. */
    private static boolean detectEngine(Activity a) {
        /* NOTE: this runs on the UI thread, so no Thread.sleep here. Three back
           to back probes cost microseconds each and already cover the common
           "index not refreshed yet" case; anything worse is handled by
           MainActivity re-checking on resume (see recheckTts later). */
        for (int attempt = 0; attempt < 3; attempt++) {
            String via = probeEngineOnce(a);
            if (via != null) {
                debugLog("detectEngine: found via " + via + " (attempt " + (attempt + 1) + ")");
                return true;
            }
        }
        debugLog("detectEngine: no engine after 3 probes");
        return false;
    }

    /** One probe pass. Returns how the engine was found, or null when not found. */
    private static String probeEngineOnce(Activity a) {
        try {
            Intent i = new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE);
            List<ResolveInfo> r = a.getPackageManager().queryIntentServices(i, 0);
            if (r != null && !r.isEmpty()) return "queryIntentServices(" + r.size() + ")";
        } catch (Throwable t) {
            debugLog("probeEngineOnce: queryIntentServices threw " + t);
        }
        try {
            String synth = android.provider.Settings.Secure.getString(
                    a.getContentResolver(), "tts_default_synth");
            if (synth != null && synth.length() > 0) {
                a.getPackageManager().getPackageInfo(synth, 0);
                return "settings.tts_default_synth=" + synth;
            }
        } catch (Throwable t) {
            debugLog("probeEngineOnce: settings fallback threw " + t);
        }
        return null;
    }

    /** Field diagnostics. Release builds have no logcat access, so drop the same
        line in the app's private dir and keep the file bounded. Best effort only:
        a diagnostics failure must never break reading. */
    static void debugLog(String msg) {
        String line = null;
        try {
            line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss",
                    java.util.Locale.US).format(new java.util.Date()) + "  " + msg + "\n";
        } catch (Throwable ignored) {}
        if (line == null) return;
        /* 2026-12-17 Song: 私有目录 /data/data/.../files 非 root adb 读不到，
           正式包也不能 run-as（not debuggable）→ 同时镜像一份到外置
           /sdcard/Android/data/<pkg>/files/（adb 可直接 pull），方便定位
           "重复朗读"这类现场问题。外置写失败绝不能影响朗读（best effort）。 */
        try {
            java.io.File dir = DIR;
            if (dir != null) {
                java.io.File f = new java.io.File(dir, "tts-debug.log");
                if (f.length() > 64 * 1024) f.delete();
                java.io.FileWriter w = new java.io.FileWriter(f, true);
                try { w.write(line); } finally { w.close(); }
            }
        } catch (Throwable ignored) {}
        try {
            java.io.File ext = EXT_DIR;
            if (ext != null) {
                if (!ext.exists()) ext.mkdirs();
                java.io.File ef = new java.io.File(ext, "tts-debug.log");
                if (ef.length() > 64 * 1024) ef.delete();
                java.io.FileWriter ew = new java.io.FileWriter(ef, true);
                try { ew.write(line); } finally { ew.close(); }
            }
        } catch (Throwable ignored) {}
    }

    /** Set once by the activity so debugLog has somewhere to write. */
    private static java.io.File DIR = null;
    private static java.io.File EXT_DIR = null;
    static void setLogDir(java.io.File d) { DIR = d; }
    static void setExtLogDir(java.io.File d) { EXT_DIR = d; }

    /** True when the engine reports at least one usable voice for the device
        locale, Chinese or English. Advisory only: it drives a one-off toast, not
        the hide/show decision (a page may be in a language we did not probe). */
    private boolean languageUsable() {
        if (tts == null) return false;
        try {
            Locale[] probes = { Locale.getDefault(), Locale.CHINA, Locale.US };
            for (int i = 0; i < probes.length; i++) {
                if (probes[i] == null) continue;
                if (tts.isLanguageAvailable(probes[i]) >= TextToSpeech.LANG_AVAILABLE) return true;
            }
            return false;
        } catch (Throwable t) {
            /* Probe itself unsupported on this build: assume it works. */
            return true;
        }
    }

    /** Tell both the page and the native UI that reading cannot work here, so the
        bar is never built and the toolbar never offers a dead button. */
    private void notifyUnavailable(final String reason) {
        try {
            act.runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        String r = q(reason);
                        web.evaluateJavascript("window.__tfTtsUnavailable=" + r +
                                ";if(window.__tfOnTtsUnavailable)window.__tfOnTtsUnavailable(" + r + ");",
                                null);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
        if (listener != null) {
            act.runOnUiThread(new Runnable() {
                public void run() { listener.onTtsUnavailable(reason); }
            });
        }
    }

    public void shutdown() {
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Exception ignored) {}
    }
}
