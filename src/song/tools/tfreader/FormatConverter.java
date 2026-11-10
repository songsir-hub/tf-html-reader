package song.tools.tfreader;

import android.content.ContentResolver;
import android.net.Uri;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts non-HTML book formats into HTML the WebView can display (and the
 * existing tts_bridge can read aloud). Three families, two mechanisms:
 *
 *   .txt / .md          plain text  -> wrap in <p>s
 *   .docx               ZIP + OOXML -> walk word/document.xml
 *   .epub               ZIP + OPF   -> resolve spine, emit chapter list
 *
 * Deliberately no third-party dependency: java.util.zip plus the platform's
 * XmlPullParser cover all of it. Fidelity is intentionally limited to what
 * matters for reading: paragraphs, headings, bold/italic, inline images.
 */
public class FormatConverter {

    /** Guards against pathological files; a book larger than this is not worth it. */
    private static final int MAX_TEXT_BYTES = 24 * 1024 * 1024;
    private static final int MAX_HTML_BYTES = 32 * 1024 * 1024;
    private static final int MAX_CHAPTERS = 3000;

    private final ContentResolver cr;
    private final ZipIndex zips;

    public FormatConverter(ContentResolver cr, ZipIndex zips) {
        this.cr = cr;
        this.zips = zips;
    }

    /* ===================== capability checks ===================== */

    public static boolean isTxt(String rel) {
        String lc = rel == null ? "" : rel.toLowerCase(Locale.US);
        return lc.endsWith(".txt") || lc.endsWith(".md") || lc.endsWith(".markdown");
    }
    public static boolean isDocx(String rel) {
        return rel != null && rel.toLowerCase(Locale.US).endsWith(".docx");
    }
    public static boolean isEpub(String rel) {
        return rel != null && rel.toLowerCase(Locale.US).endsWith(".epub");
    }
    /** True when this file is rendered by converting it, not by serving it raw. */
    public static boolean convertible(String rel) {
        return isTxt(rel) || isDocx(rel) || isEpub(rel);
    }

    /* ===================== shared page shell ===================== */

    /** The reading shell: neutral, responsive, dark-mode aware, TTS-friendly. */
    private static final String SHELL_CSS =
        "html{-webkit-text-size-adjust:100%}" +
        "body{margin:0;padding:20px 18px 96px;max-width:46em;margin:0 auto;" +
        "background:#faf8f3;color:#23282e;" +
        "font:17px/1.85 system-ui,-apple-system,\"PingFang SC\",\"Microsoft YaHei\",serif;}" +
        "h1,h2,h3,h4,h5{line-height:1.4;margin:1.4em 0 .6em;font-weight:600}" +
        "h1{font-size:1.5em}h2{font-size:1.32em}h3{font-size:1.16em}h4,h5{font-size:1.04em}" +
        "p{margin:0 0 .85em;text-align:justify}" +
        "img{max-width:100%;height:auto;display:block;margin:.9em auto;border-radius:3px}" +
        "blockquote{margin:.9em 0;padding:.3em 0 .3em 1em;border-left:3px solid #cbbf9f;color:#5b5347}" +
        "ul,ol{margin:.6em 0 .9em;padding-left:1.5em}li{margin:.3em 0}" +
        "hr{border:0;border-top:1px solid #ddd4c2;margin:1.6em 0}" +
        ".meta{color:#7a715f;font-size:.82em;margin:0 0 1.4em;padding-bottom:.8em;" +
        "border-bottom:1px solid #e5ddcb}" +
        ".toolist a{display:block;padding:.62em .2em;border-bottom:1px solid #ece6d8;" +
        "color:#2f4a63;text-decoration:none}" +
        ".toolist a:active{background:#f0ebe0}" +
        ".toolist .idx{color:#a4977c;font-size:.86em;margin-right:.5em}" +
        ".warn{background:#fdf3d8;border:1px solid #e0cf9e;border-radius:6px;" +
        "padding:.8em 1em;margin:1em 0;color:#6b5a2f;font-size:.94em}" +
        "@media (prefers-color-scheme:dark){" +
        "body{background:#1b1a17;color:#e2ddd2}" +
        ".meta{color:#9a917f;border-bottom-color:#3a372f}" +
        ".toolist a{color:#8fb3cc;border-bottom-color:#33302a}" +
        ".toolist a:active{background:#252320}" +
        ".warn{background:#332c1c;border-color:#5c4d2a;color:#d9c894}" +
        "blockquote{border-left-color:#5a5240;color:#a8a091}" +
        "hr{border-top-color:#3a372f}}";

    private static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private static String shellHead(String title) {
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">" +
               "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
               "<title>" + escapeHtml(title) + "</title><style>" + SHELL_CSS + "</style></head><body>";
    }
    private static String shellFoot() { return "</body></html>"; }

    /* ===================== plain text ===================== */

    /**
     * Wrap plain text as HTML. Paragraphs are blank-line separated; a line whose
     * content is short and followed by a blank line is treated as a heading when
     * the caller asks for markdown-ish behaviour.
     */
    public byte[] txtToHtml(Uri uri, String rel, String title) {
        byte[] raw = readUri(uri);
        if (raw == null) return null;
        String text = decodeText(raw);
        if (text == null) text = new String(raw);
        if (text.length() > MAX_TEXT_BYTES) text = text.substring(0, MAX_TEXT_BYTES);
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        /* Strip a UTF-8 BOM if the decoder kept it. */
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);

        boolean md = rel != null && (rel.toLowerCase(Locale.US).endsWith(".md")
                                  || rel.toLowerCase(Locale.US).endsWith(".markdown"));
        StringBuilder body = new StringBuilder(text.length() + 256);
        body.append("<h1>").append(escapeHtml(title == null ? "未命名" : title)).append("</h1>");
        body.append("<p class=\"meta\">").append(escapeHtml(rel == null ? "" : rel))
            .append("</p>");

        String[] lines = text.split("\n", -1);
        StringBuilder para = new StringBuilder();
        boolean inCode = false;

        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            String t = ln.trim();

            if (md && t.startsWith("```")) {
                if (inCode) { body.append("</pre>"); inCode = false; }
                else { flushPara(body, para); body.append("<pre style=\"white-space:pre-wrap;background:#f2eee3;")
                        .append("padding:.7em;border-radius:5px;overflow:auto\">"); inCode = true; }
                continue;
            }
            if (inCode) { body.append(escapeHtml(ln)).append('\n'); continue; }

            if (t.length() == 0) { flushPara(body, para); continue; }

            if (md) {
                if (t.startsWith("######") || t.startsWith("#####") || t.startsWith("####")
                 || t.startsWith("###") || t.startsWith("##") || t.startsWith("#")) {
                    int lv = 0;
                    while (lv < t.length() && t.charAt(lv) == '#') lv++;
                    String ht = t.substring(Math.min(lv, t.length())).trim();
                    if (ht.length() > 0) {
                        flushPara(body, para);
                        int h = Math.min(6, Math.max(1, lv));
                        body.append("<h").append(h).append('>')
                            .append(inlineMd(escapeHtml(ht)))
                            .append("</h").append(h).append('>');
                        continue;
                    }
                }
                if (t.equals("---") || t.equals("***") || t.equals("___")) {
                    flushPara(body, para); body.append("<hr>"); continue;
                }
                if (t.startsWith("- ") || t.startsWith("* ") || t.startsWith("+ ")) {
                    flushPara(body, para);
                    body.append("<p style=\"padding-left:1.1em;text-indent:-1.1em\">· ")
                        .append(inlineMd(escapeHtml(t.substring(2))))
                        .append("</p>");
                    continue;
                }
            }
            if (para.length() > 0) para.append(' ');
            para.append(md ? inlineMd(escapeHtml(t)) : escapeHtml(t));
        }
        if (inCode) body.append("</pre>");
        flushPara(body, para);

        String html = shellHead(title) + body + shellFoot();
        return cap(html);
    }

    private static void flushPara(StringBuilder body, StringBuilder para) {
        if (para.length() == 0) return;
        body.append("<p>").append(para).append("</p>");
        para.setLength(0);
    }

    /** Minimal inline markdown: **bold**, *italic*, `code`, [text](url). */
    private static String inlineMd(String s) {
        if (s == null || s.length() == 0) return s;
        String r = s;
        r = r.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
        r = r.replaceAll("(?<!\\*)\\*([^*]+)\\*(?!\\*)", "<em>$1</em>");
        r = r.replaceAll("`([^`]+)`",
                "<code style=\"background:#f2eee3;padding:.1em .3em;border-radius:3px\">$1</code>");
        r = r.replaceAll("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)",
                "<a href=\"$2\">$1</a>");
        return r;
    }

    /* ===================== DOCX ===================== */

    /**
     * Convert a .docx into HTML. Walks word/document.xml: paragraphs become
     * <p>/<h*>, runs carry bold/italic, and w:drawing references are resolved
     * against word/media/ so inline pictures render.
     *
     * Two phases on purpose: the streaming parser collects finished blocks into a
     * list, then the HTML is emitted in one pass. Building tags incrementally while
     * the XML parser is mid-stream is what makes this kind of converter fragile.
     */
    public byte[] docxToHtml(ZipIndex.Container c, String title) {
        if (c == null) return null;
        String docPath = zips.firstPresent(c, "word/document.xml");
        if (docPath == null) return null;
        byte[] xml = zips.readEntry(c, docPath);
        if (xml == null) return null;

        Map<String, String> rels = readDocxRels(c, docPath);

        StringBuilder body = new StringBuilder(8192);
        body.append("<h1>").append(escapeHtml(title == null ? "未命名" : title)).append("</h1>");
        body.append("<p class=\"meta\">Word 文档 · ")
            .append(escapeHtml(c.mount)).append("</p>");

        XmlPullParser p = newParser(xml);
        if (p == null) {
            body.append("<div class=\"warn\">这个文件无法解析。若它是旧版 .doc 格式，")
                .append("请用 Word/WPS 另存为 .docx 后再打开。</div>");
            return cap(shellHead(title) + body + shellFoot());
        }

        List<String> blocks = new ArrayList<String>();
        int headingLevel = 0;
        boolean bold = false, italic = false, underline = false;
        StringBuilder inline = new StringBuilder();
        StringBuilder images = new StringBuilder();
        boolean inText = false;
        int listDepth = 0;
        boolean inNumList = false;

        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                String name = p.getName();
                if (ev == XmlPullParser.START_TAG) {
                    if ("p".equals(name)) {
                        inline.setLength(0);
                        images.setLength(0);
                        headingLevel = 0;
                        bold = italic = underline = false;
                    } else if ("pStyle".equals(name) || "outlineLvl".equals(name)) {
                        String v = attr(p, "val");
                        if (v != null) {
                            String lv = v.toLowerCase(Locale.US).trim();
                            if (lv.startsWith("heading")) {
                                String num = lv.substring(7).trim();
                                if (num.length() == 0) headingLevel = 1;
                                else {
                                    try { headingLevel = Integer.parseInt(num); }
                                    catch (Exception e) { headingLevel = 1; }
                                }
                            } else if ("outlineLvl".equals(name)) {
                                try { headingLevel = Integer.parseInt(lv) + 1; }
                                catch (Exception ignored) {}
                            }
                        }
                    } else if ("b".equals(name) || "bCs".equals(name)) {
                        String v = attr(p, "val");
                        bold = !(v != null && (v.equals("0") || v.equalsIgnoreCase("false")));
                    } else if ("i".equals(name) || "iCs".equals(name)) {
                        String v = attr(p, "val");
                        italic = !(v != null && (v.equals("0") || v.equalsIgnoreCase("false")));
                    } else if ("u".equals(name)) {
                        String v = attr(p, "val");
                        underline = !(v != null && v.equalsIgnoreCase("none"));
                    } else if ("numPr".equals(name)) {
                        inNumList = true;
                    } else if ("t".equals(name)) {
                        inText = true;
                    } else if ("tab".equals(name) || "br".equals(name) || "cr".equals(name)) {
                        inline.append(' ');
                    } else if ("blip".equals(name)) {
                        String embed = attrNs(p, "embed");
                        String media = embed == null ? null : rels.get(embed);
                        if (media != null) {
                            flushInline(inline, bold, italic, underline);
                            images.append("<img src=\"/").append(escapeHtml(encodeUrl(c.mount)))
                                  .append('/').append(escapeHtml(encodeUrl(media)))
                                  .append("\" alt=\"\">");
                        }
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    if (inText) inline.append(p.getText());
                } else if (ev == XmlPullParser.END_TAG) {
                    if ("t".equals(name)) {
                        inText = false;
                    } else if ("p".equals(name)) {
                        flushInline(inline, bold, italic, underline);
                        String text = inline.toString().trim();
                        boolean hasImg = images.length() > 0;
                        if (text.length() > 0 || hasImg) {
                            if (headingLevel >= 1 && headingLevel <= 6) {
                                blocks.add("<h" + headingLevel + ">" + text + "</h" + headingLevel + ">");
                            } else {
                                blocks.add("<p>" + text + "</p>");
                            }
                            if (hasImg) blocks.add(images.toString());
                        }
                        inNumList = false;
                    }
                }
                ev = p.next();
            }
        } catch (Exception ex) {
            /* Keep whatever blocks were completed before the failure. */
        }

        for (int i = 0; i < blocks.size(); i++) body.append(blocks.get(i));
        if (blocks.isEmpty()) {
            body.append("<div class=\"warn\">这个 Word 文档里没有读到文字内容。</div>");
        }
        return cap(shellHead(title) + body + shellFoot());
    }

    /** Wrap accumulated run text in its inline formatting and append to the block. */
    private static void flushInline(StringBuilder inline, boolean bold,
                                    boolean italic, boolean underline) {
        if (inline.length() == 0) return;
        String piece = escapeHtml(inline.toString().replace('\n', ' '));
        inline.setLength(0);
        if (piece.length() == 0) return;
        if (bold) piece = "<strong>" + piece + "</strong>";
        if (italic) piece = "<em>" + piece + "</em>";
        if (underline) piece = "<u>" + piece + "</u>";
        inline.append(piece);
    }

    /** rId -> inner media path, parsed from word/_rels/document.xml.rels. */
    private Map<String, String> readDocxRels(ZipIndex.Container c, String docPath) {
        Map<String, String> out = new HashMap<String, String>();
        String relPath = null;
        int slash = docPath.lastIndexOf('/');
        if (slash >= 0) {
            relPath = docPath.substring(0, slash) + "/_rels/"
                    + docPath.substring(slash + 1) + ".rels";
        } else {
            relPath = "_rels/" + docPath + ".rels";
        }
        byte[] xml = zips.readEntry(c, relPath);
        if (xml == null) return out;
        XmlPullParser p = newParser(xml);
        if (p == null) return out;
        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "Relationship".equals(p.getName())) {
                    String id = attr(p, "Id");
                    String target = attr(p, "Target");
                    String type = attr(p, "Type");
                    if (id != null && target != null
                        && (type == null || type.toLowerCase(Locale.US).contains("image"))) {
                        String t = target;
                        while (t.startsWith("/")) t = t.substring(1);
                        /* Targets are relative to word/ */
                        String abs = t.startsWith("word/") ? t
                                   : ("word/" + t);
                        String norm = ZipIndex.normalizeInner(abs);
                        if (norm != null) out.put(id, norm);
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
        return out;
    }

    /* ===================== EPUB ===================== */

    /**
     * Convert an .epub into a chapter list page. Resolves
     * META-INF/container.xml -> the .opf -> spine order, so the emitted order is
     * the reading order the book declares (not filesystem order).
     */
    public byte[] epubToHtml(ZipIndex.Container c, String title) {
        if (c == null) return null;
        StringBuilder body = new StringBuilder(4096);
        body.append("<h1>").append(escapeHtml(title == null ? "未命名" : title)).append("</h1>");

        if (zips.isDrmEpub(c)) {
            body.append("<div class=\"warn\">这本书带有 DRM 加密保护（META-INF/encryption.xml），")
                .append("本阅读器无法解密，因此看不到正文。请选用无 DRM 的版本。</div>");
            return cap(shellHead(title) + body + shellFoot());
        }

        String opfPath = epubOpfPath(c);
        if (opfPath == null) {
            body.append("<div class=\"warn\">这本书的结构无法识别（缺少 META-INF/container.xml 或 .opf），")
                .append("可能不是标准 EPUB。</div>");
            return cap(shellHead(title) + body + shellFoot());
        }

        List<String> spine = new ArrayList<String>();
        Map<String, String> titles = new HashMap<String, String>();
        String baseDir = opfPath.lastIndexOf('/') >= 0
                ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
        parseOpf(c, opfPath, spine, titles);

        if (spine.isEmpty()) {
            body.append("<div class=\"warn\">这个 EPUB 没有可读的章节（spine 为空）。</div>");
            return cap(shellHead(title) + body + shellFoot());
        }

        body.append("<p class=\"meta\">共 ").append(spine.size()).append(" 章</p>");
        body.append("<div class=\"toolist\">");
        int shown = 0;
        for (int i = 0; i < spine.size() && shown < MAX_CHAPTERS; i++) {
            String href = spine.get(i);
            String abs = resolveWithin(baseDir, href);
            if (abs == null) continue;
            String real = zips.firstPresent(c, abs);
            if (real == null) continue;
            /* titles are keyed by the normalized absolute path */
            String label = titles.get(abs);
            if (label == null || label.trim().length() == 0) {
                label = "第 " + (shown + 1) + " 章";
            }
            String src = "/" + c.mount + "/" + real;
            body.append("<a href=\"").append(escapeHtml(encodeUrl(src))).append("\">")
                .append("<span class=\"idx\">").append(shown + 1).append("</span>")
                .append(escapeHtml(label.trim()))
                .append("</a>");
            shown++;
        }
        body.append("</div>");
        if (shown == 0) {
            body.append("<div class=\"warn\">章节文件都在容器里找不到，这本书可能已损坏。</div>");
        }
        return cap(shellHead(title) + body + shellFoot());
    }

    /** Follow META-INF/container.xml to the package (.opf) document. */
    private String epubOpfPath(ZipIndex.Container c) {
        byte[] xml = zips.readEntry(c, "META-INF/container.xml");
        if (xml == null) {
            String guess = zips.firstPresent(c, "content.opf", "OEBPS/content.opf",
                                             "OPS/content.opf", "EPUB/content.opf");
            return guess;
        }
        XmlPullParser p = newParser(xml);
        if (p == null) return null;
        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "rootfile".equals(p.getName())) {
                    String fp = attr(p, "full-path");
                    if (fp != null) {
                        String norm = ZipIndex.normalizeInner(fp);
                        if (norm != null) return norm;
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Populate spine order and per-file titles. Spine gives the reading order;
     * titles come from the NCX (EPUB2) or nav document (EPUB3), falling back to
     * the first heading found inside each chapter file.
     */
    private void parseOpf(ZipIndex.Container c, String opfPath,
                          List<String> spine, Map<String, String> titles) {
        byte[] xml = zips.readEntry(c, opfPath);
        if (xml == null) return;
        XmlPullParser p = newParser(xml);
        if (p == null) return;
        Map<String, String> idToHref = new HashMap<String, String>();
        List<String> idOrder = new ArrayList<String>();
        List<String> idrefs = new ArrayList<String>();
        String ncxHref = null, navHref = null;

        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                    String id = attr(p, "id");
                    String href = attr(p, "href");
                    String mt = attr(p, "media-type");
                    String props = attr(p, "properties");
                    if (id != null && href != null) {
                        idToHref.put(id, href);
                        idOrder.add(id);
                    }
                    if (href != null) {
                        if (mt != null && mt.toLowerCase(Locale.US).contains("dtbncx")) {
                            ncxHref = href;
                        }
                        if (props != null && props.toLowerCase(Locale.US).contains("nav")) {
                            navHref = href;
                        }
                    }
                } else if (ev == XmlPullParser.START_TAG && "spine".equals(p.getName())) {
                    String toc = attr(p, "toc");
                    if (toc != null) {
                        String h = idToHref.get(toc);
                        if (h != null) ncxHref = h;
                    }
                } else if (ev == XmlPullParser.START_TAG && "itemref".equals(p.getName())) {
                    String idref = attr(p, "idref");
                    if (idref != null) idrefs.add(idref);
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}

        String baseDir = opfPath.lastIndexOf('/') >= 0
                ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";

        for (int i = 0; i < idrefs.size(); i++) {
            String href = idToHref.get(idrefs.get(i));
            if (href != null) spine.add(href);
        }
        if (spine.isEmpty()) {
            for (int i = 0; i < idOrder.size(); i++) {
                String href = idToHref.get(idOrder.get(i));
                if (href == null) continue;
                String lc = href.toLowerCase(Locale.US);
                if (lc.endsWith(".xhtml") || lc.endsWith(".html") || lc.endsWith(".htm")) {
                    spine.add(href);
                }
            }
        }

        /* Titles: NCX first (EPUB2), then nav (EPUB3). */
        if (ncxHref != null) readNcxTitles(c, resolveWithin(baseDir, ncxHref), baseDir, titles);
        if (titles.isEmpty() && navHref != null) {
            readNavTitles(c, resolveWithin(baseDir, navHref), baseDir, titles);
        }
    }

    /** Parse an NCX navMap into href -> label. */
    private void readNcxTitles(ZipIndex.Container c, String path, String baseDir,
                               Map<String, String> titles) {
        if (path == null) return;
        byte[] xml = zips.readEntry(c, path);
        if (xml == null) return;
        XmlPullParser p = newParser(xml);
        if (p == null) return;
        String curSrc = null;
        StringBuilder label = new StringBuilder();
        boolean inText = false;
        String ncxDir = path.lastIndexOf('/') >= 0
                ? path.substring(0, path.lastIndexOf('/') + 1) : baseDir;
        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                String nm = p.getName();
                if (ev == XmlPullParser.START_TAG) {
                    if ("content".equals(nm)) {
                        curSrc = attr(p, "src");
                        label.setLength(0);
                    } else if ("text".equals(nm)) {
                        inText = true;
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    if (inText && label.length() < 200) label.append(p.getText());
                } else if (ev == XmlPullParser.END_TAG) {
                    if ("text".equals(nm)) {
                        inText = false;
                    } else if ("navPoint".equals(nm)) {
                        if (curSrc != null) {
                            String key = stripFragment(curSrc);
                            String abs = resolveWithin(ncxDir, key);
                            if (abs != null && label.toString().trim().length() > 0) {
                                String k = abs;
                                if (!titles.containsKey(k)) {
                                    titles.put(k, label.toString().trim());
                                }
                            }
                        }
                        curSrc = null;
                        label.setLength(0);
                    }
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
    }

    /** Parse an EPUB3 nav document's TOC into href -> label. */
    private void readNavTitles(ZipIndex.Container c, String path, String baseDir,
                               Map<String, String> titles) {
        if (path == null) return;
        byte[] xml = zips.readEntry(c, path);
        if (xml == null) return;
        XmlPullParser p = newParser(xml);
        if (p == null) return;
        String curHref = null;
        StringBuilder label = new StringBuilder();
        String navDir = path.lastIndexOf('/') >= 0
                ? path.substring(0, path.lastIndexOf('/') + 1) : baseDir;
        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                String nm = p.getName();
                if (ev == XmlPullParser.START_TAG && "a".equals(nm)) {
                    curHref = attr(p, "href");
                    label.setLength(0);
                } else if (ev == XmlPullParser.TEXT) {
                    if (curHref != null && label.length() < 200) label.append(p.getText());
                } else if (ev == XmlPullParser.END_TAG && "a".equals(nm)) {
                    if (curHref != null) {
                        String abs = resolveWithin(navDir, curHref);
                        if (abs != null && label.toString().trim().length() > 0
                            && !titles.containsKey(abs)) {
                            titles.put(abs, label.toString().trim());
                        }
                    }
                    curHref = null;
                    label.setLength(0);
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}
    }

    private static String stripFragment(String h) {
        int i = h.indexOf('#');
        return i >= 0 ? h.substring(0, i) : h;
    }

    /**
     * Resolve an href relative to a base directory inside the container, keeping
     * the result inside the container. Returns null when it escapes.
     */
    static String resolveWithin(String baseDir, String href) {
        if (href == null) return null;
        String h = href;
        int hash = h.indexOf('#');
        if (hash >= 0) h = h.substring(0, hash);
        int qm = h.indexOf('?');
        if (qm >= 0) h = h.substring(0, qm);
        h = decodeUrl(h);
        String joined = (h.startsWith("/") ? h.substring(1) : baseDir + h);
        return ZipIndex.normalizeInner(joined);
    }

    /* ===================== utilities ===================== */

    private static XmlPullParser newParser(byte[] data) {
        if (data == null) return null;
        try {
            XmlPullParserFactory f = XmlPullParserFactory.newInstance();
            f.setNamespaceAware(false);
            XmlPullParser p = f.newPullParser();
            p.setInput(new ByteArrayInputStream(data), "UTF-8");
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    /** Attribute by local name, ignoring any namespace prefix. */
    private static String attr(XmlPullParser p, String name) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String an = p.getAttributeName(i);
            if (an != null && an.equals(name)) return p.getAttributeValue(i);
        }
        return null;
    }

    /** Attribute matching by suffix, for namespaced names like r:embed. */
    private static String attrNs(XmlPullParser p, String localName) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String an = p.getAttributeName(i);
            if (an == null) continue;
            if (an.equals(localName) || an.endsWith(":" + localName)) {
                return p.getAttributeValue(i);
            }
        }
        return null;
    }

    private byte[] readUri(Uri uri) {
        if (uri == null) return null;
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
            if (in == null) return null;
            return ZipIndex.drain(in, MAX_TEXT_BYTES);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }

    /**
     * Decode text bytes: honour a BOM, then try strict UTF-8, then GBK. Chinese
     * text saved by Windows tools is very often GBK, and decoding it as UTF-8
     * produces replacement characters rather than an exception, so validity is
     * checked explicitly instead of relying on a thrown exception.
     */
    static String decodeText(byte[] raw) {
        if (raw == null) return null;
        if (raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB
            && (raw[2] & 0xFF) == 0xBF) {
            try { return new String(raw, 3, raw.length - 3, "UTF-8"); } catch (Exception ignored) {}
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
            try { return new String(raw, 2, raw.length - 2, "UTF-16LE"); } catch (Exception ignored) {}
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) {
            try { return new String(raw, 2, raw.length - 2, "UTF-16BE"); } catch (Exception ignored) {}
        }
        try {
            String s = new String(raw, "UTF-8");
            if (s.indexOf('\uFFFD') < 0) return s;
        } catch (Exception ignored) {}
        try { return new String(raw, "GBK"); } catch (Exception ignored) {}
        try { return new String(raw, "UTF-8"); } catch (Exception ignored) {}
        return null;
    }

    private static byte[] cap(String html) {
        if (html == null) return null;
        try {
            byte[] b = html.getBytes("UTF-8");
            if (b.length <= MAX_HTML_BYTES) return b;
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    static String encodeUrl(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == ' ') { b.append("%20"); continue; }
            if (ch == '%') { b.append("%25"); continue; }
            if (ch == '#') { b.append("%23"); continue; }
            if (ch == '?') { b.append("%3F"); continue; }
            if (ch == '&') { b.append("%26"); continue; }
            if (ch > 127) {
                try {
                    byte[] bytes = String.valueOf(ch).getBytes("UTF-8");
                    for (int k = 0; k < bytes.length; k++) {
                        b.append('%').append(String.format("%02X", bytes[k] & 0xFF));
                    }
                } catch (Exception e) { b.append(ch); }
                continue;
            }
            b.append(ch);
        }
        return b.toString();
    }

    static String decodeUrl(String s) {
        if (s == null) return null;
        return SafIndex.decode(s);
    }

    /** Best-effort display title from a filename (drops the extension). */
    public static String titleOf(String rel) {
        if (rel == null) return "未命名";
        String name = rel;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        return name.length() == 0 ? "未命名" : name;
    }
}
