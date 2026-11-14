package song.tools.tfreader;

import android.app.Activity;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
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
    }

    private final Activity act;
    private final WebView web;
    private final StateListener listener;
    private TextToSpeech tts;
    private volatile boolean ready = false;
    private final List<String[]> waiting = new ArrayList<String[]>();
    private final Set<String> live = new HashSet<String>();
    private final Set<String> cancelled = new HashSet<String>();
    private volatile String voiceOverride = null;
    /* Reconfiguring the engine (especially setLanguage) on EVERY sentence is a
       common source of audible gaps: some engines reload voice data there.
       Cache the effective configuration and reconfigure only when it changes. */
    private volatile String appliedCfg = null;
    private volatile float appliedRate = -1f;

    public TtsBridge(Activity act, WebView web, StateListener listener) {
        this.act = act;
        this.web = web;
        this.listener = listener;
        try {
            tts = new TextToSpeech(act.getApplicationContext(), new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS) {
                        ready = true;
                        /* Warm the engine up so getVoices() returns the full set on
                           implementations that lazy-load voice data. */
                        try { tts.setLanguage(Locale.getDefault()); } catch (Throwable ignored) {}
                        synchronized (waiting) {
                            for (String[] p : waiting) {
                                doSpeak(p[0], p[1], p[2], Float.parseFloat(p[3]));
                            }
                            waiting.clear();
                        }
                        /* Push the now-available voice list to any page that has
                           already built its reading bar. */
                        try {
                            final String js = "if(window.__tfRefreshVoices)window.__tfRefreshVoices();";
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {}
                                }
                            });
                        } catch (Throwable ignored) {}
                    } else {
                        toast("系统语音引擎不可用，朗读功能将失效");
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
            toast("语音引擎初始化失败：" + e.getMessage());
        }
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

    /** Real system voices, grouped by language in the injected reading bar. */
    @JavascriptInterface
    public String getVoices() {
        JSONArray arr = new JSONArray();
        try {
            if (ready && tts != null) {
                Set<Voice> vs = tts.getVoices();
                if (vs != null) {
                    for (Voice v : vs) {
                        JSONObject o = new JSONObject();
                        o.put("name", v.getName());
                        o.put("lang", v.getLocale() == null ? "" : v.getLocale().toString());
                        o.put("voiceURI", v.getName());
                        o.put("localService", true);
                        arr.put(o);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    @JavascriptInterface
    public void setVoice(String name) {
        voiceOverride = (name == null || name.length() == 0) ? null : name;
    }

    /** Lets the injected bar mirror its state into the native status line. */
    @JavascriptInterface
    public void onState(final String text) {
        if (listener == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() { listener.onState(text); }
        });
    }

    /** Keep the screen on while reading, or release it so the device can sleep.
        Called by the injected bar: true = FLAG_KEEP_SCREEN_ON (follow along),
        false = release (lets the user turn the screen off to listen only). */
    @JavascriptInterface
    public void setScreenLock(final boolean keepOn) {
        if (act == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    android.view.Window w = act.getWindow();
                    if (w == null) return;
                    if (keepOn) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } catch (Throwable ignored) {}
            }
        });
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
            String override = voiceOverride;
            /* Cache key now carries the FULL locale tag (e.g. ja-JP, ko-KR, ru-RU) so
               the engine only reconfigures when the language actually changes, not on
               every sentence. Non-Latin scripts ride the "non-English" Web slot but
               each still gets its own voice via the per-chunk locale from the JS. */
            String cfgKey = (override == null) ? ("L:" + (lang == null ? "" : lang)) : ("V:" + override);

            /* setLanguage()/setVoice() can reload voice data synchronously on some
               engines. Re-running them for every sentence inserts an audible gap
               between sentences. Only reconfigure when the key actually changes
               (new session, new voice, or a language switch). */
            if (!cfgKey.equals(appliedCfg)) {
                boolean voiceSet = false;
                if (override != null && ready) {
                    try {
                        Set<Voice> vs = tts.getVoices();
                        if (vs != null) {
                            for (Voice v : vs) {
                                if (override.equals(v.getName())) {
                                    tts.setVoice(v);
                                    voiceSet = true;
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!voiceSet) {
                    Locale loc = parseLocale(lang);
                    try { tts.setLanguage(loc); }
                    catch (Throwable t) {
                        try { tts.setLanguage("en".equals(loc.getLanguage()) ? Locale.US : Locale.CHINA); }
                        catch (Throwable ignored) {}
                    }
                }
                appliedCfg = cfgKey;
            }

            float r = rate;
            if (r < 0.5f) r = 0.5f;
            if (r > 2.0f) r = 2.0f;
            if (r != appliedRate) {
                tts.setSpeechRate(r);
                appliedRate = r;
            }
            synchronized (live) { live.add(id); }
            Bundle b = new Bundle();
            int res = tts.speak(text, TextToSpeech.QUEUE_ADD, b, id);
            if (res != TextToSpeech.SUCCESS) complete(id, "error", "synthesis-failed");
        } catch (Exception e) {
            complete(id, "error", "synthesis-failed");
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
        return Locale.CHINA;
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
        }
        synchronized (waiting) { waiting.clear(); }
        /* Reconfigure once at the start of the next session, never per sentence. */
        appliedCfg = null;
        appliedRate = -1f;
        try { if (tts != null) tts.stop(); } catch (Exception ignored) {}
    }

    public void stopAll() { stopEngine(true); }

    private void complete(String id, String type, String err) {
        boolean suppressed;
        synchronized (live) {
            live.remove(id);
            suppressed = cancelled.remove(id);
        }
        if (suppressed) return;
        event(id, type, err);
    }

    private void event(final String id, final String type, final String err) {
        if (id == null) return;
        act.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    String js = "window.__ttsEvent&&window.__ttsEvent(" + q(id) + ",'" + type
                            + "'," + q(err) + ")";
                    web.evaluateJavascript(js, null);
                } catch (Exception ignored) {}
            }
        });
    }

    private static String q(String s) {
        try { return JSONObject.quote(s == null ? "" : s); } catch (Exception e) { return "\"\""; }
    }

    private void toast(final String msg) {
        act.runOnUiThread(new Runnable() {
            public void run() { Toast.makeText(act, msg, Toast.LENGTH_LONG).show(); }
        });
    }

    public void shutdown() {
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Exception ignored) {}
    }
}
