package song.tools.tfreader;

import android.content.ContentResolver;
import android.net.Uri;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
 *
 * Namespace note: XmlPullParserFactory is used with namespaceAware(false), so
 * getName() returns the raw qualified name ("w:p", "ncx:navPoint") on Android.
 * Every element/attribute comparison therefore goes through localName().
 */
public class FormatConverter {

    /** Guards against pathological files; a book larger than this is not worth it. */
    private static final int MAX_TEXT_BYTES = 24 * 1024 * 1024;
    private static final int MAX_HTML_BYTES = 32 * 1024 * 1024;
    private static final int MAX_CHAPTERS = 3000;

    private final ContentResolver cr;
    private final ZipIndex zips;
    /** mount(lower) -> parsed spine. Ephemeral; invalidated by owner identity. */
    private final Map<String, EpubInfo> epubCache = new HashMap<String, EpubInfo>();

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

    /** The reading shell: neutral, responsive, theme-variable aware, TTS-friendly. */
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
        /* v1.3.3: DOCX table of contents. Theme variables with beige fallbacks,
           same rule as the chapter bar / TTS bar: the App owns the background. */
        ".__tf_toc{margin:.6em 0 1.5em;padding:.5em .9em;" +
        "background:var(--tf-bar-bg,#faf7ef);color:var(--tf-bar-fg,#33485e);" +
        "border-left:3px solid var(--tf-line,#d6cbb2);border-radius:3px}" +
        ".__tf_toc a,.__tf_toc .__tf_toc_item{display:block;padding:.32em .1em;" +
        "color:var(--tf-bar-fg,#33485e);text-decoration:none;line-height:1.55}" +
        ".__tf_toc a{border-bottom:1px solid var(--tf-line,#ece6d8)}" +
        ".__tf_toc a:active{background:var(--tf-accent,#e6d9b8)}" +
        "[id^=tf-sec-]{scroll-margin-top:12px}";
        /* v1.2.5: deliberately no prefers-color-scheme media query. The App
           owns the reading background now; an automatic system-dark override
           would silently fight the chosen theme (especially "原样"). */

    /* v1.2.8: the chapter bar now lives at the BOTTOM (thumb reach). The
       injected TTS bar is also fixed at the bottom with a higher z-index. To keep
       both visible we STACK them: the chapter bar stays at bottom:0, and
       tts_bridge.js shifts the TTS bar up by the chapter bar's height when it
       appears, growing the body's bottom padding to clear both.
       No !important here: this style is injected just before </body>, so it is
       later in source order than SHELL_CSS (bottom:96px) and wins the cascade on
       its own; the bridge then overrides with an inline sum once the TTS bar
       exists. */
    private static final String CHAPNAV_CSS =
        "#__tf_chapnav{position:fixed;left:0;right:0;bottom:0;z-index:2147483000;" +
        "display:flex;gap:1px;background:var(--tf-line,#d6cbb2);border-top:1px solid var(--tf-line,#bdb096);" +
        "font:15px/1.25 system-ui,-apple-system,\"PingFang SC\",\"Microsoft YaHei\",sans-serif;" +
        "box-shadow:0 -2px 9px rgba(0,0,0,.12);padding-bottom:env(safe-area-inset-bottom)}" +
        "#__tf_chapnav a{flex:1;min-width:0;text-align:center;padding:12px 3px;" +
        "color:var(--tf-bar-fg,#33485e);text-decoration:none;background:var(--tf-bar-bg,#faf7ef);" +
        "white-space:nowrap;overflow:hidden;text-overflow:ellipsis}" +
        "#__tf_chapnav a:active{background:var(--tf-accent,#e6d9b8)}" +
        "#__tf_chapnav a.__dis{color:#a99f8b;pointer-events:none}" +
        "html{scroll-padding-bottom:58px}body{padding-bottom:58px}";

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
    private static String warn(String s) {
        return "<div class=\"warn\">" + s + "</div>";
    }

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
        body.append("<h1>").append(escapeHtml(title == null ? I18n.t(R.string.fmt_untitled) : title)).append("</h1>");
        body.append("<p class=\"meta\">").append(escapeHtml(rel == null ? "" : rel))
            .append("</p>");

        String[] lines = text.split("\n", -1);
        StringBuilder para = new StringBuilder();
        boolean inCode = false;

        /* 2026-12-18 智能分章：先一趟预扫描，识别所有「章节标题行」。
           命中 ≥2 个才启用分章（单章没有目录意义，避免误伤）；章节行升级为
           带锚点的 <h2>，文首生成可点目录（复用 __tf_toc 样式 + TTS 桥 toc 点击）。 */
        boolean chaptersOn = !md && detectTxtChapters(lines);
        java.util.List<String> tocTitles = new java.util.ArrayList<String>();
        java.util.List<String> tocAnchors = new java.util.ArrayList<String>();
        int chapSeq = 0;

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

            /* 章节标题行：flush 当前段，输出带锚点的 <h2>，并记入目录。 */
            if (chaptersOn && !md && isTxtChapterLine(t)) {
                flushPara(body, para);
                chapSeq++;
                String anchor = txtChapterAnchor(chapSeq);
                tocAnchors.add(anchor);
                tocTitles.add(t.length() > 24 ? t.substring(0, 24) + "…" : t);
                body.append("<h2 id=\"").append(anchor)
                    .append("\" style=\"margin-top:1.6em\">")
                    .append(escapeHtml(t)).append("</h2>");
                continue;
            }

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
            if (md) {
                if (para.length() > 0) para.append(' ');
                para.append(inlineMd(escapeHtml(t)));
            } else {
                /* 2026-12-24: TXT 每行一个 <p>。旧版把连续非空行用空格拼成一段，
                   导致中英对照 TXT 被 detectLocale 判成单一语种（不读中文），
                   且整段只有段首能跳过序号。与 EPUB/DOCX 段落粒度对齐。 */
                flushPara(body, para);
                body.append("<p>").append(escapeHtml(t)).append("</p>");
            }
        }
        if (inCode) body.append("</pre>");
        flushPara(body, para);

        /* 分章启用且章节 ≥2：在 <h1> 之后插入可点目录。__tf_toc 样式在
           SHELL_CSS 已定义，TTS 桥的 bindTocClicks() 负责点击跳锚点。 */
        if (chaptersOn && tocAnchors.size() >= 2) {
            StringBuilder toc = new StringBuilder();
            toc.append("<nav class=\"__tf_toc\" data-tf-toc=\"1\">");
            for (int k = 0; k < tocAnchors.size(); k++) {
                toc.append("<a href=\"#").append(tocAnchors.get(k)).append("\">")
                   .append(escapeHtml(tocTitles.get(k))).append("</a>");
            }
            toc.append("</nav>");
            int cut = body.indexOf("</h1>");
            if (cut >= 0) {
                body.insert(cut + "</h1>".length(), toc.toString());
            }
        }

        String html = shellHead(title) + body + shellFoot();
        return cap(html);
    }

    /** 预扫描：判断该 TXT 是否值得分章（命中章节模式 ≥2 次）。 */
    private static boolean detectTxtChapters(String[] linesArr) {
        int hits = 0;
        for (int i = 0; i < linesArr.length; i++) {
            if (isTxtChapterLine(linesArr[i].trim())) {
                hits++;
                if (hits >= 2) return true;
            }
        }
        return false;
    }

    private static void flushPara(StringBuilder body, StringBuilder para) {
        if (para.length() == 0) return;
        body.append("<p>").append(para).append("</p>");
        para.setLength(0);
    }

    /* ===================== 2026-12-18 TXT 智能分章 =====================
       无章节标记的长 TXT 现在被当成「一整页」，没有目录、不能跳章。这里做
       启发式章节识别：命中下列模式的短行升级为带锚点的 <h2 id> 小节标题，
       文首生成一份可点目录（复用 __tf_toc 样式 + TTS 桥的 toc 点击回退）。
       只认「明显是章节」的行，避免误伤正文里的短句：
         - 中文：第X章 / 第X节 / 第X回 / 第X卷 / 第X部分 / 第X幕
         - 英文：Chapter N（含 "chapter 12"）
         - 全角/半角数字、中文数字都接受
       判定「短行」：trim 后 ≤ 30 字，或整行就是「第X…标题」且 ≤ 40 字。 */
    private static final java.util.regex.Pattern TXT_CHAPTER_PATTERNS =
        java.util.regex.Pattern.compile(
            "^(?:第\\s*[0-9一二三四五六七八九十百千两〇零]+\\s*" +
            "(?:章|节|回|卷|部分|幕|编)" +
            "|[Cc]hapter\\s*\\d+|" +
            "第\\s*\\d+\\s*[部卷章节回幕]|" +
            "(?:上|中|下)\\s*册)" +
            "(?:\\s*[:：].*)?$",
            java.util.regex.Pattern.UNICODE_CASE);

    /** 该行的 trim 文本是否像一个章节标题（短 + 命中章节模式）。 */
    private static boolean isTxtChapterLine(String t) {
        if (t == null) return false;
        String s = t.trim();
        if (s.length() < 1 || s.length() > 40) return false;
        /* 去掉行内 Markdown 标记再匹配（md 文件可能写 "## 第一章"）。 */
        String bare = s.replaceFirst("^[#>\\-*\\s]+", "");
        if (TXT_CHAPTER_PATTERNS.matcher(bare).matches()) return true;
        return false;
    }

    /** 生成锚点 id，保证同页内唯一。 */
    private static String txtChapterAnchor(int n) {
        return "tf-txchap-" + n;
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
        body.append("<h1>").append(escapeHtml(title == null ? I18n.t(R.string.fmt_untitled) : title)).append("</h1>");
        body.append("<p class=\"meta\">" + I18n.t(R.string.fmt_docx_meta))
            .append(escapeHtml(c.mount)).append("</p>");

        XmlPullParser p = newParser(xml);
        if (p == null) {
            body.append(warn("这个文件无法解析。若它是旧版 .doc 格式，请用 Word/WPS 另存为 .docx 后再打开。"));
            return cap(shellHead(title) + body + shellFoot());
        }

        /* v1.3.3: collect structured paragraphs first. A Word TOC sits BEFORE
           the headings it points at, so href targets can only be resolved in a
           second pass. Emitting tags while the parser is mid-stream cannot work.
           Besides inline HTML we keep the raw plain text (for matching), the
           pStyle, the hyperlink anchor and the bookmark name. */
        List<DocxPara> paras = new ArrayList<DocxPara>();
        int headingLevel = 0;
        boolean bold = false, italic = false, underline = false;
        StringBuilder inline = new StringBuilder();
        StringBuilder images = new StringBuilder();
        StringBuilder plain = new StringBuilder();
        String style = null, anchor = null, bookmark = null;
        boolean inText = false;
        /* 2026-12-20: docx 表格视觉还原。流式解析中 w:tbl 单独收集为 <table> 块，
           单元格内 w:p 转 <br> 不产生独立段落 → 朗读选择器(p/h/li)收不到 → 整表跳过。 */
        boolean inTable = false;
        StringBuilder tableBuf = null;
        StringBuilder cellBuf = null;
        boolean cellHasText = false;
        int cellColspan = 1;

        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                String name = localName(p.getName());
                if (ev == XmlPullParser.START_TAG) {
                    /* docx 表格：单独收集为 <table> 块，不走普通段落/TOC。2026-12-20
                       单元格文本用 <br> 拼接，不产生 <p> → 朗读选择器收不到 → 整表跳过。 */
                    if ("tbl".equals(name) && !inTable) {
                        inTable = true;
                        tableBuf = new StringBuilder("<table class=\"boya-table\"><tbody>");
                    } else if (inTable && "tr".equals(name)) {
                        tableBuf.append("<tr>");
                    } else if (inTable && "tc".equals(name)) {
                        cellBuf = new StringBuilder();
                        cellHasText = false;
                        cellColspan = 1;
                    } else if (inTable && "gridSpan".equals(name)) {
                        String v = attr(p, "val");
                        if (v != null) {
                            try { int n = Integer.parseInt(v.trim()); if (n > 1) cellColspan = n; }
                            catch (NumberFormatException ignored) {}
                        }
                    } else if ("p".equals(name)) {
                        /* 表格内 p 也要清空 inline（否则单元格间文本累积）；但不重置 heading/style，
                           因为表格段落不参与 TOC。 */
                        inline.setLength(0);
                        images.setLength(0);
                        plain.setLength(0);
                        headingLevel = 0;
                        bold = italic = underline = false;
                        style = anchor = bookmark = null;
                    } else if ("pStyle".equals(name)) {
                        String v = attr(p, "val");
                        if (v != null) {
                            style = v;
                            String lv = v.toLowerCase(Locale.US).trim();
                            if (lv.startsWith("heading")) {
                                String num = lv.substring(7).trim();
                                if (num.length() == 0) headingLevel = 1;
                                else {
                                    try { headingLevel = Integer.parseInt(num); }
                                    catch (Exception e) { headingLevel = 1; }
                                }
                            }
                        }
                    } else if ("outlineLvl".equals(name)) {
                        String v = attr(p, "val");
                        if (v != null) {
                            try { headingLevel = Integer.parseInt(v.trim()) + 1; }
                            catch (Exception ignored) {}
                        }
                    } else if ("hyperlink".equals(name)) {
                        anchor = attr(p, "anchor");
                    } else if ("bookmarkStart".equals(name)) {
                        bookmark = attr(p, "name");
                    } else if ("b".equals(name) || "bCs".equals(name)) {
                        String v = attr(p, "val");
                        bold = !(v != null && (v.equals("0") || v.equalsIgnoreCase("false")));
                    } else if ("i".equals(name) || "iCs".equals(name)) {
                        String v = attr(p, "val");
                        italic = !(v != null && (v.equals("0") || v.equalsIgnoreCase("false")));
                    } else if ("u".equals(name)) {
                        String v = attr(p, "val");
                        underline = !(v != null && v.equalsIgnoreCase("none"));
                    } else if ("t".equals(name)) {
                        inText = true;
                    } else if ("tab".equals(name) || "br".equals(name) || "cr".equals(name)) {
                        inline.append(' ');
                        plain.append(' ');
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
                    if (inText) {
                        String t = p.getText();
                        inline.append(t);
                        plain.append(t);
                        /* 表格内文本只进 inline，flushInline 时统一转义+加粗斜体，避免二次转义 */
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    if ("t".equals(name)) {
                        inText = false;
                    } else if (inTable && "p".equals(name)) {
                        /* 表格内段落：只往单元格加 <br>，不产生 DocxPara */
                        flushInline(inline, bold, italic, underline);
                        String ct = inline.toString().trim();
                        if (ct.length() > 0 && cellBuf != null) {
                            if (cellHasText) cellBuf.append("<br>");
                            cellBuf.append(ct);
                            cellHasText = true;
                        }
                        inline.setLength(0);
                    } else if (inTable && "tc".equals(name)) {
                        tableBuf.append("<td");
                        if (cellColspan > 1) tableBuf.append(" colspan=\"").append(cellColspan).append("\"");
                        tableBuf.append('>');
                        if (cellBuf != null) tableBuf.append(cellBuf);
                        tableBuf.append("</td>");
                        cellBuf = null;
                    } else if (inTable && "tr".equals(name)) {
                        tableBuf.append("</tr>");
                    } else if (inTable && "tbl".equals(name)) {
                        tableBuf.append("</tbody></table>");
                        DocxPara d = new DocxPara();
                        d.html = tableBuf.toString();
                        d.plain = "";
                        d.isTable = true;
                        paras.add(d);
                        inTable = false;
                        tableBuf = null;
                    } else if ("p".equals(name)) {
                        flushInline(inline, bold, italic, underline);
                        String text = inline.toString().trim();
                        boolean hasImg = images.length() > 0;
                        if (text.length() > 0 || hasImg) {
                            DocxPara d = new DocxPara();
                            d.html = text;
                            d.plain = plain.toString();
                            d.style = style;
                            d.anchor = anchor;
                            d.bookmark = bookmark;
                            d.images = images.toString();
                            d.heading = headingLevel;
                            paras.add(d);
                        }
                    }
                }
                ev = p.next();
            }
        } catch (Exception ex) {
            /* Keep whatever paragraphs were completed before the failure. */
        }

        body.append(renderDocxParas(paras));
        if (paras.isEmpty()) {
            body.append(warn("这个 Word 文档里没有读到文字内容。若它是旧版 .doc，请另存为 .docx。"));
        }
        return cap(shellHead(title) + body + shellFoot());
    }

    /** One OOXML paragraph, kept structured until its anchor can be resolved. */
    private static final class DocxPara {
        String html, plain, style, anchor, bookmark, images, id;
        boolean isTable; // 2026-12-20: 表格块，绕过 TOC 三遍处理，直接输出 <table>
        int heading;
    }

    /**
     * v1.3.8, three passes. Pass 1 is the original two-pass logic: bookmarked /
     * styled-heading paragraphs get stable ids. Pass 2 is NEW and fixes a bug
     * found on real WPS documents (see tests/verify_docx_toc.py): those files
     * have NO w:pStyle, NO outlineLvl, NO hyperlink anchor and NO bookmark at
     * all -- headings are just manually bold/centred paragraphs and the TOC is
     * hand-typed short lines. The old code emitted the TOC lines as plain <p>,
     * with no nav, no <a> and no id anywhere, so a tap could never jump.
     * Pass 3 emits real <a href="#id"> links inside a <nav>.
     *
     * A TOC entry that still cannot be resolved becomes an <a> without href,
     * so the bridge's single-tap fallback can try a text match and the TTS
     * collector will never read it aloud.
     */
    private static String renderDocxParas(List<DocxPara> paras) {
        final int n = paras.size();
        boolean[] isToc = new boolean[n];
        String[] target = new String[n];
        Map<String, String> byBookmark = new HashMap<String, String>();
        Map<String, String> byTitle = new HashMap<String, String>();
        int seq = 0;

        for (int i = 0; i < n; i++) isToc[i] = isTocPara(paras.get(i));

        /* ---- pass 1: explicit headings / bookmarks (behaviour unchanged) ---- */
        for (int i = 0; i < n; i++) {
            DocxPara d = paras.get(i);
            if (isToc[i]) continue;
            boolean hasBookmark = d.bookmark != null && d.bookmark.length() > 0;
            boolean isHeading = d.heading >= 1 && d.heading <= 6;
            if (!hasBookmark && !isHeading) continue;
            String id = "tf-sec-" + (++seq);
            d.id = id;
            if (hasBookmark) byBookmark.put(d.bookmark, id);
            String key = tocKey(d.plain);
            if (key.length() >= 2 && !byTitle.containsKey(key)) byTitle.put(key, id);
        }

        /* ---- pass 2: hand-typed TOC blocks ---------------------------------
         * Do NOT cut the block by "consecutive short lines": in real documents
         * the first chapter heading is also a short line and sits immediately
         * after the TOC, so a run-based cut swallowed the heading and produced
         * only 2 links out of 3 (caught by tests/verify_docx_toc.py).
         * Instead resolve EACH short line independently against a later short
         * paragraph, then keep a run of >= 2 whose targets are strictly
         * increasing AND all lie after the whole run. That last condition is
         * what separates the TOC lines from the body headings that follow. */
        int scanLimit = Math.min(n, 60);
        int[] body = new int[scanLimit];
        for (int i = 0; i < scanLimit; i++) {
            body[i] = shortTocLine(paras.get(i).plain)
                    ? findBodyForToc(paras, isToc, i, i) : -1;
        }
        int start = 0;
        while (start < scanLimit) {
            if (body[start] < 0) { start++; continue; }
            int end = start;
            int lastBody = body[start];
            while (end + 1 < scanLimit && body[end + 1] > lastBody) {
                lastBody = body[end + 1];
                end++;
            }
            int run = end - start + 1;
            if (run >= 2 && body[start] > end) {
                for (int k = start; k <= end; k++) {
                    int b = body[k];
                    String id = paras.get(b).id;
                    if (id == null) {
                        id = "tf-sec-" + (++seq);
                        paras.get(b).id = id;
                    }
                    isToc[k] = true;
                    target[k] = id;
                }
            }
            start = end + 1;
        }

        /* ---- pass 3: emit -------------------------------------------------- */
        StringBuilder out = new StringBuilder(8192);
        boolean inToc = false;
        for (int i = 0; i < n; i++) {
            DocxPara d = paras.get(i);
            if (isToc[i]) {
                if (!inToc) {
                    out.append("<nav class=\"__tf_toc\" data-tf-toc=\"1\">");
                    inToc = true;
                }
                String t = target[i];
                if (t == null && d.anchor != null && d.anchor.length() > 0) {
                    t = byBookmark.get(d.anchor);
                }
                if (t == null) t = matchTitle(tocKey(d.plain), byTitle);
                if (t != null) {
                    out.append("<a href=\"#").append(t).append("\">")
                       .append(d.html).append("</a>");
                } else {
                    /* v1.3.4: keep it an <a> even without a target. The TTS
                       bridge excludes <a> from reading, and bindTocClicks()
                       resolves the label to a real heading on a single tap. */
                    out.append("<a class=\"__tf_toc_item\">")
                       .append(d.html).append("</a>");
                }
                if (d.images.length() > 0) out.append(d.images);
                continue;
            }
            if (inToc) { out.append("</nav>"); inToc = false; }
            if (d.isTable) { out.append(d.html); continue; } // 表格：视觉原样，朗读跳过（td 内无 p）
            String tag = (d.heading >= 1 && d.heading <= 6) ? ("h" + d.heading) : "p";
            out.append('<').append(tag);
            if (d.id != null) out.append(" id=\"").append(d.id).append('"');
            out.append('>').append(d.html).append("</").append(tag).append('>');
            if (d.images.length() > 0) out.append(d.images);
        }
        if (inToc) out.append("</nav>");
        return out.toString();
    }

    /** A short, sentence-free line: a plausible TOC entry (or a title line). */
    private static boolean shortTocLine(String plain) {
        if (plain == null) return false;
        String t = tocKey(plain);
        if (t.length() < 2 || t.length() > 40) return false;
        return t.indexOf('。') < 0 && t.indexOf('，') < 0 && t.indexOf('；') < 0
            && t.indexOf('！') < 0 && t.indexOf('？') < 0 && t.indexOf('：') < 0;
    }

    /** First short body paragraph AFTER the TOC run whose text matches the label.
        Long prose is skipped, so a TOC label can never "match" a whole paragraph
        of body text and jump to the wrong place. */
    private static int findBodyForToc(List<DocxPara> paras, boolean[] isToc,
                                      int idx, int after) {
        String key = tocKey(paras.get(idx).plain);
        if (key.length() < 2) return -1;
        for (int j = after + 1; j < paras.size(); j++) {
            if (isToc[j]) continue;
            String h = tocKey(paras.get(j).plain);
            if (h.length() < 2 || h.length() > 40) continue;
            if (Math.abs(h.length() - key.length()) > 6) continue;
            if (h.equals(key)) return j;
            if (key.length() >= 4 && h.length() >= 4 &&
                    (h.startsWith(key) || key.startsWith(h) ||
                     h.contains(key) || key.contains(h))) return j;
        }
        return -1;
    }

    /** Word/WPS TOC paragraphs: TOC1..TOC9 styles, or an internal hyperlink
        that looks like a TOC entry (bookmark + page number / dot leader).
        Purely typed plain-text TOCs without either marker are deliberately left
        alone -- guessing would swallow real body text. */
    private static boolean isTocPara(DocxPara d) {
        String s = d.style == null ? "" : d.style.toLowerCase(Locale.US).trim();
        if (s.startsWith("toc") || s.contains("目录")) return true;
        String a = d.anchor == null ? "" : d.anchor.toLowerCase(Locale.US);
        if (a.length() == 0) return false;
        return a.startsWith("_toc") || looksLikeTocEntry(d.plain);
    }

    private static boolean looksLikeTocEntry(String plain) {
        if (plain == null) return false;
        String t = plain.trim();
        if (t.contains("....") || t.contains("……") || t.contains("···")) return true;
        return t.matches("(?s).*\\s+\\d+\\s*$");
    }

    /** Normalise a TOC label / heading for matching: strip dot leaders and the
        trailing page number, collapse whitespace. */
    private static String tocKey(String s) {
        if (s == null) return "";
        /* U+3000 (ideographic space) is used between Chinese chapter numbers and
           titles in WPS documents; Java's \s does NOT match it, so two labels
           that look identical to a reader used to compare as different keys. */
        String t = s.replace('\u00A0', ' ').replace('\u3000', ' ')
                    .replace('\t', ' ').trim();
        t = t.replaceAll("[.…·]{2,}\\s*\\d*\\s*$", " ");
        t = t.replaceAll("\\s+\\d+\\s*$", " ");
        t = t.replaceAll("[.…·]{2,}", " ");
        t = t.replaceAll("\\s+", " ").trim();
        return t;
    }

    private static String matchTitle(String key, Map<String, String> byTitle) {
        if (key == null || key.length() < 2) return null;
        String exact = byTitle.get(key);
        if (exact != null) return exact;
        String best = null;
        int bestLen = 0;
        for (Map.Entry<String, String> e : byTitle.entrySet()) {
            String h = e.getKey();
            if (h.length() < 2) continue;
            boolean ok = (key.length() >= 4 && h.startsWith(key))
                      || (h.length() >= 4 && key.startsWith(h))
                      || (key.length() >= 6 && h.contains(key));
            if (ok) {
                int score = Math.min(key.length(), h.length());
                if (score > bestLen) { bestLen = score; best = e.getValue(); }
            }
        }
        return best;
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
        String relPath;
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
                if (ev == XmlPullParser.START_TAG && "Relationship".equals(localName(p.getName()))) {
                    String id = attr(p, "Id");
                    String target = attr(p, "Target");
                    String type = attr(p, "Type");
                    if (id != null && target != null
                        && (type == null || type.toLowerCase(Locale.US).contains("image"))) {
                        String t = target;
                        while (t.startsWith("/")) t = t.substring(1);
                        /* Targets are relative to word/ */
                        String abs = t.startsWith("word/") ? t : ("word/" + t);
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

    /** Parsed spine, cached per mounted container so chapter pages can find neighbours. */
    private static final class EpubInfo {
        final ZipIndex.Container owner;
        /** normalized absolute inner paths, in declared reading order */
        final List<String> paths = new ArrayList<String>();
        /** inner path -> chapter label */
        final Map<String, String> titles = new HashMap<String, String>();
        String warning = null;
        EpubInfo(ZipIndex.Container owner) { this.owner = owner; }
    }

    private synchronized EpubInfo epubInfo(ZipIndex.Container c) {
        if (c == null) return null;
        String key = c.mount.toLowerCase(Locale.US);
        EpubInfo info = epubCache.get(key);
        if (info != null && info.owner == c) return info;
        info = buildEpubInfo(c);
        epubCache.put(key, info);
        return info;
    }

    /**
     * Only refuse a book when its CONTENT is actually encrypted. Many EPUBs ship
     * META-INF/encryption.xml for Adobe font obfuscation (#RC) alone: it lists a
     * couple of .ttf fonts while every XHTML chapter stays plain. Treating the
     * mere presence of that file as DRM blocked perfectly readable books that
     * every other reader opens. A non-font CipherReference means real protection.
     */
    private boolean contentEncrypted(ZipIndex.Container c) {
        String enc = zips.firstPresent(c, "META-INF/encryption.xml");
        if (enc == null) return false;                 // nothing declared
        byte[] xml = zips.readEntry(c, enc);
        if (xml == null) return true;                  // declared but unreadable: conservative
        XmlPullParser p = newParser(xml);
        if (p == null) return true;
        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG
                        && "CipherReference".equals(localName(p.getName()))) {
                    for (int i = 0; i < p.getAttributeCount(); i++) {
                        String an = localName(p.getAttributeName(i));
                        if (an == null || !an.equalsIgnoreCase("uri")) continue;
                        String uri = p.getAttributeValue(i);
                        if (uri != null && uri.length() > 0 && !isFontPath(uri)) return true;
                    }
                }
                ev = p.next();
            }
            return false;   // no references, or font obfuscation only -> readable
        } catch (Exception e) {
            return true;
        }
    }

    /** Adobe/IDPF font obfuscation targets font files only; text stays plain. */
    private static boolean isFontPath(String u) {
        String lc = u.toLowerCase(Locale.US);
        int cut = lc.length();
        int h = lc.indexOf('#'); if (h >= 0) cut = h;
        int q = lc.indexOf('?'); if (q >= 0 && q < cut) cut = q;
        String path = lc.substring(0, cut);
        return path.endsWith(".ttf") || path.endsWith(".otf") || path.endsWith(".ttc")
            || path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".eot");
    }

    private EpubInfo buildEpubInfo(ZipIndex.Container c) {
        EpubInfo info = new EpubInfo(c);
        if (contentEncrypted(c)) {
            info.warning = "这本书的正文带有加密保护（encryption.xml 中声明了非字体资源），本阅读器无法解密，因此看不到正文。请选用无 DRM 的版本。";
            return info;
        }
        String opfPath = epubOpfPath(c);
        if (opfPath == null) {
            info.warning = "这本书的结构无法识别（找不到 .opf 清单文件），可能不是标准 EPUB，或压缩包已损坏。";
            return info;
        }
        List<String> spine = new ArrayList<String>();
        Map<String, String> titles = new HashMap<String, String>();
        String baseDir = opfPath.lastIndexOf('/') >= 0
                ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
        parseOpf(c, opfPath, spine, titles);
        if (spine.isEmpty()) {
            info.warning = "这个 EPUB 没有可读的章节（spine 为空）。";
            return info;
        }
        for (int i = 0; i < spine.size(); i++) {
            String abs = resolveWithin(baseDir, spine.get(i));
            if (abs == null) continue;
            String real = zips.firstPresent(c, abs);
            if (real == null) continue;
            info.paths.add(real);
            String label = cleanLabel(titles.get(abs));
            if (label == null) label = cleanLabel(titles.get(real));
            if (label != null) info.titles.put(real, label);
        }
        if (info.paths.isEmpty()) {
            info.warning = "章节文件都在容器里找不到，这本书可能已损坏，或章节路径写法特殊。";
        }
        return info;
    }

    /** Convert an .epub into a chapter list page, in the declared reading order. */
    public byte[] epubToHtml(ZipIndex.Container c, String title) {
        if (c == null) return null;
        StringBuilder body = new StringBuilder(4096);
        body.append("<h1>").append(escapeHtml(title == null ? I18n.t(R.string.fmt_untitled) : title)).append("</h1>");
        EpubInfo info = epubInfo(c);
        if (info.warning != null) {
            body.append(warn(info.warning));
            return cap(shellHead(title) + body + shellFoot());
        }
        body.append("<p class=\"meta\">共 ").append(info.paths.size()).append(" 章 · 点章节进入后可用底部导航连续翻章</p>");
        body.append("<div class=\"toolist\">");
        int shown = 0;
        for (int i = 0; i < info.paths.size() && shown < MAX_CHAPTERS; i++) {
            String real = info.paths.get(i);
            String label = cleanLabel(info.titles.get(real));
            if (label == null) label = I18n.t(R.string.fmt_epub_chapter) + (shown + 1) + I18n.t(R.string.fmt_epub_chapter_tail);
            String src = "/" + c.mount + "/" + real;
            body.append("<a href=\"").append(escapeHtml(encodeUrl(src))).append("\">")
                .append("<span class=\"idx\">").append(shown + 1).append("</span>")
                .append(escapeHtml(label))
                .append("</a>");
            shown++;
        }
        body.append("</div>");
        return cap(shellHead(title) + body + shellFoot());
    }

    /**
     * Returns the inner path of the sole spine chapter when this EPUB has exactly
     * one readable chapter, else null. Callers use this to skip the chapter list
     * page for single-chapter books (a one-line list adds nothing) and open the
     * chapter directly. Multi-chapter books (size != 1) return null and keep the
     * list page unchanged.
     */
    public String epubSingleChapter(ZipIndex.Container c) {
        if (c == null) return null;
        EpubInfo info = epubInfo(c);
        if (info.warning != null) return null;
        if (info.paths.size() != 1) return null;
        return info.paths.get(0);
    }

    /**
     * Fixed prev / TOC / next bar for a chapter page. Returns null when this page
     * is not a spine chapter (so ordinary EPUB assets are left untouched).
     */
    public synchronized String chapterNav(String mount, String innerPath) {
        ZipIndex.Container c = zips.get(mount);
        if (c == null || !isEpub(mount) || innerPath == null) return null;
        String want = ZipIndex.normalizeInner(innerPath);
        if (want == null) return null;
        EpubInfo info = epubInfo(c);
        int idx = -1;
        for (int i = 0; i < info.paths.size(); i++) {
            if (info.paths.get(i).equalsIgnoreCase(want)) { idx = i; break; }
        }
        if (idx < 0) return null;

        String toc = "/" + encodeUrl(c.mount);
        String prev = idx > 0 ? ("/" + encodeUrl(c.mount) + "/" + encodeUrl(info.paths.get(idx - 1))) : null;
        String next = idx + 1 < info.paths.size()
                ? ("/" + encodeUrl(c.mount) + "/" + encodeUrl(info.paths.get(idx + 1))) : null;

        StringBuilder h = new StringBuilder(1024);
        h.append("<style>").append(CHAPNAV_CSS).append("</style>");
        h.append("<div id=\"__tf_chapnav\">");
        if (prev != null) h.append("<a href=\"").append(escapeHtml(prev)).append("\">").append(I18n.t(R.string.fmt_chapter_prev)).append("</a>");
        else h.append("<a class=\"__dis\">").append(I18n.t(R.string.fmt_chapter_prev)).append("</a>");
        h.append("<a href=\"").append(escapeHtml(toc)).append("\">").append(I18n.t(R.string.fmt_chapter_toc))
         .append(idx + 1).append('/').append(info.paths.size()).append("</a>");
        if (next != null) h.append("<a href=\"").append(escapeHtml(next)).append("\">").append(I18n.t(R.string.fmt_chapter_next)).append("</a>");
        else h.append("<a class=\"__dis\">").append(I18n.t(R.string.fmt_chapter_last)).append("</a>");
        h.append("</div>");
        return h.toString();
    }

    /** Follow META-INF/container.xml to the package (.opf) document, with a full scan fallback. */
    private String epubOpfPath(ZipIndex.Container c) {
        byte[] xml = zips.readEntry(c, "META-INF/container.xml");
        if (xml != null) {
            XmlPullParser p = newParser(xml);
            if (p != null) {
                try {
                    int ev = p.getEventType();
                    while (ev != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.START_TAG && "rootfile".equals(localName(p.getName()))) {
                            String fp = attr(p, "full-path");
                            if (fp != null) {
                                String norm = ZipIndex.normalizeInner(decodeUrl(fp));
                                if (norm != null && zips.firstPresent(c, norm) != null) return norm;
                            }
                        }
                        ev = p.next();
                    }
                } catch (Exception ignored) {}
            }
        }
        String guess = zips.firstPresent(c, "content.opf", "OEBPS/content.opf",
                                         "OPS/content.opf", "EPUB/content.opf");
        if (guess != null) return guess;
        /* Non-standard layout: accept the first .opf anywhere in the container. */
        List<String> names = zips.entryNames(c);
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).toLowerCase(Locale.US).endsWith(".opf")) return names.get(i);
        }
        return null;
    }

    /**
     * Populate spine order and per-file titles. Spine gives the reading order;
     * titles come from the NCX (EPUB2) or nav document (EPUB3).
     */
    private void parseOpf(ZipIndex.Container c, String opfPath,
                          List<String> spine, Map<String, String> titles) {
        byte[] xml = zips.readEntry(c, opfPath);
        if (xml == null) return;
        XmlPullParser p = newParser(xml);
        if (p == null) return;
        Map<String, String> idToHref = new HashMap<String, String>();
        Map<String, String> lowerIds = new HashMap<String, String>();
        List<String> idOrder = new ArrayList<String>();
        List<String> idrefs = new ArrayList<String>();
        String ncxHref = null, navHref = null;

        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                String nm = ev == XmlPullParser.START_TAG ? localName(p.getName()) : null;
                if (ev == XmlPullParser.START_TAG && "item".equals(nm)) {
                    String id = attr(p, "id");
                    String href = attr(p, "href");
                    String mt = attr(p, "media-type");
                    String props = attr(p, "properties");
                    if (id != null && href != null) {
                        idToHref.put(id, href);
                        lowerIds.put(id.toLowerCase(Locale.US), href);
                        idOrder.add(id);
                    }
                    if (href != null) {
                        if (mt != null && mt.toLowerCase(Locale.US).contains("dtbncx")) ncxHref = href;
                        if (props != null && props.toLowerCase(Locale.US).contains("nav")) navHref = href;
                    }
                } else if (ev == XmlPullParser.START_TAG && "spine".equals(nm)) {
                    String toc = attr(p, "toc");
                    if (toc != null) {
                        String h = idToHref.get(toc);
                        if (h == null) h = lowerIds.get(toc.toLowerCase(Locale.US));
                        if (h != null) ncxHref = h;
                    }
                } else if (ev == XmlPullParser.START_TAG && "itemref".equals(nm)) {
                    String idref = attr(p, "idref");
                    if (idref != null) idrefs.add(idref);
                }
                ev = p.next();
            }
        } catch (Exception ignored) {}

        String baseDir = opfPath.lastIndexOf('/') >= 0
                ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";

        for (int i = 0; i < idrefs.size(); i++) {
            String ref = idrefs.get(i);
            String href = idToHref.get(ref);
            if (href == null) href = lowerIds.get(ref.toLowerCase(Locale.US));
            if (href != null) spine.add(href);
        }
        if (spine.isEmpty()) {
            for (int i = 0; i < idOrder.size(); i++) {
                String href = idToHref.get(idOrder.get(i));
                if (href == null) continue;
                String lc = href.toLowerCase(Locale.US);
                if (lc.endsWith(".xhtml") || lc.endsWith(".html") || lc.endsWith(".htm")
                    || lc.endsWith(".xht") || lc.endsWith(".xml")) spine.add(href);
            }
        }

        /* Titles: NCX first (EPUB2), then nav (EPUB3). */
        if (ncxHref != null) readNcxTitles(c, resolveWithin(baseDir, ncxHref), baseDir, titles);
        if (titles.isEmpty() && navHref != null) {
            readNavTitles(c, resolveWithin(baseDir, navHref), baseDir, titles);
        }
        /* EPUB3 books without a usable nav still get labels from the spine page itself. */
        if (titles.isEmpty() && navHref == null) {
            for (int i = 0; i < spine.size(); i++) {
                String abs = resolveWithin(baseDir, spine.get(i));
                if (abs == null) continue;
                String real = zips.firstPresent(c, abs);
                if (real == null) continue;
                byte[] data = zips.readEntry(c, real);
                String label = firstHeading(data);
                if (label != null) titles.put(abs, label);
            }
        }
    }

    /** Best-effort chapter label from the first <title> in a chapter file.
        Everything now happens on ONE decoded String. The old version found the
        tag using character indices but sliced the original byte[] with them,
        cutting through UTF-8 sequences and emitting U+FFFD ("black box ?"). */
    private static String firstHeading(byte[] data) {
        if (data == null) return null;
        byte[] probe = data;
        if (data.length > 32768) {
            probe = new byte[32768];
            System.arraycopy(data, 0, probe, 0, 32768);
        }
        String s = decodeXml(probe);
        int n = Math.min(s.length(), 8192);
        String low = s.substring(0, n).toLowerCase(Locale.US);
        int t = low.indexOf("<title");
        if (t < 0) return null;
        int gt = low.indexOf('>', t);
        if (gt < 0) return null;
        int end = low.indexOf("</title", gt);
        if (end <= gt + 1 || end - gt > 300) return null;
        String label = s.substring(gt + 1, Math.min(end, n));
        return cleanLabel(label.replaceAll("<[^>]+>", " "));
    }

    /**
     * Last line of defence before a label reaches the TOC page. Drop characters
     * a phone font cannot draw (U+FFFD, private-use area, lone surrogates,
     * control chars) so a book can never show a boxed "?" again. Well-formed
     * surrogate pairs (rare CJK characters, emoji) are kept.
     */
    static String cleanLabel(String s) {
        if (s == null) return null;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\uFFFD' || c == 0) continue;
            if (c == '\u00A0' || Character.isISOControl(c)) { b.append(' '); continue; }
            if (c >= '\uE000' && c <= '\uF8FF') continue;
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                    b.append(c).append(s.charAt(++i));
                }
                continue;
            }
            if (Character.isLowSurrogate(c)) continue;
            b.append(c);
        }
        String r = b.toString()
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replaceAll("\\s+", " ").trim();
        if (r.length() > 120) r = r.substring(0, 120).trim();
        return r.length() == 0 ? null : r;
    }

    private static final class NcxState {
        String src;
        final StringBuilder label = new StringBuilder();
    }

    /** Parse an NCX navMap into href -> label.
        Every real EPUB2 NCX puts <navLabel><text> BEFORE <content src>, and
        navPoints can nest. The old flat parser cleared the label when it saw
        <content>, which erased every single title and forced the (broken)
        firstHeading fallback. One state per open navPoint fixes both. */
    private void readNcxTitles(ZipIndex.Container c, String path, String baseDir,
                               Map<String, String> titles) {
        if (path == null) return;
        byte[] xml = zips.readEntry(c, path);
        if (xml == null) return;
        XmlPullParser p = newParser(xml);
        if (p == null) return;
        ArrayList<NcxState> stack = new ArrayList<NcxState>();
        boolean inText = false;
        String ncxDir = path.lastIndexOf('/') >= 0
                ? path.substring(0, path.lastIndexOf('/') + 1) : baseDir;
        try {
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                String nm = (ev == XmlPullParser.START_TAG || ev == XmlPullParser.END_TAG)
                        ? localName(p.getName()) : null;
                if (ev == XmlPullParser.START_TAG) {
                    if ("navPoint".equals(nm)) {
                        stack.add(new NcxState());
                    } else if ("content".equals(nm) && !stack.isEmpty()) {
                        stack.get(stack.size() - 1).src = attr(p, "src");
                    } else if ("text".equals(nm)) {
                        inText = true;
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    if (inText && !stack.isEmpty()) {
                        NcxState st = stack.get(stack.size() - 1);
                        if (st.label.length() < 200) st.label.append(p.getText());
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    if ("text".equals(nm)) {
                        inText = false;
                    } else if ("navPoint".equals(nm) && !stack.isEmpty()) {
                        NcxState st = stack.remove(stack.size() - 1);
                        if (st.src != null) {
                            String abs = resolveWithin(ncxDir, stripFragment(st.src));
                            String label = cleanLabel(st.label.toString());
                            if (abs != null && label != null && !titles.containsKey(abs)) {
                                titles.put(abs, label);
                            }
                        }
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
                String nm = localName(p.getName());
                if (ev == XmlPullParser.START_TAG && "a".equals(nm)) {
                    curHref = attr(p, "href");
                    label.setLength(0);
                } else if (ev == XmlPullParser.TEXT) {
                    if (curHref != null && label.length() < 200) label.append(p.getText());
                } else if (ev == XmlPullParser.END_TAG && "a".equals(nm)) {
                    if (curHref != null) {
                        String abs = resolveWithin(navDir, curHref);
                        String text = cleanLabel(label.toString());
                        if (abs != null && text != null && !titles.containsKey(abs)) {
                            titles.put(abs, text);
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

    /** Strip a namespace prefix: "w:p" -> "p", "ncx:navPoint" -> "navPoint". */
    private static String localName(String s) {
        if (s == null) return null;
        int i = s.indexOf(':');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    /**
     * Decode XML once (BOM + encoding= declaration) and hand a Reader to the
     * pull parser. Feeding raw bytes with a hard-coded "UTF-8" silently made
     * U+FFFD out of GBK/UTF-16 metadata, and any later code that mixed
     * character indices with byte offsets cut right through multi-byte
     * sequences. Working with one String removes that whole class of bug.
     */
    private static String decodeXml(byte[] data) {
        if (data == null) return "";
        int off = 0;
        String enc = null;
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF
                && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
            off = 3; enc = "UTF-8";
        } else if (data.length >= 2 && (data[0] & 0xFF) == 0xFF
                && (data[1] & 0xFF) == 0xFE) {
            off = 2; enc = "UTF-16LE";
        } else if (data.length >= 2 && (data[0] & 0xFF) == 0xFE
                && (data[1] & 0xFF) == 0xFF) {
            off = 2; enc = "UTF-16BE";
        }
        if (enc == null) {
            int n = Math.min(data.length - off, 200);
            if (n > 0) {
                String head = new String(data, off, n).toLowerCase(Locale.US);
                int e = head.indexOf("encoding");
                if (e >= 0) {
                    int eq = head.indexOf('=', e);
                    if (eq >= 0) {
                        int a = eq + 1;
                        while (a < head.length() && Character.isWhitespace(head.charAt(a))) a++;
                        if (a < head.length()) {
                            char q = head.charAt(a);
                            if (q == '"' || q == '\'') {
                                int b = head.indexOf(q, a + 1);
                                if (b > a) enc = xmlCharset(head.substring(a + 1, b));
                            }
                        }
                    }
                }
            }
        }
        try {
            return new String(data, off, data.length - off, enc == null ? "UTF-8" : enc);
        } catch (Exception e) {
            return new String(data, off, data.length - off);
        }
    }

    private static String xmlCharset(String s) {
        String t = s.trim().toLowerCase(Locale.US).replace('_', '-');
        if (t.equals("utf-8") || t.equals("utf8")) return "UTF-8";
        if (t.equals("gbk") || t.equals("gb2312") || t.equals("gb18030")) return "GB18030";
        if (t.equals("big5") || t.equals("big-5")) return "Big5";
        if (t.equals("utf-16le") || t.equals("utf-16")) return "UTF-16LE";
        if (t.equals("utf-16be")) return "UTF-16BE";
        if (t.equals("iso-8859-1") || t.equals("latin1")) return "ISO-8859-1";
        return null;
    }

    private static XmlPullParser newParser(byte[] data) {
        if (data == null) return null;
        try {
            XmlPullParserFactory f = XmlPullParserFactory.newInstance();
            f.setNamespaceAware(false);
            XmlPullParser p = f.newPullParser();
            p.setInput(new StringReader(decodeXml(data)));
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    /** Attribute by local name, ignoring any namespace prefix. */
    private static String attr(XmlPullParser p, String name) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String an = localName(p.getAttributeName(i));
            if (an != null && an.equals(name)) return p.getAttributeValue(i);
        }
        return null;
    }

    /** Attribute matching by local name, for namespaced names like r:embed. */
    private static String attrNs(XmlPullParser p, String local) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String an = p.getAttributeName(i);
            if (an == null) continue;
            if (an.equals(local) || localName(an).equals(local)) return p.getAttributeValue(i);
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
        return DocUtil.decode(s);
    }

    /** Best-effort display title from a filename (drops the extension). */
    public static String titleOf(String rel) {
        if (rel == null) return I18n.t(R.string.fmt_untitled);
        String name = rel;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        return name.length() == 0 ? I18n.t(R.string.fmt_untitled) : name;
    }
}
