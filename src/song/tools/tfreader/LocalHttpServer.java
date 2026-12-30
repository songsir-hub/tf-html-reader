package song.tools.tfreader;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal loopback HTTP/1.1 server. Every request is served straight from the SAF tree.
 * A real HTTP origin (instead of file:// or an intercepted virtual host) is what makes
 * fetch(), relative assets, CORS/same-origin and audio Range/206 all behave normally.
 */
public class LocalHttpServer {

    private static final byte[] BRIDGE_TAG =
            "<script src=\"/__tts_bridge.js\"></script>".getBytes();

    /** Empty tag for pages that explicitly ship their own player. */
    private static final byte[] NO_TAG = new byte[0];

    /**
     * v1.2.4: EPUB chapter pages are raw XHTML from the book, and most of them
     * have no viewport meta at all. Those were the pages where A+/A- looked
     * dead. Give them the same conditions our own converted pages already have
     * (device-width viewport + no automatic font boosting). Keeping images
     * inside the screen also matters once pages render at device width.
     * Injected BEFORE the page's own <link> stylesheets so author CSS still
     * wins on equal specificity - this is deliberately a gentle baseline.
     */
    private static final byte[] FIT_TAG =
            ("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
             "<style id=\"__tf_fit\">html{-webkit-text-size-adjust:100%}" +
             "img{max-width:100%;height:auto}</style>").getBytes();

    private final ContentResolver cr;
    private final DocIndex index;
    private final ZipIndex zips;
    private final FormatConverter conv;
    private final byte[] bridgeJs;
    /* False when the device has no usable TTS engine. Pages are then served bare
       -- no reading bar, no double-tap handler -- instead of a bar that fails on
       every tap. */
    private final boolean ttsEnabled;
    private final ExecutorService pool = Executors.newFixedThreadPool(6);
    private ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running = true;
    private int port = -1;
    /* On API < 21 the reader auto-locates /Books and serves NCE from a legacy
       ES5 page (index.legacy.html). Prefer that page over index.html so old
       WebViews never receive modern ES6 / CSS-var content. */
    private final boolean legacy = Build.VERSION.SDK_INT < 21;

    public LocalHttpServer(ContentResolver cr, DocIndex index, ZipIndex zips,
                           byte[] bridgeJs) {
        this.cr = cr;
        this.index = index;
        this.zips = zips;
        this.conv = new FormatConverter(cr, zips);
        /* A null bridge means the host found no speech engine: serve pages bare. */
        this.ttsEnabled = bridgeJs != null && bridgeJs.length > 0;
        this.bridgeJs = this.ttsEnabled ? bridgeJs : new byte[0];
    }

    public void start() throws IOException {
        server = new ServerSocket(0, 24, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        acceptThread = new Thread(new Runnable() {
            public void run() { acceptLoop(); }
        }, "tf-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int getPort() { return port; }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                pool.execute(new Runnable() { public void run() { handle(s); } });
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket socket) {
        InputStream in = null;
        OutputStream out = null;
        try {
            socket.setSoTimeout(30000);
            in = new BufferedInputStream(socket.getInputStream());
            out = socket.getOutputStream();

            String line = readLine(in);
            if (line == null || line.length() == 0) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String raw = parts[1];
            int q = raw.indexOf('?');
            if (q >= 0) raw = raw.substring(0, q);

            Map<String, String> headers = new HashMap<String, String>();
            while (true) {
                String h = readLine(in);
                if (h == null || h.length() == 0) break;
                int c = h.indexOf(':');
                if (c > 0) headers.put(h.substring(0, c).trim().toLowerCase(Locale.US),
                        h.substring(c + 1).trim());
            }

            String rel = DocUtil.decode(raw);
            while (rel.startsWith("/")) rel = rel.substring(1);

            /* v1.3.8: some WebViews / ROM file managers percent-encode an
               ALREADY encoded URL a second time. A card full of Chinese names,
               brackets and commas then arrives as %25E4%25B8%25AD... and the
               first open shows a bare 404. Retry one extra decode, but ONLY
               when the result really resolves -- never rewrite a valid path. */
            if (rel.indexOf('%') >= 0 && index.resolve(rel) == null) {
                String again = DocUtil.decode(rel);
                if (!again.equals(rel) &&
                        (index.resolve(again) != null || zips.splitRequest(again) != null)) {
                    rel = again;
                }
            }

            if (rel.equals("__tts_bridge.js")) {
                write(out, method, 200, "OK", "application/javascript; charset=utf-8",
                        bridgeJs, -1, -1, -1, null);
                return;
            }
            if (rel.equals("favicon.ico")) { notFound(out, method); return; }

            /* Service Workers are deliberately disabled: the whole site is already local,
               and a cache-first SW would keep serving stale files after the TF card is updated. */
            String lc = rel.toLowerCase(Locale.US);
            if (lc.endsWith("sw.js") || lc.endsWith("service-worker.js") ||
                    lc.contains("service-worker") || lc.endsWith("sw.min.js")) {
                notFound(out, method);
                return;
            }

            /* Legacy (API < 21): an EXPLICIT /dir/index.html request must also land
               on the ES5 page. The modern page loads <script type="module">, which
               the Android 4.4 WebView silently refuses to execute, so the user sees
               a blank screen. Tapping index.html from the directory listing (or any
               bookmark) bypassed the bare-directory branch below, which is exactly
               how a working legacy card looked "broken" on 4.4. */
            if (legacy && rel.endsWith("/index.html")) {
                String alt = rel.substring(0, rel.length() - "index.html".length())
                        + "index.legacy.html";
                if (index.exists(alt)) rel = alt;
            }

            if (rel.length() == 0 || rel.endsWith("/")) {
                String candidate = rel + "index.html";
                /* Legacy (API < 21): prefer the ES5-transpiled page if present. */
                if (legacy && index.exists(rel + "index.legacy.html")) candidate = rel + "index.legacy.html";
                if (index.exists(candidate)) rel = candidate;
                else { directoryListing(out, method, rel); return; }
            }

            /* --- Container entries: /book.docx/word/media/x.png, /b.epub/OEBPS/c1.xhtml --- */
            String[] split = zips.splitRequest(rel);
            /* 2026-12-16 Song: 升级/重启后恢复上次的「书内页」URL（b.epub/OEBPS/x.xhtml）
               时容器还没 mount —— mount 只在「请求书文件本身」的分支发生 —— 于是
               splitRequest 返回 null，兜底友好 404「没找到这个页面」，用户每次升级都
               要重开书库才恢复（华为 chap_02、OPPO A-11 两次现场均如此）。这里按第一个
               '/' 前的前缀找到容器文件，自动 mount 后再试一次 splitRequest。 */
            if (split == null) {
                int cut = rel.indexOf('/');
                if (cut > 0) {
                    String head = rel.substring(0, cut);
                    if (ZipIndex.isContainer(head) && zips.get(head) == null) {
                        Uri hu = index.resolve(head);
                        if (hu != null) {
                            try { zips.mount(head, hu); } catch (Throwable ignored) {}
                            split = zips.splitRequest(rel);
                        }
                    }
                }
            }
            if (split != null) {
                ZipIndex.Container c = zips.get(split[0]);
                if (c == null) { notFound(out, method); return; }
                byte[] data = zips.readEntry(c, split[1]);
                if (data == null) { notFound(out, method); return; }
                String mime = DocUtil.mimeOf(split[1]);
                /* Some EPUBs name their chapters .xml (or give them no known
                   suffix) even though the bytes are XHTML. Serving those as
                   application/xml makes the WebView show an XML tree instead of
                   the book, which reads as "this EPUB won't open". */
                boolean isHtml = mime.equals("text/html") || looksLikeHtml(data);
                if (isHtml) {
                    String charset = detectCharset(data);
                    byte[] page = injectBridge(data);
                    String nav = conv.chapterNav(split[0], split[1]);
                    if (nav != null) {
                        try {
                            page = injectBeforeBodyEnd(page, nav.getBytes("UTF-8"));
                        } catch (Exception ignored) {}
                    }
                    write(out, method, 200, "OK", "text/html; charset=" + charset,
                            page, -1, -1, -1, null);
                } else {
                    write(out, method, 200, "OK", withCharset(mime),
                            data, -1, -1, -1, null);
                }
                return;
            }

            /* --- Book formats that must be converted before display ---
               Only a path that IS a container file converts; a request for
               something INSIDE a container was already handled above by
               zips.splitRequest(), so a plain suffix test is safe here. */
            String lcRel = rel.toLowerCase(Locale.US);
            boolean isContainerFile = ZipIndex.isContainer(rel)
                    && !lcRel.endsWith(".zip");
            /* Guard: a nested path like "a.docx/word/x.xml" ends in .xml, but a
               path like "a.docx/word/media/pic.docx" would end in .docx while
               being an ENTRY. Such a request resolves to no SAF file anyway, so
               requiring a real indexed file removes the ambiguity entirely. */
            if (isContainerFile && index.resolve(rel) == null) isContainerFile = false;

            if (FormatConverter.convertible(rel) || isContainerFile) {
                Uri fu = index.resolve(rel);
                if (fu == null) { friendlyNotFound(out, method, rel); return; }
                String title = FormatConverter.titleOf(rel);
                byte[] page = null;
                if (FormatConverter.isTxt(rel)) {
                    page = conv.txtToHtml(fu, rel, title);
                } else {
                    ZipIndex.Container c = zips.get(rel);
                    if (c == null) c = zips.mount(rel, fu);
                    if (c == null) {
                        String bad = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
                            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
                            "<style>body{margin:0;padding:24px;font:16px/1.8 system-ui," +
                            "\"PingFang SC\",\"Microsoft YaHei\",sans-serif;color:#333;background:#faf8f3}" +
                            "</style></head><body><h3>" + escapeHtml(title) + "</h3>" +
                            "<p>" + I18n.t(R.string.web_unreadable) +
                            (FormatConverter.isEpub(rel) ? "EPUB" : "DOCX") +
                            I18n.t(R.string.web_damaged) + "</p>" +
                            "<p style=\"color:#888;font-size:14px\">" +
                            I18n.t(R.string.web_old_doc) + "</p></body></html>";
                        write(out, method, 200, "OK", "text/html; charset=utf-8",
                                bad.getBytes("UTF-8"), -1, -1, -1, null);
                        return;
                    }
                    if (FormatConverter.isEpub(rel)) {
                        /* Single-chapter EPUB (spine has exactly one readable
                           chapter): skip the chapter list page and open the
                           chapter directly, the same way a book-inner page is
                           rendered (XHTML + reading bridge + chapter nav). A
                           one-line list adds nothing. Multi-chapter EPUBs keep
                           the list page unchanged. */
                        String single = conv.epubSingleChapter(c);
                        if (single != null) {
                            byte[] data = zips.readEntry(c, single);
                            if (data != null && (DocUtil.mimeOf(single).equals("text/html")
                                    || looksLikeHtml(data))) {
                                String charset = detectCharset(data);
                                byte[] singlePage = injectBridge(data);
                                String nav = conv.chapterNav(rel, single);
                                if (nav != null) {
                                    try {
                                        singlePage = injectBeforeBodyEnd(singlePage, nav.getBytes("UTF-8"));
                                    } catch (Exception ignored) {}
                                }
                                write(out, method, 200, "OK", "text/html; charset=" + charset,
                                        singlePage, -1, -1, -1, null);
                                return;
                            }
                        }
                        page = conv.epubToHtml(c, title);
                    } else {
                        page = conv.docxToHtml(c, title);
                    }
                }
                if (page == null) { friendlyNotFound(out, method, rel); return; }
                /* Converted Word/TXT pages need the reading bridge too, otherwise
                   the toolbar's 朗读 / EN buttons have nothing to call. The EPUB
                   table of contents is deliberately left bare (reading a whole
                   chapter list aloud is noise); chapter pages get the bridge from
                   the container branch above. */
                if (!FormatConverter.isEpub(rel)) page = injectBridge(page);
                write(out, method, 200, "OK", "text/html; charset=utf-8",
                        page, -1, -1, -1, null);
                return;
            }

            Uri u = index.resolve(rel);
            if (u == null && (rel.endsWith("index.html") || rel.endsWith("index.htm"))) {
                String dir = rel.substring(0, rel.lastIndexOf('/') + 1);
                directoryListing(out, method, dir);
                return;
            }
            if (u == null) { friendlyNotFound(out, method, rel); return; }

            String mime = DocUtil.mimeOf(rel);
            boolean isHtml = mime.equals("text/html");

            if (isHtml) {
                byte[] body = readAll(u);
                if (body == null) { friendlyNotFound(out, method, rel); return; }
                String charset = detectCharset(body);
                byte[] injected = injectBridge(body);
                String ct = "text/html; charset=" + charset;
                write(out, method, 200, "OK", ct, injected, -1, -1, -1, null);
                return;
            }

            long total = lengthOf(u);
            if (total < 0) {
                byte[] body = readAll(u);
                if (body == null) { notFound(out, method); return; }
                String ct = withCharset(mime);
                write(out, method, 200, "OK", ct, body, -1, -1, -1, null);
                return;
            }

            long start = 0, end = total - 1;
            boolean partial = false;
            String range = headers.get("range");
            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring(6).split(",")[0].trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    try {
                        String a = spec.substring(0, dash).trim();
                        String b = spec.substring(dash + 1).trim();
                        if (a.length() == 0 && b.length() > 0) {
                            long suffix = Long.parseLong(b);
                            start = Math.max(0, total - suffix);
                            end = total - 1;
                        } else {
                            if (a.length() > 0) start = Long.parseLong(a);
                            if (b.length() > 0) end = Long.parseLong(b);
                        }
                        partial = true;
                    } catch (Exception ignored) { partial = false; start = 0; end = total - 1; }
                }
            }
            if (start < 0) start = 0;
            if (end >= total) end = total - 1;
            if (start > end || start >= total) {
                Map<String, String> h = new HashMap<String, String>();
                h.put("Content-Range", "bytes */" + total);
                write(out, method, 416, "Range Not Satisfiable", "text/plain",
                        new byte[0], 0, 0, total, h);
                return;
            }

            long count = partial ? (end - start + 1) : total;
            InputStream data = cr.openInputStream(u);
            if (data == null) { notFound(out, method); return; }
            if (start > 0) skipFully(data, start);
            InputStream bounded = new LimitedInputStream(data, count);
            Map<String, String> extra = new HashMap<String, String>();
            if (partial) extra.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
            writeStream(out, method, partial ? 206 : 200,
                    partial ? "Partial Content" : "OK", withCharset(mime),
                    bounded, count, partial ? start : -1, partial ? end : -1, total, extra);
        } catch (Exception e) {
            android.util.Log.e("LocalHttpServer", "request handling failed", e);
        } finally {
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
            if (out != null) { try { out.flush(); } catch (Exception ignored) {} }
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void notFound(OutputStream out, String method) throws IOException {
        write(out, method, 404, "Not Found", "text/plain; charset=utf-8",
                "404 Not Found".getBytes("UTF-8"), -1, -1, -1, null);
    }

    /* v1.3.8: a MAIN-DOCUMENT miss must never leave a bare "404 Not Found" on
       a phone screen. Sub-resources (favicon, sw.js, missing images) keep the
       real 404. The requested path is shown verbatim, so one screenshot tells
       us whether it was a double-encoded name, a swapped TF card or a stale
       directory grant -- no more guessing from "first open shows 404". */
    private void friendlyNotFound(OutputStream out, String method, String rel)
            throws IOException {
        String shown = (rel == null || rel.length() == 0) ? "/" : rel;
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<title>" + I18n.t(R.string.web_not_found) + "</title><style>")
          .append("body{font:16px/1.8 system-ui,sans-serif;padding:22px;background:#faf8f4;color:#2b3440}")
          .append("h1{font-size:20px}code{background:#eee9dd;padding:2px 5px;word-break:break-all}")
          .append("a{color:#1a5c8a;text-decoration:none}p{color:#555}</style></head>")
          .append("<body data-tf-dir=\"1\"><h1>" + I18n.t(R.string.web_not_found) + "</h1>")
          .append("<p>" + I18n.t(R.string.web_request_path) + "<code>").append(escapeHtml(shown)).append("</code></p>")
          .append("<p>" + I18n.t(R.string.web_not_found_tip) + "</p>")
          .append("<p><a href=\"/\">" + I18n.t(R.string.web_back_library) +
                  "</a>　·　" + I18n.t(R.string.web_pick_again) + "</p>")
          .append("</body></html>");
        write(out, method, 200, "OK", "text/html; charset=utf-8",
                sb.toString().getBytes("UTF-8"), -1, -1, -1, null);
    }

    private void directoryListing(OutputStream out, String method, String dir) throws IOException {
        List<String> all = index.getHtmlFiles();
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<title>" + I18n.t(R.string.web_tf_dir) + "</title><style>")
          .append("body{font:16px/1.8 system-ui,sans-serif;padding:18px;background:#faf8f4;color:#222}")
          .append("h1{font-size:20px}li{margin:8px 0}a{color:#1a5c8a;text-decoration:none}")
          .append("p{color:#666;font-size:14px}</style></head><body data-tf-dir=\"1\">")
          .append("<h1>TF 卡 / ").append(escapeHtml(dir.length() == 0 ? "/" : dir)).append("</h1>");
        if (all.isEmpty()) {
            sb.append("<p>" + I18n.t(R.string.web_no_files) + "</p>");
        } else {
            sb.append("<p>" + I18n.t(R.string.web_count_prefix)).append(all.size()).append(I18n.t(R.string.web_pages) + "</p><ul>");
            for (String rel : all) {
                if (dir.length() > 0 && !rel.startsWith(dir)) continue;
                /* Legacy: hide the modern index.html when an ES5 twin exists -- it
                   cannot run on an old WebView and only invites a mis-tap. */
                if (legacy && rel.endsWith("/index.html")
                        && index.exists(rel.substring(0, rel.length() - "index.html".length())
                                        + "index.legacy.html")) continue;
                sb.append("<li><a href=\"/").append(DocUtil.encodePath(rel))
                  .append("\">").append(escapeHtml(rel)).append("</a></li>");
            }
            sb.append("</ul>");
        }
        sb.append("</body></html>");
        byte[] body = injectBridge(sb.toString().getBytes("UTF-8"));
        write(out, method, 200, "OK", "text/html; charset=utf-8", body, -1, -1, -1, null);
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String withCharset(String mime) {
        if (mime == null) return "application/octet-stream";
        if (mime.contains("charset")) return mime;
        if (mime.startsWith("text/") || mime.equals("application/javascript") ||
                mime.equals("application/json") || mime.equals("application/xml") ||
                mime.equals("image/svg+xml")) return mime + "; charset=utf-8";
        return mime;
    }

    private static String detectCharset(byte[] b) {
        int n = Math.min(b.length, 2048);
        String head = new String(b, 0, n).toLowerCase(Locale.US);
        int i = head.indexOf("charset");
        if (i >= 0) {
            int eq = head.indexOf('=', i);
            if (eq >= 0 && eq - i < 12) {
                String v = head.substring(eq + 1).trim();
                if (v.startsWith("\"") || v.startsWith("'")) v = v.substring(1);
                StringBuilder cs = new StringBuilder();
                for (int k = 0; k < v.length(); k++) {
                    char c = v.charAt(k);
                    if (Character.isLetterOrDigit(c) || c == '-' || c == '_') cs.append(c);
                    else break;
                }
                if (cs.length() > 0) return cs.toString();
            }
        }
        return "utf-8";
    }

    /** Cheap content sniff for container chapters whose suffix lies about their type. */
    private static boolean looksLikeHtml(byte[] data) {
        if (data == null) return false;
        int n = Math.min(data.length, 1024);
        String head = new String(data, 0, n).toLowerCase(Locale.US);
        return head.contains("<html") || head.contains("<!doctype html")
            || head.contains("<body");
    }

    /** Insert a fragment just before </body> (case-insensitive), or append it. */
    private static byte[] injectBeforeBodyEnd(byte[] html, byte[] fragment) {
        int limit = html.length;
        int at = -1;
        for (int i = 0; i + 6 < limit; i++) {
            if ((html[i] & 0xFF) == '<' && lower(html[i + 1]) == '/' &&
                    lower(html[i + 2]) == 'b' && lower(html[i + 3]) == 'o' &&
                    lower(html[i + 4]) == 'd' && lower(html[i + 5]) == 'y') {
                at = i;
                break;
            }
        }
        if (at < 0) at = limit;
        byte[] out = new byte[html.length + fragment.length];
        System.arraycopy(html, 0, out, 0, at);
        System.arraycopy(fragment, 0, out, at, fragment.length);
        System.arraycopy(html, at, out, at + fragment.length, html.length - at);
        return out;
    }

    /* Instance method (not static): the decision depends on this device's ttsEnabled. */
    private byte[] injectBridge(byte[] html) {
        int limit = Math.min(html.length, 8192);
        int insert = -1;
        for (int i = 0; i + 5 < limit; i++) {
            char c = (char) (html[i] & 0xFF);
            if (c == '<' && (lower(html[i + 1]) == 'h') && lower(html[i + 2]) == 'e' &&
                    lower(html[i + 3]) == 'a' && lower(html[i + 4]) == 'd') {
                for (int j = i + 5; j < limit; j++) {
                    if ((html[j] & 0xFF) == '>') { insert = j + 1; break; }
                }
                break;
            }
        }
        if (insert < 0) {
            for (int i = 0; i + 6 < limit; i++) {
                if ((html[i] & 0xFF) == '<' && lower(html[i + 1]) == 'h' &&
                        lower(html[i + 2]) == 't' && lower(html[i + 3]) == 'm' &&
                        lower(html[i + 4]) == 'l') {
                    for (int j = i + 5; j < limit; j++) {
                        if ((html[j] & 0xFF) == '>') { insert = j + 1; break; }
                    }
                    break;
                }
            }
        }
        if (insert < 0) {
            /* No <head>: insert just before <body> so the script still runs before page JS,
               without putting anything ahead of <!DOCTYPE> (which would force quirks mode). */
            for (int i = 0; i + 5 < limit; i++) {
                if ((html[i] & 0xFF) == '<' && lower(html[i + 1]) == 'b' &&
                        lower(html[i + 2]) == 'o' && lower(html[i + 3]) == 'd' &&
                        lower(html[i + 4]) == 'y') { insert = i; break; }
            }
        }
        if (insert < 0) insert = 0;
        byte[] tag;
        if (hasSelfPlayer(html) || !ttsEnabled) {
            /* Either the page declares its own <audio> player + speed control, or
               this device has no speech engine at all. Never serve the reading
               bridge in that case. Still give a viewport baseline to pages that
               lack one, because text zoom depends on it (v1.2.4). */
            tag = hasViewportMeta(html) ? NO_TAG : FIT_TAG;
        } else {
            tag = hasViewportMeta(html) ? BRIDGE_TAG : concat(FIT_TAG, BRIDGE_TAG);
        }
        byte[] out = new byte[html.length + tag.length];
        System.arraycopy(html, 0, out, 0, insert);
        System.arraycopy(tag, 0, out, insert, tag.length);
        System.arraycopy(html, insert, out, insert + tag.length, html.length - insert);
        return out;
    }

    /** Explicit opt-out declared in the page head:
        <meta name="tf-reader" content="self-player" />
        Checked here, at response-building time, so the bridge script is never
        even served for such pages. JS-level detection is only a fallback. */
    private static boolean hasSelfPlayer(byte[] html) {
        int n = Math.min(html.length, 8192);
        String head = new String(html, 0, n).toLowerCase(Locale.US);
        int p = 0;
        /* Only real <meta> tags count, and the opt-out name and value must be
           inside the SAME tag. A bare keyword match would let body text or a
           script accidentally disable the reader. */
        while ((p = head.indexOf("<meta", p)) >= 0) {
            int e = head.indexOf('>', p);
            if (e < 0) e = head.length();
            String tagText = head.substring(p, e);
            if (tagText.contains("tf-reader") && tagText.contains("self-player")) return true;
            p = e + 1;
        }
        return false;
    }

    /** Count only real <meta ... viewport ...> tags, not the word in a script. */
    private static boolean hasViewportMeta(byte[] html) {
        int n = Math.min(html.length, 8192);
        String head = new String(html, 0, n).toLowerCase(Locale.US);
        int p = 0;
        while ((p = head.indexOf("<meta", p)) >= 0) {
            int e = head.indexOf('>', p);
            if (e < 0) e = head.length();
            if (head.substring(p, e).contains("viewport")) return true;
            p = e + 1;
        }
        return false;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static char lower(byte b) {
        char c = (char) (b & 0xFF);
        return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c;
    }

    private long lengthOf(Uri u) {
        /* Legacy (API < 21) serves file:// Uris produced by FileIndex.
           ContentResolver.openAssetFileDescriptor() reports UNKNOWN_LENGTH for
           the file scheme, which would disable Range/206 -- and NCE audio needs
           Range to seek. Read the length straight off the filesystem instead.
           content:// Uris (the API 21+ SAF path) never enter this branch. */
        try {
            if ("file".equals(u.getScheme())) {
                java.io.File f = new java.io.File(u.getPath());
                return f.isFile() ? f.length() : -1;
            }
        } catch (Throwable ignored) {}
        AssetFileDescriptor afd = null;
        try {
            afd = cr.openAssetFileDescriptor(u, "r");
            return afd == null ? -1 : afd.getLength();
        } catch (Exception e) {
            return -1;
        } finally {
            if (afd != null) { try { afd.close(); } catch (Exception ignored) {} }
        }
    }

    private byte[] readAll(Uri u) {
        InputStream in = null;
        try {
            in = cr.openInputStream(u);
            if (in == null) return null;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            long k = in.skip(left);
            if (k <= 0) {
                if (in.read() < 0) break;
                k = 1;
            }
            left -= k;
        }
    }

    private void write(OutputStream out, String method, int code, String reason, String ct,
                       byte[] body, long start, long end, long total,
                       Map<String, String> extra) throws IOException {
        writeStream(out, method, code, reason, ct,
                new ByteArrayInputStream(body), body.length, start, end, total, extra);
    }

    private void writeStream(OutputStream out, String method, int code, String reason, String ct,
                             InputStream body, long len, long start, long end, long total,
                             Map<String, String> extra) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        h.append("Content-Type: ").append(ct).append("\r\n");
        h.append("Content-Length: ").append(len).append("\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");
        h.append("X-Content-Type-Options: nosniff\r\n");
        h.append("Connection: close\r\n");
        if (extra != null) {
            for (Map.Entry<String, String> e : extra.entrySet()) {
                h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        h.append("\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        if (!method.equals("HEAD")) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = body.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
        try { body.close(); } catch (Exception ignored) {}
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), "ISO-8859-1");
    }

    private static final class LimitedInputStream extends FilterInputStream {
        private long left;
        LimitedInputStream(InputStream in, long n) { super(in); left = n; }
        public int read() throws IOException {
            if (left <= 0) return -1;
            int r = super.read();
            if (r >= 0) left--;
            return r;
        }
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            if (len > left) len = (int) left;
            int r = super.read(b, off, len);
            if (r > 0) left -= r;
            return r;
        }
    }
}
