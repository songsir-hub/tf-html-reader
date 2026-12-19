package song.tools.tfreader;

import android.content.Context;

import java.util.Locale;

/** v1.5.0: runtime UI language. 2026-12-19: full-language (follow system) support.
 *  The twelve built-in languages (Simplified Chinese / English / Traditional
 *  Chinese / Japanese / Korean / French / German / Spanish / Portuguese /
 *  Hindi / Russian / Arabic) live as static dictionaries in assets/tts_bridge.js
 *  and res/values-*; no translation is ever fetched at runtime. Any other
 *  system language falls back to English. */
public final class I18n {
    private static Context app;
    private I18n() {}

    public static void init(Context ctx) {
        app = ctx.getApplicationContext();
    }

    public static String t(int resId) {
        return app == null ? "" : app.getString(resId);
    }

    /** Normalize a Locale to a BCP-47-ish tag: zh-CN / zh-TW / en / ja-JP / de-DE ... */
    public static String tagOf(Locale l) {
        if (l == null) return "zh-CN";
        String lang = l.getLanguage();
        if (lang == null || lang.length() == 0) return "zh-CN";
        lang = lang.toLowerCase(Locale.ROOT);
        String country = l.getCountry() == null ? "" : l.getCountry().toUpperCase(Locale.ROOT);
        if ("zh".equals(lang)) {
            if ("TW".equals(country) || "HK".equals(country) || "MO".equals(country)) return "zh-TW";
            return "zh-CN";
        }
        if ("en".equals(lang)) return "en";
        return country.length() > 0 ? (lang + "-" + country) : lang;
    }

    /** Resolve the effective UI language tag.
     *  setting ""  → follow system (any BCP-47 tag);
     *  "zh-CN"/"en"/"zh-TW" → explicit user choice;
     *  anything else (e.g. "ja-JP") → treated as explicit tag. */
    public static String langCode(Context ctx, String setting) {
        if (android.os.Build.VERSION.SDK_INT < 21) return "zh-CN";
        if (setting != null && setting.length() > 0) return setting;
        return tagOf(Locale.getDefault());
    }

    public static Locale localeFor(String setting) {
        if ("en".equals(setting)) return Locale.US;
        if ("zh-TW".equals(setting)) return Locale.TAIWAN;
        if ("zh-CN".equals(setting)) return Locale.SIMPLIFIED_CHINESE;
        if (setting != null && setting.length() > 0) return Locale.forLanguageTag(setting);
        return Locale.getDefault();
    }
}
