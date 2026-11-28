package song.tools.tfreader;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** v1.5.0: runtime UI language. Book text language remains a separate concern. */
public final class I18n {
    private static Context app;
    private I18n() {}

    public static void init(Context ctx) {
        app = ctx.getApplicationContext();
    }

    public static String t(int resId) {
        return app == null ? "" : app.getString(resId);
    }

    public static String langCode(Context ctx, String setting) {
        if (android.os.Build.VERSION.SDK_INT < 21) return "zh-CN";
        if ("en".equals(setting)) return "en";
        if ("zh-TW".equals(setting)) return "zh-TW";
        Locale l = Locale.getDefault();
        if ("en".equalsIgnoreCase(l.getLanguage())) return "en";
        if ("zh".equalsIgnoreCase(l.getLanguage()) && ("TW".equalsIgnoreCase(l.getCountry()) ||
                "HK".equalsIgnoreCase(l.getCountry()) || "MO".equalsIgnoreCase(l.getCountry()))) return "zh-TW";
        return "zh-CN";
    }

    public static Locale localeFor(String setting) {
        if ("en".equals(setting)) return Locale.US;
        if ("zh-TW".equals(setting)) return Locale.TAIWAN;
        if ("zh-CN".equals(setting)) return Locale.SIMPLIFIED_CHINESE;
        return Locale.getDefault();
    }
}
