package song.tools.tfreader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.ValueCallback;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements TtsBridge.StateListener {

    private static final int REQ_TREE = 1001;
    private static final String PREF = "tf_reader";
    private static final String KEY_TREE = "tree_uri";
    private static final String KEY_THEME = "theme_idx";
    /* v1.3.0: relative URL path of the last opened page, e.g. "book.epub/ch1.xhtml". */
    private static final String KEY_LAST = "last_file";
    private static final String KEY_LANG = "ui_lang";
    /* 2026-12-18 Song: 字体族 + 简繁模式。走 CSS/JS 注入通道（与主题同路），
       不内嵌 TTF，APK 零体积增量，老机也安全。 */
    private static final String KEY_FONT = "font_family";
    private static final String KEY_FR = "font_script";
    /* 0=跟随系统默认 1=衬线(宋/Serif) 2=无衬线(黑/Sans) 3=等宽(电报/Mono) */
    private int fontIdx = 0;
    /* 0=自动 1=简体 2=繁体 */
    private int frIdx = 0;
    /* 2026-12-09: 作者博客（博雅小筑）。设置面板「关于」区展示并可点击跳转，
       与 PC 端设置面板里的作者链接保持同一地址。 */
    private static final String SITE_URL = "https://songsir-hub.github.io/";
    /* 2026-12-12 Song: 公众号主页（松朗·博雅小筑），与 PC 版「关于」一致。
       profile_ext + #wechat_redirect 是微信标准拉起格式；装了微信的系统会拉起微信显示公众号主页，
       没装则落浏览器提示页。长按仍可复制名字作为兜底。 */
    private static final String GZH_URL = "https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=MzY4MjA4OTI0MA==&scene=124#wechat_redirect";
    /* v1.2.9: authority of the platform external-storage DocumentsProvider.
       Used only to give ACTION_OPEN_DOCUMENT_TREE a grantable starting folder. */
    private static final String EXT_STORAGE_AUTHORITY = "com.android.externalstorage.documents";
    /* v1.3.0: an "app shell" page (NCE) locks the viewport with
       100dvh + overflow:hidden, so window.scrollY stays 0 forever. Probe the
       inner scrolling container first, then fall back to document scrolling. */
    private static final String PROGRESS_JS =
            "(function(){var c=document.querySelector('.lyrics-container,#unitListContainer');" +
            "var el=(c&&c.scrollHeight>c.clientHeight+10)?c:null;" +
            "var d=document.documentElement,b=document.body;" +
            "var max=el?(el.scrollHeight-el.clientHeight):" +
            "(Math.max(d.scrollHeight,b.scrollHeight)-window.innerHeight);" +
            "var cur=el?el.scrollTop:(window.scrollY||d.scrollTop||0);" +
            "return max>0?String(Math.max(0,Math.min(100,Math.round(cur/max*100)))):'-1';})()";

    /* v1.2.5: explicit reading backgrounds. Index 0 = "leave the book alone":
       no style is injected, so every var(--tf-*, <original>) in the bridge and
       the chapter bar falls back to the beige palette that was there before. */
    private String[] themeNames() {
        return getResources().getStringArray(R.array.theme_names);
    }
    private String[] themeShort() {
        return getResources().getStringArray(R.array.theme_short);
    }
    private static final int[] THEME_SWATCH = {
            0xFFFFFFFF, 0xFFF5EFE1, 0xFFE3EFDC,
            0xFFE8EEF3, 0xFFF0F0F0, 0xFF2E2E2E
    };
    /* bg, fg, barBg, barFg, line, btn, accent, hl, code */
    private static final String[][] THEME_COLORS = {
            null,
            {"#F5EFE1","#3A3226","#EFE7D5","#3A3226","#D8C9A8","#FBF7EC","#E4D6B4","#E9DCBC","#E8DEC6"},
            {"#E3EFDC","#2F3A2C","#D9E8D0","#2F3A2C","#B9D0AE","#F0F6EB","#C9DFBC","#CDE3BE","#D4E5C9"},
            {"#E8EEF3","#2C3540","#DCE6EE","#2C3540","#BCCBD8","#F4F8FB","#C9D9E8","#D2E1EE","#D8E4EE"},
            {"#F0F0F0","#2B2B2B","#E6E6E6","#2B2B2B","#C9C9C9","#FAFAFA","#D6D6D6","#E2E2E2","#E4E4E4"},
            {"#2E2E2E","#C9C5BC","#3A3A38","#CFCBC2","#55534E","#454541","#5A574F","#4A4740","#3B3A36"}
    };

    private WebView web;
    private TextView status;
    /* v1.2.7: pages with their own player get the three read buttons greyed
       out instead of two competing sets of playback controls. */
    private Button btnRead, btnStop;
    private boolean selfPlayerPage = false;
    /* False when the device has no usable TTS engine at all. Then the reading
       bridge is never injected into pages and the two read buttons disappear:
       tapping into silence is worse than not offering the feature. */
    private boolean ttsAvailable = true;
    private boolean ttsNoticeShown = false;
    /* DocIndex is the common surface; on API 21+ it is a SafIndex (SAF tree the
       user picked), on API < 21 a FileIndex auto-located at /Books. safIndex is
       kept only so loadTree() can call the SAF-specific rebuild(). */
    private DocIndex index;
    private SafIndex safIndex = null;
    private final boolean legacy = Build.VERSION.SDK_INT < 21;
    private ZipIndex zips;
    private LocalHttpServer server;
    private TtsBridge tts;
    private byte[] bridgeJs;
    private String baseUrl;
    /* ACTION_VIEW ("打开方式"): one staged file, served from the app cache.
       Reuses the FileIndex the API-19 build already ships, so the index
       and the HTTP server stay untouched. */
    private boolean singleFileMode = false;
    private String singleFileName = null;
    /* v1.3.8: one-shot guard so a missing main document cannot bounce between
       the error page and the library forever. */
    private boolean recovered404 = false;
    /* v1.3.9 (Song 11-15): ONE global "black screen reading" switch, visible on
       every page -- normal reading pages AND the self-player NCE pages alike.
       Off = keep the screen on while reading/playing (防黑屏). On = immediately
       cover the screen and let the device sleep. Tap the screen or press Back
       to wake. Keeping the switch in the native toolbar means it is present on
       pages where the TTS bridge is deliberately NOT injected. */
    private Button btnBlackout;
    private boolean blackoutMode = false;
    private View blackoutView;
    /* Song 11-15: I18n.t(R.string.btn_blackout) is not just cosmetic. A PARTIAL_WAKE_LOCK keeps
       the CPU awake after the screen turns off so WebView audio / the TTS
       engine actually keep speaking. Held ONLY while the switch is on. */
    private android.os.PowerManager.WakeLock playbackWakeLock;
    private int textZoom = 100;
    private int themeIdx = 0;
    /* 2026-12-09：默认阅读背景索引。2 = 「豆绿 · 护眼绿」（见 res/values/strings.xml
       的 theme_names / THEME_COLORS 下标）。改成别的档位只改这一个常量即可。 */
    private static final int DEFAULT_THEME = 2;
    private String indexedInfo = I18n.t(R.string.status_no_dir);
    private String ttsState = "";
    private static final long BACK_WINDOW_MS = 10000L;

    /* v1.3.9: self-player pages (新概念英语 / 有声书库) never receive the TTS
       bridge -- hasSelfPlayer() makes the server serve them bare -- so nothing
       ever told the activity that an <audio> was playing and the screen timed
       out mid-lesson. This tiny probe is injected after every page load. It is
       a strict no-op unless the page declares the self-player opt-out, so it
       cannot fight the TTS bridge's own setScreenLock() on reading pages.
       Media events do not bubble, hence capture=true; the slow rescan picks up
       players created after load (e.g. the NCE prefetch Audio()). ES5 only:
       this also runs inside the Chromium 33 WebView on the 4.4 legacy phone. */
    private static final String MEDIA_WATCH_JS =
        "(function(){try{" +
        "if(window.__tfMediaWatch)return;window.__tfMediaWatch=1;" +
        "if(!document.querySelector('meta[name=\"tf-reader\"][content=\"self-player\"]'))return;" +
        "function sync(){var a=document.getElementsByTagName('audio'),on=false,i;" +
        "for(i=0;i<a.length;i++){try{if(!a[i].paused&&!a[i].ended){on=true;break}}catch(e){}}" +
        "try{if(window.AndroidTts&&window.AndroidTts.setScreenLock)" +
        "window.AndroidTts.setScreenLock(on)}catch(e){}}" +
        "function bind(){var a=document.getElementsByTagName('audio'),i,j,ev;" +
        "for(i=0;i<a.length;i++){(function(x){if(x.__tfW)return;x.__tfW=1;" +
        "ev=['play','playing','pause','ended','error'];" +
        "for(j=0;j<ev.length;j++)x.addEventListener(ev[j],sync,true)})(a[i])}}" +
        "bind();sync();setInterval(function(){bind();sync()},2000)" +
        "}catch(e){}})()";
    /* v1.3.5 (user decision D): the system back key is the ONE navigation
       control, three presses at most. WebView history is deliberately not
       trusted -- it records every loadUrl (files, EPUB chapters, in-page TOC
       anchors) and used to need dozens of presses before exiting. */
    private int backStage = 0;          /* 0 reading, 1 stepped back, 2 at library */
    private long backStageAt = 0;
    private boolean clearHistoryOnFinish = false;
    private String libraryInfo = "";
    /* v1.2.9: true once a persisted tree permission is actually in hand. */
    private boolean treeGranted = false;
    /* v1.3.0: A-tier reading state. Polling (rather than a JS->Java bridge
       callback) also works on self-player pages, which intentionally get no
       injected bridge at all. */
    private String pendingRestore = null;
    private int progressPercent = -1;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private final Runnable progressTick = new Runnable() {
        public void run() { pollProgress(); }
    };

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        String setting = newBase.getSharedPreferences("tf_reader",
                android.content.Context.MODE_PRIVATE).getString(KEY_LANG, "");
        java.util.Locale loc = (Build.VERSION.SDK_INT < 21)
                ? java.util.Locale.SIMPLIFIED_CHINESE : I18n.localeFor(setting);
        java.util.Locale.setDefault(loc);
        android.content.res.Configuration c = newBase.getResources().getConfiguration();
        c.setLocale(loc);
        super.attachBaseContext(newBase.createConfigurationContext(c));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        I18n.init(this);

        /* 2026-11-16: appear in the system "打开方式" list. Stage the
           incoming Uri into our own cache and serve just that one file.
           Anything that fails falls through to the normal library flow. */
        Intent incoming = getIntent();
        Uri incomingUri = (incoming != null &&
                Intent.ACTION_VIEW.equals(incoming.getAction())) ? incoming.getData() : null;
        String staged = (incomingUri == null) ? null : stageIncoming(incomingUri);
        singleFileMode = (staged != null);
        singleFileName = staged;
        if (incomingUri != null && !singleFileMode) {
            Toast.makeText(this, I18n.t(R.string.err_unreadable),
                    Toast.LENGTH_LONG).show();
        }

        disableServiceWorkers();
        buildUi();

        TtsBridge.setLogDir(getFilesDir());
        /* 2026-12-17 Song: 外置镜像日志目录（adb 可直接 pull 诊断现场）。 */
        try { TtsBridge.setExtLogDir(getExternalFilesDir(null)); } catch (Throwable ignored) {}
        bridgeJs = readAsset("tts_bridge.js");
        zips = new ZipIndex(getContentResolver(), getCacheDir());
        if (singleFileMode) {
            index = new FileIndex(new File(getCacheDir(), "incoming"));
        } else if (legacy) {
            /* API 19: no SAF picker. Auto-locate /Books on the storage root and
               serve it directly via java.io.File (legacy external-storage model). */
            File books = locateBooksDir();
            if (books != null) {
                index = new FileIndex(books);
            } else {
                /* Books not found: serve an empty index and tell the user. */
                index = new FileIndex(getCacheDir());
                Toast.makeText(this, I18n.t(R.string.err_no_books),
                        Toast.LENGTH_LONG).show();
            }
        } else {
            safIndex = new SafIndex(getContentResolver());
            index = safIndex;
        }
        /* Build the TTS bridge BEFORE the server: whether this device has a usable
           speech engine decides whether pages receive the reading bridge at all.
           A null bridge tells the server to serve pages bare, so no reading bar is
           built and double-tap-to-read never binds. */
        tts = new TtsBridge(this, web, this);
        web.addJavascriptInterface(tts, "AndroidTts");
        ttsAvailable = tts.isEnginePresent();

        try {
            server = new LocalHttpServer(getContentResolver(), index, zips,
                    ttsAvailable ? bridgeJs : null);
            server.start();
            baseUrl = "http://127.0.0.1:" + server.getPort() + "/";
        } catch (Exception e) {
            Toast.makeText(this, I18n.t(R.string.err_server_start) + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }

        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        /* 2026-12-09：首次安装默认背景改为「豆绿 · 护眼绿」（索引 2）。
           用户要求"背景默认豆绿"。只影响**首次安装**的默认值：老用户存过
           KEY_THEME 就沿用自己选的那档，不会被强行改掉。
           DEFAULT_THEME 与下方 fallback 两处必须同值，否则存了越界值时
           会掉回米黄而不是豆绿。 */
        themeIdx = sp.getInt(KEY_THEME, DEFAULT_THEME);
        if (themeIdx < 0 || themeIdx >= themeNames().length) themeIdx = DEFAULT_THEME;
        /* 2026-12-18 Song: 字体族 / 简繁模式。默认 0（跟随系统 / 自动）。 */
        fontIdx = sp.getInt(KEY_FONT, 0);
        if (fontIdx < 0 || fontIdx > 3) fontIdx = 0;
        frIdx = sp.getInt(KEY_FR, 0);
        if (frIdx < 0 || frIdx > 2) frIdx = 0;
        updateStatus();
        String saved = sp.getString(KEY_TREE, null);
        final String lastPage = sp.getString(KEY_LAST, null);
        Uri restored = null;
        if (saved != null) {
            Uri candidate = Uri.parse(saved);
            for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(candidate) && p.isReadPermission()) { restored = candidate; break; }
            }
        }
        /* v1.2.9: never drop a first-time user straight into the picker at the
           volume root -- Android 11+ refuses that grant and ColorOS greets them
           with "无法使用此文件夹" plus a disabled confirm button. Show our own
           one-line rule first, then open the picker inside a real folder. */
        if (singleFileMode) {
            treeGranted = true;
            indexedInfo = I18n.t(R.string.status_open_mode) + singleFileName;
            updateStatus();
            web.loadUrl(baseUrl + DocUtil.encodePath(singleFileName));
        } else if (legacy) {
            /* No picker on old devices: the index was already built from /Books. */
            loadLegacyIndex();
        } else if (restored != null) {
            treeGranted = true;
            pendingRestore = lastPage;
            loadTree(restored, false);
        } else {
            showFirstRunGuide();
        }
    }

    /** Resolve a display name for a content:// or file:// Uri. */    private String displayNameOf(Uri u) {
        String last = u.getLastPathSegment();
        if ("content".equals(u.getScheme())) {
            android.database.Cursor c = null;
            try {
                c = getContentResolver().query(u, null, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (i >= 0) {
                        String s = c.getString(i);
                        if (s != null && s.length() > 0) return s;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) { try { c.close(); } catch (Throwable ignored) {} }
            }
        }
        return last;
    }

    /** Copy an ACTION_VIEW target into a private cache dir and return its name.
        Returns null on ANY problem; the caller keeps the normal library UI. */
    private String stageIncoming(Uri u) {
        java.io.InputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            String name = displayNameOf(u);
            if (name == null || name.length() == 0) return null;
            name = new File(name).getName();
            if (name.equals(".") || name.equals("..") ||
                    name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return null;
            if (!DocUtil.openable(name)) return null;
            File dir = new File(getCacheDir(), "incoming");
            if (!dir.exists() && !dir.mkdirs()) return null;
            File[] prev = dir.listFiles();
            if (prev != null) {
                for (int i = 0; i < prev.length; i++) {
                    try { prev[i].delete(); } catch (Throwable ignored) {}
                }
            }
            File dst = new File(dir, name);
            in = getContentResolver().openInputStream(u);
            if (in == null) return null;
            out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 64L * 1024 * 1024) {
                    out.close(); out = null;
                    in.close(); in = null;
                    dst.delete();
                    return null;
                }
                out.write(buf, 0, n);
            }
            out.close(); out = null;
            in.close(); in = null;
            if (dst.length() == 0) { dst.delete(); return null; }
            return name;
        } catch (Throwable t) {
            return null;
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) {} }
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
        }
    }

    /** Service Worker caches stale TF-card files and is unnecessary for a purely local site. */
    private void disableServiceWorkers() {
        if (Build.VERSION.SDK_INT < 24) return;
        try {
            ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                            null, new ByteArrayInputStream(new byte[0]));
                }
            });
        } catch (Throwable ignored) {}
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        /* 2026-12-09：窗口底色改为跟随当前主题的 bg。
           原来写死 0xFFF7F4EE（米白），默认背景改成豆绿后，页面加载完成前
           会先闪一下米白再变色，观感很跳。这里取当前主题的第 0 个色值（bg）。
           themeIdx=0（原样）或无自定义色时仍回落到原来的米白。 */
        root.setBackgroundColor(rootBgColor());

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(0xFF555555);
        status.setPadding(14, 10, 14, 8);
        /* One line only. The old string ("博雅阅读器 · 书库 Books · 已索引 N 个文件
           · 进度X% · 朗读状态 · 字号X% · 背景Y") wrapped onto two lines even on a
           wide phone. Ellipsize rather than wrap so the toolbar keeps its height. */
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        updateStatus();
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(bar);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        /* 2026-12-01 (Song): Open-with mode must be EXITABLE, not a trap.
           Before this fix, once entered from a file manager the app would stay
           in single-file mode for its whole lifetime: the "选目录" toolbar button
           refused to act, the back key had no library to return to, and the only
           way out was to close the app and reopen it from the launcher icon.
           The fix is scoped:
           - stageIncoming still rejects malformed names, oversize files, and
             unreadable URIs exactly as before.
           - If the user presses 选目录 while in Open-with mode, we rebuild the
             SAF index from the last persisted tree (if still granted), clear
             singleFileMode, and load the library page. The staged file remains
             on disk in getCacheDir()/incoming/ and the status line still shows
             which file came in, so the user can open it from the library too.
           - If no persisted tree is available, the toast points to the launcher
             icon as the exit path instead of being silently blocked. */
        addButton(bar, I18n.t(R.string.btn_pick_dir), new View.OnClickListener() {
            public void onClick(View v) {
                if (legacy) {
                    toast(I18n.t(R.string.toast_legacy_books));
                    return;
                }
                if (singleFileMode) {
                    exitSingleFileMode();
                    return;
                }
                /* Keep the same guidance if the user dismissed the first-run
                   dialog and later presses 选目录 by hand. */
                if (treeGranted) pickFolder(); else showFirstRunGuide();
            }
        });
        addButton(bar, I18n.t(R.string.btn_catalog), new View.OnClickListener() {
            public void onClick(View v) { showChapterList(); }
        });
        /* v1.3.4: one top-level I18n.t(R.string.btn_read) only -- __tfReadAll() already plays zh
           then en in sequence. The separate EN button duplicated the bottom
           bar's "读英文" session and is gone. */
        btnRead = addButton(bar, I18n.t(R.string.btn_read), new View.OnClickListener() {
            public void onClick(View v) {
                if (selfPlayerPage) { showSelfPlayerHint(); return; }
                safeJs("window.__tfReadAll&&window.__tfReadAll()");
            }
        });
        btnStop = addButton(bar, I18n.t(R.string.btn_stop), new View.OnClickListener() {
            public void onClick(View v) {
                if (selfPlayerPage) { showSelfPlayerHint(); return; }
                stopReading();
            }
        });
        /* 2026-12-01 (Song): P1/P2 entry. Bookmarks, highlights and plain-text
           export all live in the injected panel, so the native side only needs
           one call. It is intentionally NOT gated on TTS availability -- notes
           must work even on a device with no speech engine. */
        addButton(bar, I18n.t(R.string.btn_note), new View.OnClickListener() {
            public void onClick(View v) {
                safeJs("window.__tfNotesPanel&&window.__tfNotesPanel()");
            }
        });
        addButton(bar, "A+", new View.OnClickListener() {
            public void onClick(View v) { changeZoom(15); }
        });
        addButton(bar, "A-", new View.OnClickListener() {
            public void onClick(View v) { changeZoom(-15); }
        });
        addButton(bar, I18n.t(R.string.btn_background), new View.OnClickListener() {
            public void onClick(View v) { showThemeDialog(); }
        });
        /* 2026-12-18 Song: 全文搜索。缺口最大的一项。走「注入 JS 页内搜索」：
           原生弹关键词框 → 注入自包含 JS 对当前正文高亮全部命中、计数、上下跳转。
           不碰 tts_bridge.js，不依赖服务端，零体积增量。 */
        addButton(bar, I18n.t(R.string.btn_search), new View.OnClickListener() {
            public void onClick(View v) { showSearchDialog(); }
        });
        /* 1.6.5 (Song): the About page now lives INSIDE the settings panel (Song's
           request: "将关于放到设置"). The toolbar button becomes a Settings entry;
           the full about.html is still reachable from inside the panel. */
        addButton(bar, "⚙ " + I18n.t(R.string.btn_settings), new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        btnBlackout = addButton(bar, I18n.t(R.string.btn_blackout), new View.OnClickListener() {
            public void onClick(View v) { setBlackoutMode(!blackoutMode); }
        });
        addButton(bar, I18n.t(R.string.btn_language), new View.OnClickListener() {
            public void onClick(View v) { showLanguageDialog(); }
        });
        /* 2026-12-08 (Song): an explicit Exit button. The only exit path was the
           system back key pressed 3x (backStage>=2 -> finish()), which users could
           not discover ("似乎没有退出软件的选项"). finish() stops this activity;
           it also stops any reading before closing so the TTS engine does not
           keep playing in the background. */
        addButton(bar, I18n.t(R.string.btn_exit), new View.OnClickListener() {
            public void onClick(View v) {
                try { stopReading(); } catch (Throwable ignored) {}
                finish();
            }
        });
        /* v1.3.5: no in-app "返回" button -- it duplicated the system back
           key exactly. All navigation now goes through onBackPressed(). */

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        /* v1.2.4: A+/A- IS WebSettings.setTextZoom(). On a page without a
           viewport meta, wide viewport + overview mode lay the page out at a
           desktop ~980 CSS px and scale the whole thing down to fit; in that
           mode setTextZoom() is silently ignored (documented Android WebView
           behaviour). Most EPUB chapters have no viewport meta at all, which
           is why A+/A- appeared dead on real books while it worked on our own
           converted Word/TXT pages (those do have a viewport meta).
           Render every page at the WebView's device width at scale 1, so text
           zoom is the one and only zoom in play. */
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(false);
        /* v1.3.4: a double-tap on body text now starts reading from the caret.
           WebView's built-in double-tap zoom would swallow that gesture, and
           font size is already owned by A+/A- (setTextZoom), so page zoom is
           deliberately off. setTextZoom() is independent of setSupportZoom(). */
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(textZoom);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(Uri.parse(url));
            }
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                /* Leaving a page must never leave audio playing behind. */
                if (tts != null) { tts.stopAll(); tts.clearScreenLock(); }
                applySelfPlayerUi(false);
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                /* Re-assert BOTH zoom and background after every navigation.
                   The old night mode injected a <style> into the DOM but never
                   re-applied it, so turning a page silently dropped it. */
                view.getSettings().setTextZoom(textZoom);
                applyTheme();
                applyFontFamily();
                applyScript();
                detectSelfPlayer(view);
                rememberPage(url);
                restartProgressPolling();
                /* v1.3.9: give self-player pages a way to report audio playback
                   so the screen stays on while a lesson is playing. */
                safeJs(MEDIA_WATCH_JS);
                /* clearHistory() only sticks after the new page has finished
                   loading; calling it while loading is silently ignored. */
                if (clearHistoryOnFinish && isLibraryPage(url)) {
                    view.clearHistory();
                    clearHistoryOnFinish = false;
                }
            }
            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse errorResponse) {
                if (Build.VERSION.SDK_INT >= 23 && request != null && request.isForMainFrame()
                        && errorResponse != null && errorResponse.getStatusCode() == 404) {
                    recoverFrom404();
                }
            }
            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        android.webkit.WebResourceError error) {
                if (Build.VERSION.SDK_INT >= 23 && request != null && request.isForMainFrame()) {
                    recoverFrom404();
                }
            }
            @Override
            public void onReceivedError(WebView view, int errorCode,
                                        String description, String failingUrl) {
                if (failingUrl != null && baseUrl != null && failingUrl.startsWith(baseUrl)) {
                    recoverFrom404();
                }
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(web, lp);
        setContentView(root);
    }

    private boolean handleUrl(Uri u) {
        if (u == null) return true;
        if ("127.0.0.1".equals(u.getHost()) || "localhost".equals(u.getHost())) {
            /* A deliberate link tap starts a fresh reading sequence. */
            resetBackStage();
            return false;
        }
        /* v1.3.8: an in-page TOC anchor (#tf-sec-N) is sometimes delivered as a
           RELATIVE Uri with no host. The old code sent it to ACTION_VIEW and
           returned true, which swallowed the jump completely. Never intercept
           relative / fragment-only navigation. */
        if (u.isRelative()) return false;
        String s = u.toString();
        if (s.startsWith("#")) return false;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) {}
        return true;
    }

    /* v1.3.8: a 404 / load failure on the MAIN frame must never be the last
       thing shown on a phone. Go back to the library once with a short reason;
       the guard plus cooldown keeps a genuinely missing card from looping. */
    private void recoverFrom404() {
        if (baseUrl == null || web == null || recovered404) return;
        recovered404 = true;
        stopReading();
        toast(I18n.t(R.string.toast_page_missing));
        web.loadUrl(baseUrl);
        progressHandler.postDelayed(new Runnable() {
            public void run() { recovered404 = false; }
        }, 4000);
    }

    private Button addButton(LinearLayout bar, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(16, 6, 16, 6);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(4, 2, 4, 6);
        bar.addView(b, lp);
        return b;
    }

    private void showSelfPlayerHint() {
        Toast.makeText(this, I18n.t(R.string.toast_self_player), Toast.LENGTH_SHORT).show();
    }

    private void applySelfPlayerUi(boolean own) {
        selfPlayerPage = own;
        float a = own ? 0.4f : 1.0f;
        /* When the device has no speech engine the buttons are already gone;
           fading a GONE view would be pointless (and would look like a bug if
           some future path made it visible again). */
        if (btnRead != null && ttsAvailable) btnRead.setAlpha(a);
        if (btnStop != null && ttsAvailable) btnStop.setAlpha(a);
    }

    /** A page that ships its own <audio> + speed control (or declares the
        <meta name="tf-reader" content="self-player"> opt-out) must not show
        two sets of playback controls. Grey out the two native read buttons
        and explain on tap instead of silently doing nothing. */
    private void detectSelfPlayer(WebView view) {
        String js = "(function(){" +
                "if(document.querySelector('meta[name=\"tf-reader\"][content=\"self-player\"]'))return '1';" +
                "if(document.querySelector('audio')&&document.querySelector(" +
                "'#speedSelect,.speed-select,select[name*=\"speed\"],select[name*=\"rate\"],[data-tf-rate]'))return '1';" +
                "return '0';})()";
        try {
            view.evaluateJavascript(js, new ValueCallback<String>() {
                @Override public void onReceiveValue(String value) {
                    final boolean own = value != null && value.indexOf('1') >= 0;
                    runOnUiThread(new Runnable() {
                        public void run() { applySelfPlayerUi(own); }
                    });
                }
            });
        } catch (Exception ignored) {}
    }

    private void safeJs(String js) {
        try { web.evaluateJavascript(js, null); } catch (Exception ignored) {}
    }

    /** Idempotent: Java engine + injected JS state machine + visible status line. */
    private void stopReading() {
        if (tts != null) tts.stopAll();
        safeJs("window.__tfStopAll&&window.__tfStopAll()");
        if (!ttsAvailable) return;   // never claim "double-tap to read" is possible
        ttsState = I18n.t(R.string.tts_state_stopped);
        updateStatus();
    }

    @Override
    public void onState(String text) {
        String t = text == null ? "" : text;
        if (t.equals(ttsState)) return;   // no TextView relayout when unchanged
        ttsState = t;
        updateStatus();
    }

    /** No usable speech engine: drop the reading controls for this whole session.
        The server also stops injecting the bridge, so pages never build a bar. */
    @Override
    public void onTtsUnavailable(String reason) {
        TtsBridge.debugLog("onTtsUnavailable: " + reason + " (controls hidden; will re-probe on next resume)");
        ttsAvailable = false;
        if (btnRead != null) btnRead.setVisibility(View.GONE);
        if (btnStop != null) btnStop.setVisibility(View.GONE);
        if (ttsNoticeShown) return;
        ttsNoticeShown = true;
        /* Older devices are excluded on purpose, so say so instead of blaming a
           missing engine the user may have just installed. */
        boolean legacyNoTts = "legacy-no-tts".equals(reason);
        /* Song 11-15: the status line must NOT say "不提供语音". The compact
           line already carries no reading state at all, so leave it empty. */
        ttsState = "";
        updateStatus();
        /* A genuinely missing engine on a modern phone is worth explaining
           once; on the 4.4 legacy build TTS is intentionally absent, so stay
           silent instead of nagging on every launch. */
        if (!legacyNoTts) {
            Toast.makeText(this,
                    I18n.t(R.string.toast_no_tts),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void updateStatus() {
        if (status == null) return;
        /* Compact one-line status (Song, 11-13): "博雅阅读 · 文件XX · 进度X%
           · 字号X% · 背景Y". The reading state is no longer repeated here -- it
           lives on the TTS bar, which now hides itself when not reading. The
           library label is dropped too; it was the main reason the line wrapped. */
        status.setText(I18n.t(R.string.status_prefix) + indexedInfo +
                (progressPercent >= 0 ? I18n.t(R.string.status_progress) + progressPercent + "%" : "") +
                I18n.t(R.string.status_zoom) + textZoom + I18n.t(R.string.status_background) + themeShort()[themeIdx]);
    }

    private void changeZoom(int delta) {
        int next = textZoom + delta;
        /* The old 200% ceiling made A+ stop responding on large EPUB pages.
           Allow genuine large print; only the physical sanity bounds remain. */
        if (next < 50) { next = 50; toast(I18n.t(R.string.toast_zoom_min)); }
        if (next > 400) { next = 400; toast(I18n.t(R.string.toast_zoom_max)); }
        if (next == textZoom) return;
        textZoom = next;
        web.getSettings().setTextZoom(textZoom);
        updateStatus();
    }

    /* ===================== v1.2.5 reading backgrounds ===================== */

    private void showLanguageDialog() {
        final String[] codes = { "", "zh-CN", "en", "zh-TW" };
        final String[] names = {
                I18n.t(R.string.lang_follow_system),
                I18n.t(R.string.lang_simplified),
                I18n.t(R.string.lang_english),
                I18n.t(R.string.lang_traditional)
        };
        String cur = getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_LANG, "");
        int checked = 0;
        for (int i = 0; i < codes.length; i++) if (codes[i].equals(cur)) checked = i;
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.lang_dialog_title))
                .setSingleChoiceItems(names, checked, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putString(KEY_LANG, codes[which]).commit();
                        d.dismiss();
                        recreate();
                    }
                })
                .setNegativeButton(I18n.t(R.string.dlg_cancel), null)
                .show();
    }

    private void showThemeDialog() {
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_single_choice, themeNames()) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                TextView tv = (TextView) v;
                GradientDrawable swatch = new GradientDrawable();
                swatch.setColor(THEME_SWATCH[position]);
                swatch.setStroke(1, 0xFFBDBDBD);
                swatch.setSize(44, 44);
                tv.setCompoundDrawablesWithIntrinsicBounds(swatch, null, null, null);
                tv.setCompoundDrawablePadding(18);
                tv.setPadding(18, 10, 16, 10);
                return v;
            }
        };
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.dlg_reading_bg))
                .setSingleChoiceItems(adapter, themeIdx, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        chooseTheme(which);
                        d.dismiss();
                    }
                })
                .setNegativeButton(I18n.t(R.string.dlg_cancel), null)
                .show();
    }

    /* NOT named setTheme(): android.content.Context already has a public
       setTheme(int), and a private overload cannot override it (javac error). */
    private void chooseTheme(int idx) {
        if (idx < 0 || idx >= themeNames().length) return;
        themeIdx = idx;
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putInt(KEY_THEME, idx).commit();
        applyTheme();
        updateStatus();
    }

    /** 2026-12-09：窗口/根布局底色＝当前主题的 bg 色。主题未选（0=原样）
        或无对应色表时回落到原米白 0xFFF7F4EE（与 v1.6.6 及之前一致）。 */
    private int rootBgColor() {
        try {
            if (themeIdx > 0 && themeIdx < THEME_COLORS.length && THEME_COLORS[themeIdx] != null) {
                return android.graphics.Color.parseColor(THEME_COLORS[themeIdx][0]);
            }
        } catch (Throwable ignored) {}
        return 0xFFF7F4EE;
    }

    private void applyTheme() {
        if (web == null) return;
        String css = themeCss(themeIdx);
        if (css == null) {
            safeJs("(function(){var s=document.getElementById('__tf_theme');" +
                    "if(s&&s.parentNode)s.parentNode.removeChild(s);})()");
            return;
        }
        safeJs("(function(){var s=document.getElementById('__tf_theme');" +
                "if(!s){s=document.createElement('style');s.id='__tf_theme';" +
                "(document.head||document.documentElement).appendChild(s);}" +
                "s.textContent=" + jsQuote(css) + ";})()");
    }

    /** 全文搜索对话框：输入关键词 → 注入 JS 对当前正文高亮命中、计数、上下跳转。
        高亮用 <mark data-tf-search> 包裹，跳转 scrollIntoView。全部在页面 DOM 内完成，
        不重排文档、不影响 TTS 桥与章节条。 */
    private void showSearchDialog() {
        /* 标题行：「搜索」+ 右上角关闭叉号（2026-12-18 用户要求：搜索框要有显式退出）。
           用 setCustomTitle 放一条横向条：左边标题文本、右边 ✕ 按钮，✕ 点击即关闭对话框。 */
        final android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        final android.widget.LinearLayout top = new android.widget.LinearLayout(this);
        top.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.view.ViewGroup.MarginLayoutParams m = new android.view.ViewGroup.MarginLayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        m.setMargins(dp(16), dp(10), dp(16), 0);
        top.setLayoutParams(m);
        final android.widget.TextView title = new android.widget.TextView(this);
        title.setText(I18n.t(R.string.btn_search));
        title.setTextSize(17);
        title.setTextColor(0xFF8a6a2f);
        android.widget.LinearLayout.LayoutParams tl = new android.widget.LinearLayout.LayoutParams(
                0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        top.addView(title, tl);
        final android.widget.TextView close = new android.widget.TextView(this);
        close.setText("✕");
        close.setTextSize(18);
        close.setTextColor(0xFF6b5c48);
        close.setPadding(dp(14), dp(4), dp(4), dp(4));
        top.addView(close, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        b.setCustomTitle(top);
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setHint(I18n.t(R.string.search_hint));
        input.setSingleLine(true);
        input.setPadding(dp(16), dp(8), dp(16), 0);
        final android.app.AlertDialog dlg = b
                .setView(input)
                .setPositiveButton(I18n.t(R.string.search_next), null)
                .setNegativeButton(I18n.t(R.string.search_prev), null)
                .setNeutralButton(I18n.t(R.string.search_clear), null)
                .create();
        dlg.show();
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                clearSearchHighlights();
                dlg.dismiss();
            }
        });
        final View posBtn = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        final View prevBtn = dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
        final View clrBtn = dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL);
        /* 命中数回显到对话框标题行（不覆盖 ✕ 的布局）。 */
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) {}
            public void onTextChanged(CharSequence s, int a, int b2, int c) {}
            public void afterTextChanged(Editable s) {
                runSearch(s.toString());
            }
        });
        input.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            public boolean onEditorAction(android.widget.TextView v, int actionId, KeyEvent event) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    searchStep(1); return true;
                }
                return false;
            }
        });
        posBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { searchStep(1); }
        });
        if (prevBtn != null) {
            prevBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { searchStep(-1); }
            });
        }
        if (clrBtn != null) {
            clrBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { clearSearchHighlights(); }
            });
        }
    }

    /** 用当前输入关键词执行搜索：注入 JS 高亮全部命中，返回 "命中号/总数"。 */
    private void runSearch(final String rawKeyword) {
        final String kw = rawKeyword == null ? "" : rawKeyword.trim();
        if (kw.length() == 0) { clearSearchHighlights(); return; }
        String js =
            "(function(){" +
            "try{" +
            "var q=" + jsQuote(kw) + ";" +
            "if(!q)return '0 / 0';" +
            "var root=document.body||document.documentElement;" +
            "var prev=window.__tfSearchRoots||[];" +
            "for(var p=0;p<prev.length;p++){try{prev[p].removeAttribute('data-tf-search');" +
            "prev[p].style.outline='';prev[p].style.backgroundColor='';}catch(e){}}" +
            "window.__tfSearchRoots=[];window.__tfSearchCur=0;" +
            "var all=root.getElementsByTagName('*');" +
            "var cands=[];for(var i=0;i<all.length;i++){var el=all[i];" +
            "var tag=(el.tagName||'').toLowerCase();" +
            "if(tag==='script'||tag==='style')continue;" +
            "var t=(el.textContent||'');" +
            "if(t.toLowerCase().indexOf(q.toLowerCase())<0)continue;" +
            "if(el.childNodes.length===1&&el.childNodes[0].nodeType===3&&t.length>0)" +
            "{cands.push(el);}}" +
            "var matches=[];for(var j=0;j<cands.length;j++){" +
            "var el2=cands[j];var low=(el2.textContent||'').toLowerCase();" +
            "var start=0,cnt=0;while((start=low.indexOf(q.toLowerCase(),start))>=0){cnt++;start+=q.length;}" +
            "if(cnt>0){matches.push(el2);}}" +
            "if(matches.length===0)return '0 / 0';" +
            "for(var m=0;m<matches.length;m++){var el3=matches[m];" +
            "el3.setAttribute('data-tf-search','1');" +
            "el3.style.outline='2px solid #f5a623';el3.style.backgroundColor='rgba(245,166,35,.28)';}" +
            "window.__tfSearchRoots=matches;window.__tfSearchCur=0;" +
            "try{matches[0].scrollIntoView({block:'center',behavior:'smooth'});}catch(e){try{matches[0].scrollIntoView();}catch(e2){}}" +
            "return (1)+' / '+matches.length;" +
            "}catch(e){return '0 / 0';}})()";
        web.evaluateJavascript(js, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        String t = value == null ? "0 / 0" : value.trim();
                        if (t.startsWith("\"")) t = t.substring(1, t.length() - 1);
                        try {
                            if (t.equals("0 / 0")) toast(I18n.t(R.string.search_none));
                        } catch (Throwable ignored) {}
                    }
                });
            }
        });
    }

    /** 跳到下一个/上一个命中。cur 为 0..N-1。 */
    private void searchStep(int dir) {
        String js =
            "(function(){try{" +
            "var ms=window.__tfSearchRoots||[];if(!ms.length)return;" +
            "var n=ms.length,cur=window.__tfSearchCur|0;" +
            "for(var i=0;i<ms.length;i++){try{ms[i].removeAttribute('data-tf-search');" +
            "ms[i].style.outline='';ms[i].style.backgroundColor='';}catch(e){}}" +
            "cur=(cur+" + dir + "+n)%n;if(cur<0)cur=n-1;" +
            "window.__tfSearchCur=cur;" +
            "var el=ms[cur];el.setAttribute('data-tf-search','1');" +
            "el.style.outline='2px solid #e8590c';el.style.backgroundColor='rgba(232,89,12,.32)';" +
            "el.scrollIntoView({block:'center',behavior:'smooth'});" +
            "}catch(e){}})()";
        safeJs(js);
    }

    /** 清除全部搜索高亮。 */
    private void clearSearchHighlights() {
        String js =
            "(function(){try{" +
            "var ms=window.__tfSearchRoots||[];" +
            "for(var i=0;i<ms.length;i++){try{ms[i].removeAttribute('data-tf-search');" +
            "ms[i].style.outline='';ms[i].style.backgroundColor='';}catch(e){}}" +
            "window.__tfSearchRoots=[];window.__tfSearchCur=0;" +
            "}catch(e){}})()";
        safeJs(js);
    }

    /* ===================== 2026-12-18 字体族 + 简繁（注入通道） =====================
       与主题同走「注入 <style> / 注入 JS」的路子：不内嵌 TTF，零体积增量，
       老机（4.4）也能跑。字体族只切 CSS font-family，字号仍归 A+/A- (setTextZoom)。
       简繁用一张紧凑的「常用字映射表」对正文做原地替换（简→繁 / 繁→简），
       不引 OpenCC、不联网，内存安全。映射表见 frMap()。 */

    /** 0 默认 / 1 衬线 / 2 无衬线 / 3 等宽。返回注入到 <style id="__tf_font"> 的 CSS。 */
    private static String fontFamilyCss(int idx) {
        String ff;
        switch (idx) {
            case 1:  ff = "'Noto Serif CJK SC','Source Han Serif SC','SimSun','Songti SC',serif"; break;
            case 2:  ff = "'Noto Sans CJK SC','Source Han Sans SC','PingFang SC','Microsoft YaHei',sans-serif"; break;
            case 3:  ff = "'Noto Sans Mono CJK SC','Roboto Mono','Courier New',monospace"; break;
            default: ff = "";  /* 0 = 跟随系统默认，不注入任何 font-family */
        }
        if (ff.length() == 0) return null;
        return "body,p,div,span,li,ul,ol,h1,h2,h3,h4,h5,h6,blockquote,dd,dt," +
               "pre,code,td,th,section,article,main,header,footer," +
               ".__tf_toc,#__tf_chapnav,#__tf_tts_bar{font-family:" + ff + "!important}";
    }

    /** 应用字体族：idx==0（默认）时移除注入样式，否则写入/更新 <style id="__tf_font">。 */
    private void applyFontFamily() {
        if (web == null) return;
        String css = fontFamilyCss(fontIdx);
        if (css == null) {
            safeJs("(function(){var s=document.getElementById('__tf_font');" +
                    "if(s&&s.parentNode)s.parentNode.removeChild(s);})()");
            return;
        }
        safeJs("(function(){var s=document.getElementById('__tf_font');" +
                "if(!s){s=document.createElement('style');s.id='__tf_font';" +
                "(document.head||document.documentElement).appendChild(s);}" +
                "s.textContent=" + jsQuote(css) + ";})()");
    }

    /** 字体族选择器：4 档（默认/衬线/无衬线/等宽），选中后落库 + 即时注入。 */
    private void showFontDialog() { showFontDialog(null); }

    /** valueView 非空时选中后立即回写设置面板那一行的显示（修复静态快照不同步）。 */
    private void showFontDialog(final TextView valueView) {
        final String[] names = {
                I18n.t(R.string.font_default),
                I18n.t(R.string.font_serif),
                I18n.t(R.string.font_sans),
                I18n.t(R.string.font_mono)
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.settings_fontfamily_label))
                .setSingleChoiceItems(names, fontIdx,
                        new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which != fontIdx) {
                                    fontIdx = which;
                                    getSharedPreferences(PREF, MODE_PRIVATE)
                                            .edit().putInt(KEY_FONT, which).commit();
                                    applyFontFamily();
                                    updateStatus();
                                }
                                if (valueView != null && which >= 0 && which < names.length)
                                    valueView.setText(names[which]);
                                d.dismiss();
                            }
                        })
                .setNegativeButton(I18n.t(R.string.dlg_cancel), null)
                .show();
    }

    /** 简繁模式：0 自动 / 1 简体 / 2 繁体。注入 JS 对正文文本节点做原地替换。
        转换只作用在 <body> 的文本节点（不碰 <head>/<script>/<style>，不碰标签名），
        因此 TTS 桥、章节条、进度条都不受影响。 */
    private void applyScript() {
        if (web == null) return;
        if (frIdx == 0) {
            safeJs("(function(){try{document.documentElement.removeAttribute('data-tf-fr');}" +
                    "catch(e){}})()");
            return;
        }
        /* 注入映射表 + 转换器。映射表较大时拆成两次 eval，避免单条 JS 过长。
           关键：JS 里绝不能出现 frIdx（Java 变量，JS 作用域里不存在）；方向必须
           在 Java 侧求值成字符串（'toSimp'/'toTrad'）再拼进去，否则运行时 ReferenceError
           被 catch 吞掉、转换静默不生效。 */
        /* 2026-12-18 修复（用户报"选繁体还是简体"）：旧注入 JS 有两处硬错——
           ① 结尾 "}});}catch(e){}})()" 的 catch 没有配对 try、IIFE 括号错乱，整段被
              WebView 静默丢弃（Node --check 实测 SyntaxError: Unexpected token ')'）；
           ② 转换是原地替换、不可逆，切回自动/简体时原文已被覆盖，无法还原。
           重写为：首次转换前把原文存到 window.__tfFrSrc（以节点为键），每次切换都
           从「原文」用当前方向的表重新生成。结构严格 IIFE + try/catch，node --check 校验。 */
        /* 2026-12-18 改用系统 ICU Transliterator 生成映射表（替代手写 242 字表）：
           零 APK 体积增量、覆盖 CJK 基本区全部常用字。android.jar 自带
           android.icu.text.Transliterator（API 24+，正好是本项目 minSdk）。
           ICU 初始化失败时降级到手写字表，保证不崩。 */
        String simpTable = icuMap("Han-Simp", "toSimp");
        String tradTable = icuMap("Han-Trad", "toTrad");
        /* 降级：ICU 不可用时用手写 242 字表兜底，保证功能不缺失。 */
        if (simpTable == null) simpTable = frMap("toSimp");
        if (tradTable == null) tradTable = frMap("toTrad");
        String js =
            "(function(){" +
            "try{" +
            "window.__tfFrM={toSimp:" + simpTable + ",toTrad:" + tradTable + "};" +
            "if(!window.__tfFrSrc){window.__tfFrSrc=[];}" +
            "if(!window.__tfApplyFr){window.__tfApplyFr=function(mode){" +
            "var map=mode===1?window.__tfFrM.toSimp:(mode===2?window.__tfFrM.toTrad:null);" +
            "var nodes=document.body?document.body.querySelectorAll('*'):[];" +
            "for(var i=0;i<nodes.length;i++){" +
            "var el=nodes[i];var tag=(el.tagName||'').toLowerCase();" +
            "if(tag==='script'||tag==='style'||tag==='code'||tag==='pre')continue;" +
            "var kids=el.childNodes;" +
            "for(var j=0;j<kids.length;j++){" +
            "var n=kids[j];if(n.nodeType!==3)continue;" +
            "var cur=n.nodeValue;if(!cur||cur.length<1)continue;" +
            "if(n.__tfFrOrig===undefined)n.__tfFrOrig=cur;" +
            "var src=n.__tfFrOrig;var out=src;" +
            "if(map){out='';for(var k=0;k<src.length;k++){" +
            "var c=src.charAt(k);out+=(map[c]!==undefined?map[c]:c);}}" +
            "if(out!==cur)n.nodeValue=out;" +
            "}}}};" +
            "}catch(e){}" +
            "})()";
        safeJs(js);
        /* 调用也包成 IIFE，避免裸 try 语句在部分 WebView 上的解析差异。 */
        safeJs("(function(){try{" +
               "if(window.__tfApplyFr)window.__tfApplyFr(" + frIdx + ");" +
               "document.documentElement.setAttribute('data-tf-fr','" + frIdx + "');" +
               "}catch(e){}})()");
    }

    /** 简繁模式选择器：0 自动 / 1 简体 / 2 繁体。 */
    private void showScriptDialog() { showScriptDialog(null); }

    /** valueView 非空时选中后立即回写设置面板那一行的显示（修复退出后显示旧值）。 */
    private void showScriptDialog(final TextView valueView) {
        final String[] names = {
                I18n.t(R.string.script_auto),
                I18n.t(R.string.script_simp),
                I18n.t(R.string.script_trad)
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.settings_script_label))
                .setSingleChoiceItems(names, frIdx,
                        new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int which) {
                                frIdx = which;
                                getSharedPreferences(PREF, MODE_PRIVATE)
                                        .edit().putInt(KEY_FR, which).commit();
                                applyScript();
                                updateStatus();
                                if (valueView != null && which >= 0 && which < names.length)
                                    valueView.setText(names[which]);
                                d.dismiss();
                            }
                        })
                .setNegativeButton(I18n.t(R.string.dlg_cancel), null)
                .show();
    }

    /* ==== 2026-12-18：系统 ICU 简繁转换（零体积、覆盖完整）====
        android.icu.text.Transliterator 是 Android 系统自带（API 24+，本项目
         minSdk 24 正好支持），Han-Simp / Han-Trad 是 ICU 标准简繁转换 ID。
         遍历 CJK 基本区生成「字形不同」的映射表，一次性缓存复用。
         相比手写 242 字表：覆盖 3500+ 常用字、零 APK 体积增量、系统级准确。
         ICU 初始化或运行失败时返回 null，调用方降级到手写字表。 */
    private static String[] ICU_MAP_CACHE = new String[2]; // 0=toSimp 1=toTrad

    private static String icuMap(String icuId, String dir) {
        int slot = "toSimp".equals(dir) ? 0 : 1;
        if (ICU_MAP_CACHE[slot] != null) return ICU_MAP_CACHE[slot];
        try {
            android.icu.text.Transliterator tr =
                    android.icu.text.Transliterator.getInstance(icuId);
            StringBuilder sb = new StringBuilder(4096);
            boolean first = true;
            /* CJK 统一表意文字基本区 U+4E00..U+9FFF，覆盖全部简体常用字。
               扩展区 A（U+3400..U+4DBF）冷僻字不收，避免表过大。 */
            for (int cp = 0x4E00; cp <= 0x9FFF; cp++) {
                String src = String.valueOf((char) cp);
                String dst = tr.transliterate(src);
                if (dst == null || dst.length() != 1 || dst.equals(src)) continue;
                /* 过滤 ICU 可能吐出的组合/代理字符，表只收单 BMP 汉字。 */
                if (dst.charAt(0) < 0x3400 || dst.charAt(0) > 0x9FFF) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append('"').append(src).append("\":\"").append(dst).append('"');
            }
            String map = "{" + sb + "}";
            ICU_MAP_CACHE[slot] = map;
            return map;
        } catch (Throwable e) {
            /* ICU 不可用（老系统/精简 ROM）→ 交回手写字表兜底。 */
            return null;
        }
    }

    /** 生成紧凑的简繁常用字映射表（JSON 对象字面量）——ICU 不可用时的兜底。
        按 dir：toSimp 以「繁體」为键→简体值；toTrad 以「简体」为键→繁體值。 */
    private static String frMap(String dir) {
        /* 简体(左) ↔ 繁體(右)：仅列字形有差异的高频字，已去重。 */
        String[] pairs = {
            "个↔個","与↔與","书↔書","乐↔樂","丰↔豐","习↔習","亏↔虧",
            "兰↔蘭","关↔關","状↔狀","义↔義","乌↔烏","传↔傳","伤↔傷",
            "伦↔倫","伪↔偽","体↔體","余↔餘","佣↔傭","儿↔兒","贪↔貪",
            "县↔縣","钟↔鍾","伟↔偉","凤↔鳳","凯↔凱","击↔擊","区↔區",
            "划↔劃","却↔卻","历↔歷","归↔歸","弯↔彎","张↔張","当↔當",
            "录↔錄","刘↔劉","齐↔齊","币↔幣","师↔師","帅↔帥","几↔幾",
            "声↔聲","处↔處","冯↔馮","冲↔沖","决↔決","况↔況","冻↔凍",
            "净↔淨","减↔減","凑↔湊","兴↔興","动↔動","势↔勢","刚↔剛",
            "创↔創","号↔號","叹↔嘆","则↔則","尽↔盡","让↔讓","励↔勵",
            "劳↔勞","奋↔奮","劝↔勸","劲↔勁","协↔協","单↔單","卖↔賣",
            "卫↔衛","厂↔廠","厅↔廳","压↔壓","双↔雙","写↔寫","军↔軍",
            "农↔農","块↔塊","坚↔堅","坛↔壇","备↔備","响↔響","满↔滿",
            "强↔強","汉↔漢","温↔溫","没↔沒","淀↔澱","测↔測",
            "浑↔渾","湾↔灣","潜↔潛","泪↔淚","边↔邊","过↔過","还↔還",
            "进↔進","远↔遠","连↔連","达↔達","运↔運","这↔這","里↔裡",
            "为↔為","从↔從","对↔對","关↔關","发↔發","现↔現","实↔實",
            "说↔說","话↔話","语↔語","读↔讀","写↔寫","书↔書","学↔學",
            "电↔電","视↔視","觉↔覺","听↔聽","声↔聲","时↔時","间↔間"
        };
        StringBuilder sb = new StringBuilder(pairs.length * 14 + 16);
        sb.append('{');
        boolean first = true;
        /* 用已见 key 去重（pairs 里有重复字），避免 JSON 键冲突。 */
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (String p : pairs) {
            int a = p.indexOf('↔');
            if (a < 1) continue;
            String l = p.substring(0, a), r = p.substring(a + 1);
            if (l.equals(r)) continue;          /* 恒等字跳过 */
            String key, val;
            if ("toSimp".equals(dir)) { key = r; val = l; }
            else { key = l; val = r; }
            if (!seen.add(key)) continue;      /* 同 key 只留第一条 */
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(key).append("\":\"").append(val).append('"');
        }
        sb.append('}');
        return sb.toString();
    }

    private static String themeCss(int idx) {
        if (idx <= 0 || idx >= THEME_COLORS.length || THEME_COLORS[idx] == null) return null;
        String[] c = THEME_COLORS[idx];
        return "html{--tf-bg:" + c[0] + ";--tf-fg:" + c[1] +
                ";--tf-bar-bg:" + c[2] + ";--tf-bar-fg:" + c[3] +
                ";--tf-line:" + c[4] + ";--tf-btn:" + c[5] +
                ";--tf-accent:" + c[6] + ";--tf-hl:" + c[7] + ";--tf-code:" + c[8] + "}" +
                "html,body{background-color:var(--tf-bg)!important;color:var(--tf-fg)!important}" +
                "body p,body div,body span,body li,body h1,body h2,body h3,body h4,body h5," +
                "body h6,body blockquote,body td,body th,body a,body em,body strong," +
                "body small,body b,body i,body section,body article,body main,body header," +
                "body footer,body ul,body ol,body table,body figure,body figcaption," +
                "body pre,body code{color:var(--tf-fg)!important}" +
                /* Clear white container blocks that EPUBs often hard-code. Low
                   specificity on purpose: the ID rules below and class rules in
                   the bridge (.warn/.__tf_active) must still win. */
                "body div,body td,body th,body section,body article,body main" +
                "{background-color:transparent!important}" +
                "body pre,body code,.warn{background-color:var(--tf-code)!important}" +
                /* The progress track is a plain <div>, so the blanket clear
                   above would wipe it out; give the bar's internals back their
                   own colours with ID-level specificity. */
                "#__tf_tts_bar .__tf_prog{background-color:var(--tf-line)!important}" +
                "#__tf_tts_bar,#__tf_chapnav{background-color:var(--tf-bar-bg)!important}" +
                "#__tf_tts_bar,#__tf_tts_bar *,#__tf_chapnav,#__tf_chapnav a" +
                "{color:var(--tf-bar-fg)!important}" +
                "#__tf_chapnav a.__dis{opacity:.5}";
    }

    private static String jsQuote(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'")
                      .replace("\r", "").replace("\n", "\\n") + "'";
    }

    /** dp → px。供搜索框等自定义 UI 用（2026-12-18 加）。 */
    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private byte[] readAsset(String name) {
        InputStream in = null;
        try {
            in = getAssets().open(name);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        } finally {
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }

    /* v1.2.9: the picker belongs to the system, so its privacy warning cannot
       be removed from the app. What we CAN do is (a) state the one rule before
       the picker ever appears, and (b) open the picker inside a grantable
       folder instead of at the volume root. */
    private void showFirstRunGuide() {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.dlg_pick_folder))
                .setMessage("建议在存储或 TF 卡的根目录里建一个 Books 文件夹，把书都放进去；App 会自动把它当作书库。\n\n"
                        + "请指定一个存放读物的文件夹。在接下来的系统窗口里，请【进入一个具体文件夹】"
                        + "（优先选 Books）再点「使用此文件夹」。\n"
                        + "不要停在「内部存储」根目录或 Download。\n\n"
                        + "读物在 TF 卡上：点左上角 ☰ 切换到 SD 卡，同样进入卡内某个文件夹。")
                .setCancelable(false)
                .setPositiveButton("选择文件夹", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { pickFolder(); }
                })
                .setNegativeButton("稍后", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        indexedInfo = I18n.t(R.string.status_no_dir_hint);
                        updateStatus();
                    }
                })
                .show();
    }

        /* 21:2x: choose the SAF starting folder from the ACTUAL storage layout.
       getExternalFilesDirs() is a public API-19 call that needs no permission:
       entry 0 is internal (/storage/emulated/...), any later MOUNTED entry is
       a real removable card (/storage/<vol>/Android/data/...). That <vol> token
       is exactly the root id the externalstorage DocumentsProvider expects in
       a document id, so we can aim EXTRA_INITIAL_URI at that card's Books
       without guessing a UUID or asking for MANAGE_EXTERNAL_STORAGE.
       No removable card => "primary", i.e. internal storage (OPPO / vivo). */
    private String removableVol() {
        try {
            File[] dirs = getExternalFilesDirs(null);
            if (dirs == null) return null;
            for (int i = 0; i < dirs.length; i++) {
                File d = dirs[i];
                if (d == null) continue;
                String p = d.getAbsolutePath();
                int k = p.indexOf("/storage/");
                if (k < 0) continue;
                String rest = p.substring(k + "/storage/".length());
                int slash = rest.indexOf('/');
                if (slash <= 0) continue;
                String vol = rest.substring(0, slash);
                if (vol.length() == 0 || "emulated".equals(vol)) continue;
                if (d.isDirectory()) return vol;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            i.putExtra("android.content.extra.SHOW_ADVANCED", true);
            /* API 26+: DocumentsUI treats EXTRA_INITIAL_URI as its starting
               location. 21:2x pick Books on the card when one is mounted,
               otherwise Books on internal storage; both are real folders a
               grant can be made on, so the root-level warning card stays away.
               ROMs that ignore the hint keep the pre-21:2x behaviour. */
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    String vol = removableVol();
                    String docId = (vol == null ? "primary" : vol) + ":Books";
                    Uri start = DocumentsContract.buildDocumentUriUsingTree(
                            DocumentsContract.buildTreeDocumentUri(
                                    EXT_STORAGE_AUTHORITY, docId),
                            docId);
                    i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, start);
                } catch (Throwable ignored) {}
            }
            startActivityForResult(i, REQ_TREE);
        } catch (Exception e) {
            toast(I18n.t(R.string.toast_picker_fail) + e.getMessage());
        }
    }

    /** Android 11+ forbids granting a volume root and the Download folder.
        A few ROMs let the user pick them anyway and then fail silently; catch
        that here so the outcome is explained instead of looking like a crash. */
    private boolean isBlockedRoot(Uri tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            if (id == null) return false;
            String s = id.toLowerCase(java.util.Locale.ROOT);
            return s.endsWith(":") || s.endsWith(":download");
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TREE) return;
        if (resultCode != RESULT_OK || data == null) {
            /* Cancelled: never loop the picker. Leave a visible way back. */
            if (!treeGranted) {
                indexedInfo = I18n.t(R.string.status_no_dir_hint);
                updateStatus();
            }
            return;
        }
        Uri tree = data.getData();
        if (tree == null) return;
        if (isBlockedRoot(tree)) {
            indexedInfo = I18n.t(R.string.status_need_subfolder);
            updateStatus();
            toast("存储根目录 / Download 不能作为书库，请进入一个具体文件夹后再选");
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            toast(I18n.t(R.string.toast_grant_warn));
        }
        treeGranted = true;
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_TREE, tree.toString()).commit();
        loadTree(tree, true);
    }

    /* ===================== Legacy (API < 21): auto-locate /Books ============= */
    /** Scan the storage roots for a /Books directory. Android 4.4.4 has no SAF
        picker (API 21+), so the app just reads the shared external card directly.
        The NCE card package ships its NCE system at /Books/nce, i.e. a subfolder. */
    private File locateBooksDir() {
        for (File root : storageRoots()) {
            File books = new File(root, "Books");
            if (books.isDirectory()) return books;
        }
        return null;
    }

    /** Candidate storage roots: the default external dir plus every /storage/NN
        or /storage/emulated/NN (removable SD cards). On 4.4.4 these are readable
        as plain java.io.File paths. */
    private File[] storageRoots() {
        List<File> roots = new ArrayList<File>();
        try {
            File d = android.os.Environment.getExternalStorageDirectory();
            if (d != null && d.isDirectory()) roots.add(d);
        } catch (Throwable ignored) {}
        File storage = new File("/storage");
        if (storage.isDirectory()) {
            String[] names = storage.list();
            if (names != null) {
                for (String n : names) {
                    File v = new File(storage, n);
                    if (v.isDirectory()) roots.add(v);
                }
            }
        }
        return roots.toArray(new File[0]);
    }

    /** Legacy: the index was already built from /Books in onCreate; just refresh
        the status line and open the reader root (server prefers index.legacy.html
        when present). */
    private void loadLegacyIndex() {
        indexedInfo = I18n.t(R.string.status_loading_books);
        updateStatus();
        new Thread(new Runnable() {
            public void run() {
                final int n = index.size();
                final String lib = index.getLibraryLabel();
                runOnUiThread(new Runnable() {
                    public void run() {
                        resetBackStage();
                        int pdfs = index.getPdfCount();
                        libraryInfo = lib.length() > 0 ? I18n.t(R.string.status_library) + lib + " · " : "";
                        indexedInfo = I18n.t(R.string.status_files) + n
                                + (pdfs > 0 ? I18n.t(R.string.status_pdfs) + pdfs : "");
                        updateStatus();
                        if (n == 0) toast(I18n.t(R.string.toast_books_empty));
                        stopReading();
                        web.loadUrl(baseUrl);
                    }
                });
            }
        }, "tf-legacy-index").start();
    }

    /* 2026-12-01 (Song): helpers for exiting Open-with mode without a full relaunch.
       The persisted tree URI is the user's most recent library folder; rebuilding
       the SAF index from it lets 选目录 act as a real escape hatch. If no tree
       was ever persisted, the only honest answer is the launcher icon. */
    private Uri persistedTreeUri() {
        /* 1) The KEY_TREE string is the source of truth for "which folder the
           user last opened". It survives even if the OS later drops the
           persistable UriPermission (some OEMs do this on reboot), so try it
           first and only fall back to the permission list. */
        String saved;
        try {
            saved = getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_TREE, null);
        } catch (Throwable e) { saved = null; }
        if (saved != null && saved.length() > 0) {
            try {
                Uri u = Uri.parse(saved);
                /* Only trust it if the OS still recognises it as a persistable
                   tree Uri; a stale content:// from a previous app install
                   would otherwise 404 on rebuild. */
                for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                    if (p.getUri().equals(u) && p.isReadPermission()) return u;
                }
                /* If the tree was ever picked via SAF, the persistable grant
                   typically survives the OS reboot even when the KEY_TREE
                   string still points at the same Uri. We cannot know without
                   asking the resolver, so accept KEY_TREE alone and let
                   SafIndex.rebuild() surface any "can't read" failure as a
                   toast, not as a silent wrong folder. */
                return u;
            } catch (Throwable ignored) {}
        }
        /* 2) Otherwise take whatever the OS has granted. */
        try {
            for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                if (p.isReadPermission()) return p.getUri();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void initSafIndexFrom(Uri tree) {
        if (tree == null) return;
        safIndex = new SafIndex(getContentResolver());
        index = safIndex;
        treeGranted = true;
    }

    private void exitSingleFileMode() {
        Uri tree = persistedTreeUri();
        if (tree == null) {
            toast(I18n.t(R.string.toast_single_mode));
            return;
        }
        /* Reuse the persisted library; clear the "opened from outside" state so
           the toolbar and status line no longer advertise single-file mode. The
           staged incoming file remains on disk (cache/incoming/<name>) and is
           still reachable via the library's directory listing. */
        initSafIndexFrom(tree);
        singleFileMode = false;
        singleFileName = null;
        loadTree(tree, true);
    }

    private void loadTree(final Uri tree, final boolean reload) {
        if (safIndex == null) {
            /* Open-with mode has no SAF tree yet. Reconstruct the index from
               the persisted tree permission; if none exists (first run), tell
               the user the exit path is to relaunch the app from the icon. */
            Uri persisted = persistedTreeUri();
            if (persisted != null) {
                initSafIndexFrom(persisted);
            } else {
                toast(I18n.t(R.string.toast_single_mode));
                return;
            }
        }
        if (singleFileMode) {
            singleFileMode = false;
            singleFileName = null;
            indexedInfo = I18n.t(R.string.status_open_mode) + "";
        }
        indexedInfo = I18n.t(R.string.status_scanning);
        updateStatus();
        new Thread(new Runnable() {
            public void run() {
                safIndex.rebuild(tree);
                zips.clear();
                final int n = index.size();
                final String lib = index.getLibraryLabel();
                runOnUiThread(new Runnable() {
                    public void run() {
                        resetBackStage();
                        int pdfs = index.getPdfCount();
                        libraryInfo = lib.length() > 0 ? I18n.t(R.string.status_library) + lib + " · " : "";
                        indexedInfo = I18n.t(R.string.status_files) + n
                                + (pdfs > 0 ? I18n.t(R.string.status_pdfs) + pdfs : "");
                        updateStatus();
                        if (n == 0 && pdfs > 0) toast(I18n.t(R.string.toast_pdf_only));
                        else if (n == 0) toast(I18n.t(R.string.toast_dir_empty));
                        stopReading();
                        /* v1.3.0: restore the last page only after the index has
                           been rebuilt, and only if that file is still in the
                           chosen folder (a swapped TF card must not 404). */
                        if (pendingRestore != null) {
                            String want = pendingRestore;
                            pendingRestore = null;
                            int cut = want.indexOf('#'); if (cut >= 0) want = want.substring(0, cut);
                            cut = want.indexOf('?');     if (cut >= 0) want = want.substring(0, cut);
                            /* Ask the index directly as well as comparing strings:
                               an older build may have saved an encoded path or a
                               fragment, and restoring it produced a 404 page. */
                            boolean exists = index.resolve(DocUtil.decode(want)) != null;
                            if (!exists) {
                                for (String f : index.getHtmlFiles()) {
                                    String enc = DocUtil.encodePath(f);
                                    if (enc.equals(want) || want.startsWith(enc + "/")) { exists = true; break; }
                                }
                            }
                            if (exists) {
                                web.loadUrl(baseUrl + want);
                                toast(I18n.t(R.string.toast_back_to_last));
                            } else {
                                web.loadUrl(baseUrl);
                                toast(I18n.t(R.string.toast_last_gone));
                            }
                        } else if (reload || web.getUrl() == null) web.loadUrl(baseUrl);
                        else web.reload();
                    }
                });
            }
        }, "tf-index").start();
    }

    /** v1.3.0: instant filename filter. A TF card can hold hundreds of files;
        the old plain setItems() list made them impossible to find. */
    private void showChapterList() {
        final List<String> files = index.getHtmlFiles();
        if (files.isEmpty()) {
            /* A card containing only PDFs would otherwise look empty. */
            if (index.getPdfCount() > 0) showPdfHint();
            else toast(I18n.t(R.string.toast_no_readable));
            return;
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        /* v1.3.2: PDF is deliberately unsupported, but a user who puts PDFs
           on the TF card must be told what to do instead of seeing nothing. */
        int pdfs = index.getPdfCount();
        if (pdfs > 0) {
            TextView hint = new TextView(this);
            hint.setText(I18n.t(R.string.toast_pdf_found) + pdfs + I18n.t(R.string.toast_pdf_tail));
            hint.setTextColor(0xFF7A5200);
            hint.setBackgroundColor(0xFFFFF2D2);
            hint.setTextSize(13);
            hint.setPadding(14, 10, 14, 10);
            hint.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showPdfHint(); }
            });
            box.addView(hint, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        final EditText filter = new EditText(this);
        filter.setHint(I18n.t(R.string.hint_filter));
        filter.setSingleLine(true);
        box.addView(filter, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int h = (int) (320 * getResources().getDisplayMetrics().density);
        final ListView list = new ListView(this);
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));

        final List<String> shown = new ArrayList<String>(files);
        final ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, shown);
        list.setAdapter(adapter);
        filter.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim().toLowerCase(java.util.Locale.ROOT);
                shown.clear();
                for (String f : files) {
                    if (q.length() == 0 || f.toLowerCase(java.util.Locale.ROOT).contains(q)) shown.add(f);
                }
                adapter.notifyDataSetChanged();
            }
        });

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.dlg_choose_page) + files.size() + I18n.t(R.string.dlg_pages_tail))
                .setView(box)
                .setNegativeButton(I18n.t(R.string.dlg_close), null)
                .show();
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View v, int pos, long id) {
                dlg.dismiss();
                if (pos < 0 || pos >= shown.size()) return;
                stopReading();
                resetBackStage();
                web.loadUrl(baseUrl + DocUtil.encodePath(shown.get(pos)));
            }
        });
    }

    /** v1.3.2: offline, link-free guidance. PDF is fixed-layout and would lose
        every DOM-based feature of this reader, so explain how to convert it
        instead of silently ignoring the file. */
    private void showPdfHint() {
        String msg =
            "本阅读器以网页方式原样打开 HTML / EPUB / Word / 文本，才能支持点读、朗读、字号与背景调节。"
          + "PDF 是固定版式文件，暂不直接打开。\n\n"
          + "请先在电脑上把 PDF 转成下面任一格式，再拷回 TF 卡：\n\n"
          + "1. EPUB 或 DOCX（推荐）\n"
          + "   用 Calibre（免费软件）打开 PDF，选「转换书籍」，输出 EPUB / DOCX。\n\n"
          + "2. DOCX\n"
          + "   用 Word 或 WPS 直接打开 PDF，再另存为 .docx。文字版 PDF 效果较好。\n\n"
          + "3. HTML\n"
          + "   用 pdftohtml（Poppler 命令行工具）转换，表格与图片保留较好。\n\n"
          + "注意：\n"
          + "· 扫描版（整页是图片）的 PDF 转出来仍是图片，需先做 OCR；本阅读器不带 OCR。\n"
          + "· 转换质量取决于原文件，排版复杂的建议先试 HTML。\n"
          + "· 转好的文件放进已授权的读物文件夹，点「目录」就能看到。\n"
          + "· 只是偶尔看一次，用手机上其他 PDF 阅读器打开即可，不必转换。";
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.dlg_pdf_title))
                .setMessage(msg)
                .setPositiveButton(I18n.t(R.string.dlg_got_it), null)
                .show();
    }

    private void rememberPage(String url) {
        if (url == null || baseUrl == null || !url.startsWith(baseUrl)) return;
        String rel = url.substring(baseUrl.length());
        /* v1.3.8: a TOC tap adds #tf-sec-N to the URL. Saving that fragment made
           the next launch try to restore a path that resolves to nothing. */
        int cut = rel.indexOf('#'); if (cut >= 0) rel = rel.substring(0, cut);
        cut = rel.indexOf('?');     if (cut >= 0) rel = rel.substring(0, cut);
        if (rel.length() == 0 || rel.startsWith("__")) return;
        /* v1.3.8: the friendly "not found" page is a 200, so without this check
           its bad path would be remembered as the last book and reopened on
           every launch. EPUB/DOCX chapter paths (book.epub/ch1.xhtml) resolve
           only to their container, so allow those too. */
        String decoded = DocUtil.decode(rel);
        boolean known = index != null && index.resolve(decoded) != null;
        if (!known) {
            int slash = decoded.indexOf('/');
            if (slash > 0 && index != null) {
                known = index.resolve(decoded.substring(0, slash)) != null;
            }
        }
        if (!known) return;
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_LAST, rel).apply();
    }

    private void restartProgressPolling() {
        progressHandler.removeCallbacks(progressTick);
        progressPercent = -1;
        updateStatus();
        progressHandler.postDelayed(progressTick, 400);
    }

    private void pollProgress() {
        if (web != null && !isFinishing()) {
            try {
                web.evaluateJavascript(PROGRESS_JS, new ValueCallback<String>() {
                    public void onReceiveValue(String value) {
                        int p = -1;
                        if (value != null) {
                            try { p = Integer.parseInt(value.replace("\"", "").trim()); }
                            catch (Exception ignored) {}
                        }
                        if (p != progressPercent) { progressPercent = p; updateStatus(); }
                    }
                });
            } catch (Exception ignored) {}
        }
        progressHandler.postDelayed(progressTick, 2000);
    }

    /* 1.6.5 (Song): settings panel. About (version / official account / email)
       moves in here from the standalone about popup, plus the new per-language
       voice pickers (Chinese + English) that drive the TTS bridge's zhVoiceOverride
       / enVoiceOverride. The full about.html remains reachable via a button. */
    private void showSettings() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        ScrollView scv = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int gap = (int) (12 * getResources().getDisplayMetrics().density);
        scv.addView(inner);

        /* ---- Preferences block (first) ---- */
        inner.addView(sectionTitle(I18n.t(R.string.settings_pref_label)));
        /* Default voices: per-language pickers, persisted via TtsBridge.setVoiceFor.
           The reading-bar dropdown still offers a temporary override; these set the
           remembered default. */
        TextView vhint = new TextView(this);
        vhint.setText(I18n.t(R.string.settings_voice_hint));
        vhint.setTextSize(12f);
        inner.addView(vhint);
        inner.addView(voicePickerRow(I18n.t(R.string.settings_voice_zh), "zh"));
        inner.addView(voicePickerRow(I18n.t(R.string.settings_voice_en), "en"));
        /* Background: reuse the existing theme picker dialog. */
        /* 2026-12-12 Song: value 从按钮文字「背景」改为当前背景短名（如「豆绿」），
           点整行仍弹主题选择器。 */
        inner.addView(prefRow(I18n.t(R.string.settings_bg_label),
                themeShort()[themeIdx],
                new Runnable() {
                    public void run() { showThemeDialog(); }
                }));
        /* 2026-12-18 Song: 字体族（默认/衬线/无衬线/等宽），走 CSS 注入，零体积增量。 */
        final String[] FONT_SHORT = {
                I18n.t(R.string.font_default),
                I18n.t(R.string.font_serif),
                I18n.t(R.string.font_sans),
                I18n.t(R.string.font_mono)
        };
        final TextView[] fontVal = new TextView[1];
        inner.addView(prefRow(I18n.t(R.string.settings_fontfamily_label),
                (fontIdx >= 0 && fontIdx < FONT_SHORT.length) ? FONT_SHORT[fontIdx] : FONT_SHORT[0],
                new Runnable() {
                    public void run() { showFontDialog(fontVal[0]); }
                }, fontVal));
        /* 2026-12-18 Song: 简繁切换（自动/简体/繁体），走 JS 文本节点原地替换。 */
        final String[] SCRIPT_SHORT = {
                I18n.t(R.string.script_auto),
                I18n.t(R.string.script_simp),
                I18n.t(R.string.script_trad)
        };
        final TextView[] scriptVal = new TextView[1];
        inner.addView(prefRow(I18n.t(R.string.settings_script_label),
                (frIdx >= 0 && frIdx < SCRIPT_SHORT.length) ? SCRIPT_SHORT[frIdx] : SCRIPT_SHORT[0],
                new Runnable() {
                    public void run() { showScriptDialog(scriptVal[0]); }
                }, scriptVal));
        /* Font size: A+/A- are the toolbar buttons; offer a quick zoom stepper row. */
        inner.addView(prefRow(I18n.t(R.string.settings_font_label),
                I18n.t(R.string.status_zoom) + textZoom,
                new Runnable() {
                    public void run() { changeZoom(15); }
                }));
        /* Speed: persisted via AndroidTts.saveRate; applied at next TTS start.
           2026-12-09 改为下拉选择（用户反馈"点一下切一档，不知道当前是哪档、
           想回到 1.0 还要点好几下"）。语义与原实现一致：AndroidTts.saveRate 存的是
           档位**索引**（0..5），不是倍率值，这里照旧传索引。
           索引表与 assets/tts_bridge.js 的 RATES 必须一致：
             0:0.8× 1:1.0× 2:1.25× 3:1.5× 4:1.75× 5:2.0× 6:3.0×
           2026-12-16 Song: 加 3.0× 档（用户要求，系统语速基础下 2.0× 还嫌慢）。 */
        final String[] RATE_TXT = { "0.8×", "1.0×", "1.25×", "1.5×", "1.75×", "2.0×", "3.0×" };
        LinearLayout rateRow = new LinearLayout(this);
        rateRow.setOrientation(LinearLayout.HORIZONTAL);
        rateRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView rateLab = new TextView(this);
        rateLab.setText(I18n.t(R.string.settings_rate_label));
        rateLab.setPadding(0, (int) (6 * getResources().getDisplayMetrics().density),
                (int) (8 * getResources().getDisplayMetrics().density), 0);
        rateLab.setTextSize(13f);
        /* 2026-12-12 Song: 与音色两行同宽（76dp），三个下拉框左边缘/三角齐平。 */
        rateLab.setMinWidth((int) (76 * getResources().getDisplayMetrics().density));
        rateLab.setMaxWidth((int) (76 * getResources().getDisplayMetrics().density));
        rateLab.setWidth((int) (76 * getResources().getDisplayMetrics().density));
        final Spinner rateSp = new Spinner(this);
        rateSp.setMinimumWidth(0);
        ArrayAdapter<String> rateAd = smallSpinnerAdapter(RATE_TXT);
        rateSp.setAdapter(rateAd);
        /* 先读回已存档位再挂监听，否则 setSelection 会触发一次 change，
           把用户刚存的档位又写回去（无害但会多一次 JS 往返）。 */
        final boolean[] rateReady = { false };
        rateSp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (!rateReady[0]) return;
                try {
                    /* 2026-12-16 Song: 旧代码调 window.AndroidTts.setRate —— TtsBridge 没有
                       这个方法（只有 saveRate/getSavedRate），undefined 被 try 吞掉，JS 的
                       rateIdx 不更新 → 选了新语速当场不生效（OPPO 实测 2.0× 仍按 1.0×念）。
                       改调 tts_bridge.js 暴露的 window.__tfSetRate(idx)：更新 rateIdx、
                       persistRate，正在朗读时 scheduleReplay 重读当前段。 */
                    web.evaluateJavascript(
                        "window.AndroidTts&&window.AndroidTts.saveRate(" + pos + ");" +
                        "try{if(window.__tfSetRate)window.__tfSetRate(" + pos + ");}catch(e){}",
                        null);
                    toast(I18n.t(R.string.settings_rate_label) + " " + RATE_TXT[pos]);
                } catch (Throwable ignored) {}
            }
            public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        rateRow.addView(rateLab, 0);
        /* 2026-12-12 Song: 同音色行——WRAP_CONTENT，三角紧跟档位文字。 */
        rateRow.addView(rateSp, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        inner.addView(rateRow);
        try {
            web.evaluateJavascript(
                "(function(){try{return (window.AndroidTts&&typeof window.AndroidTts.getSavedRate==='function')" +
                "?window.AndroidTts.getSavedRate():5;}catch(e){return 5;}})()",
                new ValueCallback<String>() {
                    public void onReceiveValue(String s) {
                        try {
                            String t2 = (s == null ? "" : s.trim());
                            if (t2.length() >= 2 && t2.startsWith("\"")) t2 = t2.substring(1, t2.length() - 1);
                            int parsed = -1;
                            try { if (t2.length() > 0) parsed = Integer.parseInt(t2); }
                            catch (Throwable pe) { parsed = -1; }
                            /* 2026-12-16 Song: 默认语速档改 2.0×（索引 5）。清数据后
                               getSavedRate() 返回 -1，旧的 Math.max(0,-1)=0 会把面板错显示成
                               0.8×；无效/越界值一律回落到 2.0×，与 tts_bridge.js 的
                               DEFAULT_RATE_IDX 一致。 */
                            final int idx = (parsed < 0 || parsed >= RATE_TXT.length) ? 5 : parsed;
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    try {
                                        rateSp.setSelection(idx);
                                        rateReady[0] = true;   // 回填完成，此后用户改档才落库
                                    } catch (Throwable ignored) {}
                                }
                            });
                        } catch (Throwable e) { rateReady[0] = true; }
                    }
                });
        } catch (Throwable e) { rateReady[0] = true; }

        /* ---- About block (second) ---- */
        inner.addView(sectionTitle(I18n.t(R.string.settings_about_label)));
        inner.addView(aboutLine(I18n.t(R.string.settings_version), versionLabel()));
        inner.addView(aboutLine(I18n.t(R.string.settings_author), I18n.t(R.string.settings_author_name)));
        /* 2026-12-09 新增：博雅小筑网址（可点，点开系统浏览器）。
           用户要求"关于区加博雅小筑"，与 PC 端一致（PC 端是 <a href>）。
           注意：这里是纯 Android 原生 TextView + Intent，不加载任何网页内容，
           不影响"零联网"（只在用户主动点击时才打开外部浏览器）。 */
        TextView siteLink = new TextView(this);
        siteLink.setText(I18n.t(R.string.settings_site) + ": " + SITE_URL);
        siteLink.setPadding(0, (int) (4 * getResources().getDisplayMetrics().density), 0, 0);
        siteLink.setTextSize(13f);
        siteLink.setTextColor(0xFF6B5A2F);
        siteLink.setPaintFlags(siteLink.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        siteLink.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(SITE_URL));
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(it);
                } catch (Throwable e) {
                    // 没有浏览器 / 无网络：只提示，不崩
                    try { toast(SITE_URL); } catch (Throwable ignored) {}
                }
            }
        });
        inner.addView(siteLink);
        /* WeChat official account: name + search hint as plain text (no QR image,
           keeps the APK lean; users search "松朗-博雅小筑" in WeChat).
           2026-12-09：加"点击复制公众号名"，方便用户直接去微信粘贴搜索。 */
        TextView gzhTxt = new TextView(this);
        gzhTxt.setText(I18n.t(R.string.settings_gzh) + ": " + I18n.t(R.string.settings_gzh_name)
                + "（" + I18n.t(R.string.settings_gzh_hint) + "）");
        gzhTxt.setPadding(0, (int) (4 * getResources().getDisplayMetrics().density), 0, 0);
        gzhTxt.setTextSize(13f);
        gzhTxt.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                /* 2026-12-12 Song: 点击拉起微信显示公众号主页（没装微信则落浏览器）。
                   复制名字改到长按，作为拉起失败时的兜底。 */
                try {
                    Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(GZH_URL));
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(it);
                } catch (Throwable e) {
                    try {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                I18n.t(R.string.settings_gzh),
                                I18n.t(R.string.settings_gzh_name)));
                        toast(I18n.t(R.string.settings_gzh_copied));
                    } catch (Throwable ignored) {}
                }
            }
        });
        gzhTxt.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                try {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(
                            I18n.t(R.string.settings_gzh),
                            I18n.t(R.string.settings_gzh_name)));
                    toast(I18n.t(R.string.settings_gzh_copied));
                } catch (Throwable ignored) {}
                return true;
            }
        });
        inner.addView(gzhTxt);
        inner.addView(aboutLine(I18n.t(R.string.settings_email), "boyaware@qq.com"));
        /* Full about page still available. */
        Button fullAbout = new Button(this);
        fullAbout.setText(I18n.t(R.string.btn_about));
        fullAbout.setAllCaps(false);
        fullAbout.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showAbout(); }
        });
        inner.addView(fullAbout);

        new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.settings_title))
                .setView(scv)
                .setPositiveButton(I18n.t(R.string.dlg_close), null)
                .show();
    }

    private TextView sectionTitle(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15f);
        t.setPadding(0, (int) (8 * getResources().getDisplayMetrics().density), 0,
                (int) (4 * getResources().getDisplayMetrics().density));
        t.setTextColor(0xFF6B5A2F);
        return t;
    }

    private View aboutLine(String label, String value) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        TextView a = new TextView(this);
        a.setText(label);
        a.setPadding(0, (int) (2 * getResources().getDisplayMetrics().density),
                (int) (8 * getResources().getDisplayMetrics().density), 0);
        TextView b = new TextView(this);
        b.setText(value);
        l.addView(a, 0);
        l.addView(b, 1);
        return l;
    }

    /** A label + tappable value row. Tapping runs the supplied action (e.g. open
        the theme dialog, nudge font size, cycle the TTS rate). Used for the
        background / font-size / speed preferences in the settings panel. */
    /* 2026-12-12 Song: 设置面板三个下拉框（中文音色/英文音色/语速）字号与 13sp 的 label 统一。
       系统 simple_spinner_item 默认 14-16sp，导致"可选部分"比左侧大一号且基线错开。
       这里用纯代码生成 13sp 的 TextView（不新增 layout 资源，降低 aapt 编译风险），
       getView/getDropDownView 都走它，收起态与展开态字号一致。 */
    private ArrayAdapter<String> smallSpinnerAdapter(final String[] items) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            private TextView mk(int position) {
                TextView v = new TextView(MainActivity.this);
                v.setText(items[position]);
                v.setTextSize(13f);
                v.setTextColor(0xFF3A3226);
                /* 2026-12-12 Song: 音色名可能很长（"Microsoft Xiaoxiao Online
                   (Natural) - Chinese (Mainland)"），不截断会把 Spinner 撑到整行宽，
                   三角被顶到最右边、与文字隔着一大片空白。这里限宽 + 尾部省略号，
                   换行也关掉，保证"名字…▾"紧凑挨在一起。 */
                v.setSingleLine(true);
                v.setEllipsize(android.text.TextUtils.TruncateAt.END);
                v.setMaxWidth((int) (150 * getResources().getDisplayMetrics().density));
                v.setPadding((int) (6 * getResources().getDisplayMetrics().density),
                        (int) (4 * getResources().getDisplayMetrics().density),
                        (int) (6 * getResources().getDisplayMetrics().density),
                        (int) (4 * getResources().getDisplayMetrics().density));
                return v;
            }
            @Override public View getView(int position, View convertView, android.view.ViewGroup parent) {
                return mk(position);
            }
            @Override public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
                return mk(position);
            }
        };
    }

    private View prefRow(final String label, String value, final Runnable action) {
        return prefRow(label, value, action, null);
    }

    /** valueOut 非空时把 value TextView 回填进去，供选择后即时刷新显示用。 */
    private View prefRow(final String label, String value, final Runnable action,
                         final TextView[] valueOut) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(0, (int) (6 * getResources().getDisplayMetrics().density),
                (int) (8 * getResources().getDisplayMetrics().density), 0);
        t.setTextSize(13f);
        /* 2026-12-12 Song: 与音色/语速行同宽（76dp），五行 value 起始位置齐平。 */
        t.setMinWidth((int) (76 * getResources().getDisplayMetrics().density));
        t.setMaxWidth((int) (76 * getResources().getDisplayMetrics().density));
        t.setWidth((int) (76 * getResources().getDisplayMetrics().density));
        TextView val = new TextView(this);
        val.setText(value);
        val.setTextSize(13f);
        val.setTextColor(0xFF6B5A2F);
        if (valueOut != null && valueOut.length > 0) valueOut[0] = val;
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try { action.run(); } catch (Throwable ignored) {}
            }
        });
        row.addView(t, 0);
        row.addView(val, 1);
        return row;
    }

    /** A label + spinner row. The spinner is preloaded from AndroidTts.getVoices()
        (filtered to the requested language) and from the saved per-language pick. */
    private View voicePickerRow(String label, final String lang) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(0, (int) (6 * getResources().getDisplayMetrics().density),
                (int) (8 * getResources().getDisplayMetrics().density), 0);
        t.setTextSize(13f);
        /* 2026-12-12 Song: label 固定宽度，让本行的 spinner 与语速行的 spinner 左边缘对齐，
           下拉三角上下齐平（此前三行 label 长短不一，三角错位）。 */
        t.setMinWidth((int) (76 * getResources().getDisplayMetrics().density));
        t.setMaxWidth((int) (76 * getResources().getDisplayMetrics().density));
        t.setWidth((int) (76 * getResources().getDisplayMetrics().density));
        final Spinner sp = new Spinner(this);
        /* 系统 Spinner 默认最小宽 64dp 左右，会让"自动"这种短词也留白；
           清掉后三角紧贴文字。 */
        sp.setMinimumWidth(0);
        ArrayAdapter<String> adapter = smallSpinnerAdapter(
                new String[] { I18n.t(R.string.settings_voice_auto) });
        sp.setAdapter(adapter);
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                String chosen = (pos == 0) ? "" : String.valueOf(sp.getItemAtPosition(pos));
                try {
                    String js = "window.AndroidTts&&window.AndroidTts.setVoiceFor('" + lang + "','"
                            + chosen.replace("\\", "\\\\").replace("'", "\\'") + "')";
                    web.evaluateJavascript(js, null);
                } catch (Throwable ignored) {}
            }
            public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        /* Fill the voice list + preselect the saved pick. getVoices returns a JSON
           array of {name,lang}; filter to the requested language bucket.
           2026-12-09 修复（用户报"设置里音色下拉是空的"）：旧代码在 for 循环
           **之后**多写了一行 list.push(v[i].name)，此时 i===v.length，v[i] 为
           undefined，抛 TypeError 被外层 catch 吞掉，直接返回 [] —— 音色下拉
           永远是空的。删掉多余那行即可。另外语言过滤放宽为"排除对方语种"，
           与 tts_bridge.js 的 populateVoiceSel 口径一致（lang 为空/带区域码的音色
           不再被漏掉）。 */
        try {
            web.evaluateJavascript(
                "(function(){try{" +
                "var v=(window.AndroidTts&&window.AndroidTts.getVoices)?" +
                "window.AndroidTts.getVoices():[];if(typeof v==='string')v=JSON.parse(v);" +
                /* 2026-12-12 (Song): 与 tts_bridge.js populateVoiceSel 口径统一——
                   旧的"只认 lang 前缀"会把 TTS Server 报成 zh-CN/空的微软英文音色挡在英文行外。
                   改为分级：lang 明确一致→用；lang 空→认名字标记（英文组放行，中文组只收确定的）；
                   lang 明确是别的语种→不套用。 */
                "var hint=/(english|英文|-en-|\\(en\\)|en-us|en_us|en-gb|_en_)/i;" +
                "var list=[];for(var i=0;i<v.length;i++){" +
                "var l=(v[i].lang||'').toLowerCase();var nm=v[i].name||'';if(!nm)continue;" +
                "var want='" + lang + "';" +
                "if(l.indexOf(want)===0){list.push(nm);}" +
                "else if(l===''){if(want==='en'?hint.test(nm):!(/(english|英文|en-us|_en_)/i).test(nm))list.push(nm);}" +
                "}" +
                "return list;}" +
                "catch(e){return [];}})()",
                new ValueCallback<String>() {
                    public void onReceiveValue(String s) {
                        try {
                            org.json.JSONArray arr = new org.json.JSONArray(s == null ? "[]" : s);
                            String[] items = new String[arr.length() + 1];
                            items[0] = I18n.t(R.string.settings_voice_auto);
                            for (int i = 0; i < arr.length(); i++) items[i + 1] = arr.getString(i);
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    ArrayAdapter<String> a2 = smallSpinnerAdapter(items);
                                    sp.setAdapter(a2);
                                    /* Preselect the saved pick for this language by
                                       reading the same SharedPreferences key the TTS
                                       bridge persists (tts_voice_zh / tts_voice_en). */
                                    try {
                                        String saved = getSharedPreferences("tf_reader", MODE_PRIVATE)
                                                .getString("tts_voice_" + lang, "");
                                        int idx = 0;
                                        for (int i = 0; i < items.length; i++) if (items[i].equals(saved)) idx = i;
                                        sp.setSelection(idx);
                                    } catch (Throwable ignored) {}
                                }
                            });
                        } catch (Throwable ignored) {}
                    }
                });
        } catch (Throwable ignored) {}
        row.addView(t, 0);
        /* 2026-12-12 Song: Spinner 收起态必须"包住文字 + 紧随其后的三角"，
           不能吃满整行剩余宽度（那样三角就飘到最右边，与音色名之间空一大片）。
           LinearLayout 横向排列时子 View 默认 width=WRAP_CONTENT 会铺满剩余空间，
           这里显式给 WRAP_CONTENT 的 LayoutParams 并清掉系统最小宽度。 */
        row.addView(sp, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /* v1.3.0: the about page lives in assets/, so it works with no folder
       chosen and no network. External links go to the system, never into the
       reader's own WebView. */
    private void showAbout() {
        String html = new String(readAsset("about.html"),
                java.nio.charset.StandardCharsets.UTF_8);
        html = html.replace("__TF_UI_LANG__", I18n.langCode(this,
                getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_LANG, "")));
        html = html.replace("<div id=\"__tf_sign_body\"></div>",
                "<div id=\"__tf_sign_body\">" + buildSignatureInfo() + "</div>");
        WebView page = new WebView(this);
        page.getSettings().setJavaScriptEnabled(false);
        /* Fallback if a ROM refuses data: URIs: assets are reachable via
           file:///android_asset/ on supported WebViews. */
        page.getSettings().setAllowFileAccess(true);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return openExternal(req.getUrl());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return openExternal(Uri.parse(url));
            }
        });
        /* 2026-12-15 Song: long-press a link in the About page copies its URL
           instead of forcing a browser open (default browsers often inject ads).
           A single tap still opens the link as before. requestFocusNodeHref is
           available since API 9, so the legacy (API 19) build works too. */
        page.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                try {
                    WebView wv = (WebView) v;
                    // requestFocusNodeHref takes a Message, NOT a Handler: the
                    // WebView fills `url` into the Message Bundle and sendToTarget()s
                    // it back to the Handler bound by Message.obtain(handler).
                    android.os.Handler hrefHandler = new android.os.Handler() {
                        @Override public void handleMessage(android.os.Message m) {
                            String url = m.getData() == null ? null : m.getData().getString("url");
                            if (url == null || url.length() == 0) return;
                            try {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                        url, url));
                                toast(I18n.t(R.string.toast_link_copied));
                            } catch (Throwable ignored) {}
                        }
                    };
                    wv.requestFocusNodeHref(hrefHandler.obtainMessage());
                    // Consume the long-press: the About page is display-only and a
                    // text-selection menu would only be noise. Over a non-link the
                    // async callback finds no url and shows nothing.
                    return true;
                } catch (Throwable e) { return false; }
            }
        });
        page.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null);
        int h = (int) (420 * getResources().getDisplayMetrics().density);
        page.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(R.string.btn_about))
                .setView(page)
                .setPositiveButton(I18n.t(R.string.dlg_close), null)
                .show();
    }

    private boolean openExternal(Uri u) {
        if (u == null) return true;
        String scheme = u.getScheme();
        if ("http".equals(scheme) || "https".equals(scheme) || "mailto".equals(scheme)) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, u)); }
            catch (Exception e) { toast(I18n.t(R.string.toast_about_fail)); }
        }
        return true;
    }

    /** Runtime certificate fingerprint: lets a user check that the APK they
        installed is the one we signed (compare with the CI log / release page). */
    private String versionLabel() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return "Boya Reader " + (v == null || v.isEmpty() ? "?" : v);
        } catch (Throwable e) { return "Boya Reader ?"; }
    }

    private String buildSignatureInfo() {
        String ver = "?";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) {}
        String fp = I18n.t(R.string.about_read_fail);
        try {
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = getPackageManager().getPackageInfo(
                        getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = pi.signingInfo.getApkContentsSigners();
            } else {
                PackageInfo pi = getPackageManager().getPackageInfo(
                        getPackageName(), PackageManager.GET_SIGNATURES);
                sigs = pi.signatures;
            }
            if (sigs != null && sigs.length > 0) {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
                StringBuilder sb = new StringBuilder();
                for (byte b : d) sb.append(String.format("%02x", b & 0xff));
                fp = sb.toString();
            }
        } catch (Throwable ignored) {}
        return I18n.t(R.string.about_version) + ver + "</p>"
                + I18n.t(R.string.about_package) + getPackageName() + "</p>"
                + I18n.t(R.string.about_signature)
                + "<code style=\"font-size:11px;word-break:break-all\">" + fp + "</code></p>";
    }

    /* v1.3.5 (user decision D): three presses at most, no matter how deep the
       WebView back stack is.
         1) previous step -- exactly ONE goBack,
         2) library directory -- jump straight there and drop the rest of the
            stack (clearHistory after onPageFinished),
         3) exit.
       stopReading() is a side effect and never consumes a press. */
    private void resetBackStage() { backStage = 0; backStageAt = 0; }

    private boolean isLibraryPage(String u) {
        if (u == null || baseUrl == null || !u.startsWith(baseUrl)) return false;
        String rel = u.substring(baseUrl.length());
        int cut = rel.indexOf('?'); if (cut >= 0) rel = rel.substring(0, cut);
        cut = rel.indexOf('#');     if (cut >= 0) rel = rel.substring(0, cut);
        return rel.length() == 0 || rel.endsWith("/");
    }

    private boolean isLibraryPage() { return web == null ? false : isLibraryPage(web.getUrl()); }

    private void goLibrary() {
        backStage = 2;
        backStageAt = System.currentTimeMillis();
        clearHistoryOnFinish = true;
        if (baseUrl != null) web.loadUrl(baseUrl);
    }

    private void goBackOrHome() {
        stopReading();                     /* side effect, not a step */
        long now = System.currentTimeMillis();
        if (now - backStageAt > BACK_WINDOW_MS) resetBackStage();
        backStageAt = now;
        if (backStage >= 2) { finish(); return; }
        if (backStage == 1) { goLibrary(); return; }
        if (!isLibraryPage() && web.canGoBack()) {
            backStage = 1;
            web.goBack();
        } else {
            /* Already at the library, or nothing to step back to: never make
               the user press into a silent no-op. */
            goLibrary();
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /* v1.3.9: one switch, two surfaces (native toolbar + the bridge button).
       The full-screen black overlay is added to the decor view so it covers
       status line, toolbar and WebView alike -- a REAL black screen, not just
       "allow the system timeout to happen", which is what the old '息屏播放'
       button did and why Song reported "按了息屏开关不息屏". */
    private void setBlackoutMode(boolean on) {
        blackoutMode = on;
        if (btnBlackout != null) btnBlackout.setText(on ? I18n.t(R.string.btn_blackout_on) : I18n.t(R.string.btn_blackout));
        try {
            ViewGroup decor = (ViewGroup) getWindow().getDecorView();
            if (on && blackoutView == null) {
                View v = new View(this);
                v.setBackgroundColor(0xFF000000);
                v.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View x) { setBlackoutMode(false); }
                });
                decor.addView(v, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                blackoutView = v;
                toast(I18n.t(R.string.toast_blackout_on));
            } else if (!on && blackoutView != null) {
                decor.removeView(blackoutView);
                blackoutView = null;
            }
        } catch (Throwable ignored) {}
        holdPlaybackWakeLock(on);
        if (tts != null) tts.setBlackout(on);
        /* Mirror into the bridge button so both controls always agree. */
        safeJs("window.__tfSetBlackout&&window.__tfSetBlackout(" +
               (on ? "true" : "false") + ")");
    }

    private void holdPlaybackWakeLock(boolean on) {
        try {
            if (on) {
                if (playbackWakeLock == null) {
                    android.os.PowerManager pm =
                            (android.os.PowerManager) getSystemService(POWER_SERVICE);
                    playbackWakeLock = pm.newWakeLock(
                            android.os.PowerManager.PARTIAL_WAKE_LOCK,
                            "BoyaReader:background-playback");
                    playbackWakeLock.setReferenceCounted(false);
                }
                if (!playbackWakeLock.isHeld()) playbackWakeLock.acquire();
            } else if (playbackWakeLock != null && playbackWakeLock.isHeld()) {
                playbackWakeLock.release();
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        /* 2026-12-07 self-heal — Song: "装上本来好用，下午演示时朗读按钮整条没了，
           重装后又好了". No code difference between 1.6.0/1.6.1/1.6.2 (tts_bridge.js
           and the dex are byte-identical for the TTS paths), so the loss was a
           false negative at startup, most likely PackageManager not yet reporting
           the TTS service right after the install.

           The startup probe used to be final: one miss hid the read controls for
           the whole process, and the engine never got a second chance. Here we
           give it that second chance whenever the activity comes back to the
           foreground — cheap, silent, and it cannot regress a working device
           because it only ever turns a hidden button back on. */
        if (!ttsAvailable) recheckTts();
    }

    /** Retry engine detection after a startup miss; if it now succeeds, restart
        the activity so it rebuilds with the reading bridge injected.
        The bridge is handed to LocalHttpServer in onCreate (its field is final),
        so a plain page reload would not add the read bar. recreate() is the only
        clean way to redo that wiring — and it re-runs the whole startup path, so
        the restored state matches a normal launch exactly. */
    private void recheckTts() {
        try {
            TtsBridge probe = new TtsBridge(this, web, this);
            if (!probe.isEnginePresent()) { probe.shutdown(); return; }
            probe.shutdown();
            TtsBridge.debugLog("recheckTts: engine recovered on resume, recreating activity");
            ttsNoticeShown = false;
            recreate();
        } catch (Throwable t) {
            TtsBridge.debugLog("recheckTts failed: " + t);
        }
    }

    @Override
    public void onBackPressed() {
        if (blackoutMode) { setBlackoutMode(false); return; }
        goBackOrHome();
    }

    @Override
    protected void onDestroy() {
        progressHandler.removeCallbacks(progressTick);
        if (tts != null) { tts.shutdown(); tts.clearScreenLock(); }
        holdPlaybackWakeLock(false);
        if (server != null) server.stop();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
