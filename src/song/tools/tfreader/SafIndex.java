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
public class SafIndex implements DocIndex {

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
                    if (DocUtil.openable(rel)) htmlFiles.add(rel);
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

}
