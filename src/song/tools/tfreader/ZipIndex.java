package song.tools.tfreader;

import android.content.ContentResolver;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Read-only virtual filesystem over a ZIP container (.docx / .epub / .zip).
 *
 * A container is "mounted" at its own path inside the TF card tree. Entry
 * {@code word/document.xml} inside {@code books/a.docx} is addressed as
 * {@code books/a.docx/word/document.xml}, so the rest of the app (and the
 * WebView) needs no notion of containers at all -- it just sees more files.
 *
 * Design notes:
 *  - Entry NAMES are indexed eagerly (cheap: one pass, no decompression), but
 *    entry DATA is read on demand. A 50 MB EPUB must never be held in memory.
 *  - Nothing here depends on a third-party library: java.util.zip only.
 *  - DRM-protected EPUBs carry META-INF/encryption.xml; we surface that so the
 *    caller can tell the user instead of showing mojibake.
 */
public class ZipIndex {

    /** One mounted container: its entries, keyed by lower-cased inner path. */
    public static class Container {
        public final String mount;          // e.g. "books/a.docx" (no trailing slash)
        public final Uri uri;               // SAF uri of the container file
        /** lower(innerPath) -> innerPath as stored in the zip */
        public final Map<String, String> entries = new LinkedHashMap<String, String>();
        /** lower(innerPath) -> uncompressed size, or -1 when unknown */
        public final Map<String, Long> sizes = new HashMap<String, Long>();

        Container(String mount, Uri uri) {
            this.mount = mount;
            this.uri = uri;
        }
    }

    private static final int MAX_CONTAINERS = 64;
    private static final long MAX_TOTAL_INDEX_BYTES = 512L * 1024 * 1024;

    private final ContentResolver cr;
    private final List<Container> containers = new ArrayList<Container>();
    /** lower(mount) -> Container */
    private final Map<String, Container> byMount = new HashMap<String, Container>();

    public ZipIndex(ContentResolver cr) { this.cr = cr; }

    /** True when the name looks like a container we can mount. */
    public static boolean isContainer(String rel) {
        String lc = rel == null ? "" : rel.toLowerCase(Locale.US);
        return lc.endsWith(".docx") || lc.endsWith(".epub") || lc.endsWith(".zip");
    }

    public synchronized void clear() {
        containers.clear();
        byMount.clear();
    }

    public synchronized int count() { return containers.size(); }

    public synchronized List<Container> all() {
        return new ArrayList<Container>(containers);
    }

    /**
     * Mount one container. Returns null when the file is not a readable ZIP (or
     * when the container cap was hit), so callers can simply skip it.
     */
    public synchronized Container mount(String rel, Uri uri) {
        if (rel == null || uri == null) return null;
        String mount = stripLeadingSlash(rel);
        if (byMount.containsKey(mount.toLowerCase(Locale.US))) {
            return byMount.get(mount.toLowerCase(Locale.US));
        }
        if (containers.size() >= MAX_CONTAINERS) return null;

        Container c = new Container(mount, uri);
        long total = 0;
        ZipInputStream zin = null;
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
            if (in == null) return null;
            zin = new ZipInputStream(in);
            ZipEntry e;
            byte[] scratch = new byte[8192];
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName();
                if (name == null || name.length() == 0) continue;
                if (name.endsWith("/")) continue;          // directory marker
                if (isJunk(name)) continue;                // __MACOSX, .DS_Store
                String norm = normalizeInner(name);
                if (norm == null) continue;
                String key = norm.toLowerCase(Locale.US);
                if (!c.entries.containsKey(key)) {
                    c.entries.put(key, norm);
                    long sz = e.getSize();
                    c.sizes.put(key, sz);
                    if (sz > 0) total += sz;
                }
                /* Drain so the next entry can be read; never keep the bytes. */
                while (zin.read(scratch) > 0) { /* skip */ }
                if (total > MAX_TOTAL_INDEX_BYTES) break;
            }
        } catch (Exception ex) {
            return null;
        } finally {
            if (zin != null) { try { zin.close(); } catch (Exception ignored) {} }
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }

        if (c.entries.isEmpty()) return null;
        containers.add(c);
        byMount.put(mount.toLowerCase(Locale.US), c);
        return c;
    }

    /** Entry names we never expose (packaging noise, not content). */
    private static boolean isJunk(String name) {
        String lc = name.toLowerCase(Locale.US);
        return lc.startsWith("__macosx/") || lc.endsWith(".ds_store")
            || lc.contains("/__macosx/");
    }

    /** Collapse "./", resolve "a/../b", reject escapes above the container root. */
    static String normalizeInner(String name) {
        if (name == null) return null;
        String s = name.replace('\\', '/');
        List<String> out = new ArrayList<String>();
        String[] parts = s.split("/");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.length() == 0 || p.equals(".")) continue;
            if (p.equals("..")) {
                if (out.isEmpty()) return null;   // escapes the root
                out.remove(out.size() - 1);
                continue;
            }
            out.add(p);
        }
        if (out.isEmpty()) return null;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) b.append('/');
            b.append(out.get(i));
        }
        return b.toString();
    }

    /**
     * Split an incoming request path into (mount, innerPath) when it addresses an
     * entry inside a mounted container. Returns null for ordinary TF-card paths.
     *
     * Longest mount wins, so nesting stays correct if a container contains a
     * path that itself looks like another container's mount point.
     */
    public synchronized String[] splitRequest(String rel) {
        if (rel == null) return null;
        String k = stripLeadingSlash(rel);
        if (k.length() == 0) return null;
        String best = null;
        Container bestC = null;
        for (int i = 0; i < containers.size(); i++) {
            Container c = containers.get(i);
            String m = stripLeadingSlash(c.mount);
            if (!k.regionMatches(true, 0, m, 0, m.length())) continue;
            if (k.length() <= m.length()) continue;
            char sep = k.charAt(m.length());
            if (sep != '/') continue;
            if (best == null || m.length() > best.length()) { best = m; bestC = c; }
        }
        if (bestC == null) return null;
        String inner = k.substring(best.length());       // starts with '/'
        while (inner.startsWith("/")) inner = inner.substring(1);
        String norm = normalizeInner(inner);
        if (norm == null) return null;
        return new String[]{ bestC.mount, norm };
    }

    /** Look up a container by its mount path (case-insensitive). */
    public synchronized Container get(String mount) {
        if (mount == null) return null;
        return byMount.get(stripLeadingSlash(mount).toLowerCase(Locale.US));
    }

    /**
     * Read one entry's bytes. Returns null when absent. Entries are streamed and
     * dropped immediately, so peak memory is one entry, not the whole container.
     */
    public synchronized byte[] readEntry(Container c, String innerPath) {
        if (c == null || innerPath == null) return null;
        String want = normalizeInner(innerPath);
        if (want == null) return null;
        String lcWant = want.toLowerCase(Locale.US);
        if (!c.entries.containsKey(lcWant)) return null;

        InputStream in = null;
        ZipInputStream zin = null;
        try {
            in = cr.openInputStream(c.uri);
            if (in == null) return null;
            zin = new ZipInputStream(in);
            ZipEntry e;
            byte[] scratch = new byte[8192];
            while ((e = zin.getNextEntry()) != null) {
                String nm = e.getName();
                if (nm == null) continue;
                String norm = normalizeInner(nm);
                if (norm == null) continue;
                if (!norm.toLowerCase(Locale.US).equals(lcWant)) {
                    if (nm.endsWith("/")) continue;
                    while (zin.read(scratch) > 0) { /* skip */ }
                    continue;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                int n;
                while ((n = zin.read(scratch)) > 0) bos.write(scratch, 0, n);
                return bos.toByteArray();
            }
        } catch (Exception ex) {
            return null;
        } finally {
            if (zin != null) { try { zin.close(); } catch (Exception ignored) {} }
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
        return null;
    }

    /** Inner paths of a container, sorted; handy for converters and debugging. */
    public synchronized List<String> entryNames(Container c) {
        List<String> out = new ArrayList<String>();
        if (c == null) return out;
        out.addAll(c.entries.values());
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    public synchronized boolean hasEntry(Container c, String innerPath) {
        if (c == null || innerPath == null) return false;
        String n = normalizeInner(innerPath);
        return n != null && c.entries.containsKey(n.toLowerCase(Locale.US));
    }

    /**
     * First entry matching an exact (case-insensitive) inner path, accepting a
     * list of candidates in priority order. Returns the path actually present.
     */
    public synchronized String firstPresent(Container c, String... candidates) {
        if (c == null || candidates == null) return null;
        for (int i = 0; i < candidates.length; i++) {
            String n = normalizeInner(candidates[i]);
            if (n == null) continue;
            String real = c.entries.get(n.toLowerCase(Locale.US));
            if (real != null) return real;
        }
        return null;
    }

    /** True for an EPUB that declares META-INF/encryption.xml (i.e. DRM/obfuscated). */
    public synchronized boolean isDrmEpub(Container c) {
        return hasEntry(c, "META-INF/encryption.xml");
    }

    static String stripLeadingSlash(String s) {
        String k = s;
        while (k.startsWith("/")) k = k.substring(1);
        return k;
    }

    /** Read a whole stream with a hard byte cap; returns null past the cap. */
    static byte[] drain(InputStream in, int cap) throws IOException {
        if (in == null) return null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > cap) return null;
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
