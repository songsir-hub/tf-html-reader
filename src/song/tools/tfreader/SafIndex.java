package song.tools.tfreader;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** In-memory index of an SAF document tree (the TF card folder the user picked). */
public class SafIndex {

    private final ContentResolver cr;
    private final Map<String, Uri> files = new HashMap<String, Uri>();
    private final Map<String, String> lower = new HashMap<String, String>();
    /** Everything the reader can OPEN (html + convertible book formats). */
    private final List<String> htmlFiles = new ArrayList<String>();
    private Uri treeUri;
    /* v1.3.2: PDFs are NOT openable, but count them so the UI can tell the
       user what to do instead of silently hiding those files. */
    private int pdfCount = 0;
    /* v1.3.5: display name of the preferred Books/ library, or "" when the
       whole granted tree is being indexed. */
    private String libraryLabel = "";

    public SafIndex(ContentResolver cr) { this.cr = cr; }

    public synchronized Uri getTreeUri() { return treeUri; }
    public synchronized int size() { return files.size(); }
    public synchronized int getPdfCount() { return pdfCount; }
    public synchronized String getLibraryLabel() { return libraryLabel; }

    public synchronized void rebuild(Uri tree) {
        files.clear();
        lower.clear();
        htmlFiles.clear();
        pdfCount = 0;
        libraryLabel = "";
        treeUri = tree;
        if (tree == null) return;
        String rootId;
        try { rootId = DocumentsContract.getTreeDocumentId(tree); }
        catch (Exception e) { return; }
        /* v1.3.5: a Books/books folder at the root of the ALREADY GRANTED tree
           is the preferred library. Staying inside that tree needs no extra SAF
           permission and dodges the Android 11+ volume-root ban (v1.2.9). */
        String[] books = findBooksChild(rootId);
        if (books != null) {
            walk(books[0], books[1] + "/", 0);
            if (htmlFiles.isEmpty()) {
                /* Books exists but holds nothing readable: fall back to the
                   whole folder so the user can still choose a book. */
                files.clear();
                lower.clear();
                htmlFiles.clear();
                pdfCount = 0;
                walk(rootId, "", 0);
            } else {
                libraryLabel = books[1];
            }
        } else {
            walk(rootId, "", 0);
        }
        Collections.sort(htmlFiles, String.CASE_INSENSITIVE_ORDER);
    }

    /** Returns {documentId, displayName} for a case-insensitive "books" folder
        directly under rootId, or null. Never throws: SAF providers vary. */
    private String[] findBooksChild(String rootId) {
        Cursor c = null;
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId);
            c = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
            }, null, null, null);
            if (c == null) return null;
            int iId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int iName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int iMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (c.moveToNext()) {
                String id = iId >= 0 ? c.getString(iId) : null;
                String name = iName >= 0 ? c.getString(iName) : null;
                String mime = iMime >= 0 ? c.getString(iMime) : "";
                if (id == null || name == null) continue;
                if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                if ("books".equals(name.toLowerCase(Locale.US))) {
                    return new String[]{ id, name };
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) { try { c.close(); } catch (Exception ignored) {} }
        }
        return null;
    }

    /** Extensions the reader can display, either natively or via conversion. */
    private static boolean openable(String rel) {
        String lc = rel.toLowerCase(Locale.US);
        return lc.endsWith(".html") || lc.endsWith(".htm")
            || lc.endsWith(".txt") || lc.endsWith(".md") || lc.endsWith(".markdown")
            || lc.endsWith(".docx") || lc.endsWith(".epub");
    }

    private void walk(String docId, String prefix, int depth) {
        if (depth > 24) return;
        Cursor c = null;
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
            c = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
            }, null, null, null);
            if (c == null) return;
            int iId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int iName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int iMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (c.moveToNext()) {
                String id = iId >= 0 ? c.getString(iId) : null;
                String name = iName >= 0 ? c.getString(iName) : null;
                String mime = iMime >= 0 ? c.getString(iMime) : "";
                if (id == null || name == null) continue;
                String rel = prefix + name;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walk(id, rel + "/", depth + 1);
                } else {
                    Uri u = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                    files.put(rel, u);
                    lower.put(rel.toLowerCase(Locale.US), rel);
                    if (openable(rel)) htmlFiles.add(rel);
                    if (rel.toLowerCase(Locale.US).endsWith(".pdf")) pdfCount++;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) { try { c.close(); } catch (Exception ignored) {} }
        }
    }

    public synchronized Uri resolve(String rel) {
        if (rel == null) return null;
        String k = rel;
        while (k.startsWith("/")) k = k.substring(1);
        /* Reject real path traversal ("a/../b"), but NOT book titles that merely
           contain an ellipsis, e.g. "诺贝尔文学奖大系...". Six of the user's
           books have "..." in the filename and were silently skipped by the old
           indexOf("..") check. */
        String[] segs = k.split("/");
        for (int i = 0; i < segs.length; i++) {
            if (segs[i].equals("..")) return null;
        }
        Uri u = files.get(k);
        if (u != null) return u;
        String real = lower.get(k.toLowerCase(Locale.US));
        return real == null ? null : files.get(real);
    }

    public synchronized List<String> getHtmlFiles() {
        return new ArrayList<String>(htmlFiles);
    }

    public synchronized boolean exists(String rel) { return resolve(rel) != null; }

    public static String mimeOf(String rel) {
        String p = rel.toLowerCase(Locale.US);
        int dot = p.lastIndexOf('.');
        String e = dot >= 0 ? p.substring(dot + 1) : "";
        if (e.equals("html") || e.equals("htm") || e.equals("xhtml") || e.equals("xht")) return "text/html";
        if (e.equals("css")) return "text/css";
        if (e.equals("js") || e.equals("mjs")) return "application/javascript";
        if (e.equals("json") || e.equals("webmanifest") || e.equals("manifest")) return "application/json";
        if (e.equals("xml")) return "application/xml";
        if (e.equals("txt") || e.equals("lrc") || e.equals("md") || e.equals("csv")) return "text/plain";
        if (e.equals("svg")) return "image/svg+xml";
        if (e.equals("png")) return "image/png";
        if (e.equals("jpg") || e.equals("jpeg")) return "image/jpeg";
        if (e.equals("gif")) return "image/gif";
        if (e.equals("webp")) return "image/webp";
        if (e.equals("bmp")) return "image/bmp";
        if (e.equals("ico")) return "image/x-icon";
        if (e.equals("mp3")) return "audio/mpeg";
        if (e.equals("m4a") || e.equals("mp4")) return "audio/mp4";
        if (e.equals("aac")) return "audio/aac";
        if (e.equals("ogg") || e.equals("oga")) return "audio/ogg";
        if (e.equals("wav")) return "audio/wav";
        if (e.equals("flac")) return "audio/flac";
        if (e.equals("webm")) return "video/webm";
        if (e.equals("woff")) return "font/woff";
        if (e.equals("woff2")) return "font/woff2";
        if (e.equals("ttf")) return "font/ttf";
        if (e.equals("otf")) return "font/otf";
        if (e.equals("pdf")) return "application/pdf";
        return "application/octet-stream";
    }

    /** Percent-decode a URL path into a UTF-8 Java String (keeps '+' as a literal plus). */
    public static String decode(String s) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int h = Character.digit(s.charAt(i + 1), 16);
                int l = Character.digit(s.charAt(i + 2), 16);
                if (h >= 0 && l >= 0) { b.write((h << 4) | l); i += 2; continue; }
            }
            if (c <= 0xFF) b.write((byte) c);
            else { try { b.write(String.valueOf(c).getBytes("UTF-8")); } catch (Exception ignored) {} }
        }
        try { return new String(b.toByteArray(), "UTF-8"); } catch (Exception e) { return s; }
    }

    public static String encodePath(String rel) {
        return Uri.encode(rel, "/");
    }
}
