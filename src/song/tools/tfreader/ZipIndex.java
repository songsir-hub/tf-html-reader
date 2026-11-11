package song.tools.tfreader;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Read-only virtual filesystem over a ZIP container (.docx / .epub / .zip).
 *
 * A container is "mounted" at its own path inside the TF card tree. Entry
 * {@code word/document.xml} inside {@code books/a.docx} is addressed as
 * {@code books/a.docx/word/document.xml}, so the rest of the app (and the
 * WebView) needs no notion of containers at all -- it just sees more files.
 *
 * Why ZipFile, not ZipInputStream:
 *  - Many real EPUBs (calibre / z-library repacks) store the first "mimetype"
 *    entry as STORED *with* a data descriptor (flag bit 3). Java's
 *    ZipInputStream rejects it on the very first entry with
 *    "only DEFLATED entries can have EXT descriptor" (JDK-8327690, Won't Fix).
 *    ZipFile reads the central directory at the end and handles it fine.
 *  - ZipInputStream is sequential: every readEntry() had to decompress the
 *    whole archive from byte 0. A 171 MB book with 1000 images meant tens of
 *    GB of repeated decompression, i.e. an app that looked "dead".
 *    ZipFile gives O(1) random access to any entry.
 *
 * SAF gives a content:// Uri, not a File. We therefore try (1) opening the
 * provider's file descriptor via /proc/self/fd (zero copy), and (2) copying the
 * container once into the app cache and opening that with ZipFile. The cached
 * copy is reused across app restarts (validated by size) and capped. A last
 * resort sequential ZipInputStream path remains for exotic providers.
 *
 * Nothing here depends on a third-party library.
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
        ZipFile zip;                        // random access handle, when available
        ParcelFileDescriptor pfd;           // keeps the /proc/self/fd target alive
        File cacheFile;                     // cached copy, when used

        Container(String mount, Uri uri) {
            this.mount = mount;
            this.uri = uri;
        }
    }

    private static final int MAX_CONTAINERS = 64;
    private static final long MAX_TOTAL_INDEX_BYTES = 512L * 1024 * 1024;
    private static final long MAX_CACHE_BYTES = 400L * 1024 * 1024;
    private static final int MAX_ENTRY_BYTES = 32 * 1024 * 1024;
    private static final int COPY_BUF = 64 * 1024;

    private final ContentResolver cr;
    private final File cacheDir;
    private final List<Container> containers = new ArrayList<Container>();
    /** lower(mount) -> Container */
    private final Map<String, Container> byMount = new HashMap<String, Container>();

    public ZipIndex(ContentResolver cr, File cacheDir) {
        this.cr = cr;
        this.cacheDir = cacheDir;
    }

    /** True when the name looks like a container we can mount. */
    public static boolean isContainer(String rel) {
        String lc = rel == null ? "" : rel.toLowerCase(Locale.US);
        return lc.endsWith(".docx") || lc.endsWith(".epub") || lc.endsWith(".zip");
    }

    /** Close handles but keep cached copies for reuse after an app restart. */
    public synchronized void clear() {
        for (int i = 0; i < containers.size(); i++) release(containers.get(i));
        containers.clear();
        byMount.clear();
    }

    public synchronized int count() { return containers.size(); }

    public synchronized List<Container> all() {
        return new ArrayList<Container>(containers);
    }

    private void release(Container c) {
        if (c.zip != null) { try { c.zip.close(); } catch (Exception ignored) {} }
        if (c.pfd != null) { try { c.pfd.close(); } catch (Exception ignored) {} }
        c.zip = null;
        c.pfd = null;
    }

    /**
     * Mount one container. Returns null when the file is not a readable ZIP (or
     * when the container cap was hit), so callers can simply skip it.
     */
    public synchronized Container mount(String rel, Uri uri) {
        if (rel == null || uri == null) return null;
        String mount = stripLeadingSlash(rel);
        String key = mount.toLowerCase(Locale.US);
        Container existing = byMount.get(key);
        if (existing != null) return existing;
        if (containers.size() >= MAX_CONTAINERS) return null;

        Container c = new Container(mount, uri);
        long fileSize = lengthOf(uri);

        if (!openRandomAccess(c, fileSize) && !streamIndex(c)) {
            release(c);
            return null;
        }
        if (c.entries.isEmpty()) {
            release(c);
            return null;
        }
        containers.add(c);
        byMount.put(key, c);
        return c;
    }

    /** Try fd-direct ZipFile first (no copy), then a cached copy. */
    private boolean openRandomAccess(Container c, long fileSize) {
        ParcelFileDescriptor pfd = null;
        try {
            pfd = cr.openFileDescriptor(c.uri, "r");
            if (pfd != null) {
                File proc = new File("/proc/self/fd/" + pfd.getFd());
                ZipFile zf = new ZipFile(proc);
                c.zip = zf;
                c.pfd = pfd;
                indexFromZip(c, zf);
                return true;                    // zero copy, fully random access
            }
        } catch (Exception ignored) {
            if (pfd != null) { try { pfd.close(); } catch (Exception ignored2) {} }
            c.zip = null;
            c.pfd = null;
        }

        if (cacheDir == null) return false;
        FileOutputStream out = null;
        InputStream in = null;
        try {
            if (!cacheDir.exists()) cacheDir.mkdirs();
            String base = "tfz-" + Integer.toHexString(c.mount.hashCode())
                    + "-" + fileSize + ".zip";
            File dst = new File(cacheDir, base);
            if (!dst.exists() || (fileSize > 0 && dst.length() != fileSize)) {
                File tmp = new File(cacheDir, base + ".tmp");
                in = cr.openInputStream(c.uri);
                if (in == null) return false;
                out = new FileOutputStream(tmp);
                byte[] buf = new byte[COPY_BUF];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close(); out = null;
                in.close(); in = null;
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) { tmp.delete(); return false; }
            }
            ZipFile zf = new ZipFile(dst);
            c.zip = zf;
            c.cacheFile = dst;
            indexFromZip(c, zf);
            trimCache();
            return true;
        } catch (Exception e) {
            if (c.zip != null) { try { c.zip.close(); } catch (Exception ignored) {} }
            c.zip = null;
            c.cacheFile = null;
            return false;
        } finally {
            if (out != null) { try { out.close(); } catch (Exception ignored) {} }
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }

    /** Index entry NAMES only (central directory): no decompression at all. */
    private void indexFromZip(Container c, ZipFile zf) throws IOException {
        long total = 0;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            String name = e.getName();
            if (name == null || name.length() == 0 || e.isDirectory()) continue;
            if (isJunk(name)) continue;
            String norm = normalizeInner(name);
            if (norm == null) continue;
            String k = norm.toLowerCase(Locale.US);
            if (!c.entries.containsKey(k)) {
                c.entries.put(k, norm);
                long sz = e.getSize();
                c.sizes.put(k, sz);
                if (sz > 0) total += sz;
            }
            if (total > MAX_TOTAL_INDEX_BYTES) break;
        }
    }

    /**
     * Last-resort sequential index for providers that expose neither a seekable
     * fd nor a copyable stream. Normal ZIPs work; STORED+data-descriptor ones
     * cannot (see class javadoc), but ZipFile normally succeeds first.
     */
    private boolean streamIndex(Container c) {
        ZipInputStream zin = null;
        InputStream in = null;
        try {
            in = cr.openInputStream(c.uri);
            if (in == null) return false;
            zin = new ZipInputStream(in);
            ZipEntry e;
            byte[] scratch = new byte[8192];
            long total = 0;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName();
                if (name == null || name.length() == 0 || name.endsWith("/")) continue;
                if (isJunk(name)) continue;
                String norm = normalizeInner(name);
                if (norm == null) continue;
                String k = norm.toLowerCase(Locale.US);
                if (!c.entries.containsKey(k)) {
                    c.entries.put(k, norm);
                    long sz = e.getSize();
                    c.sizes.put(k, sz);
                    if (sz > 0) total += sz;
                }
                while (zin.read(scratch) > 0) { /* skip, never keep the bytes */ }
                if (total > MAX_TOTAL_INDEX_BYTES) break;
            }
            return true;
        } catch (Exception ex) {
            return false;
        } finally {
            if (zin != null) { try { zin.close(); } catch (Exception ignored) {} }
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }

    private long lengthOf(Uri u) {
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

    /** Keep the on-disk cache bounded; never delete a file still in use this session. */
    private void trimCache() {
        if (cacheDir == null) return;
        File[] fs = cacheDir.listFiles();
        if (fs == null) return;
        List<File> mine = new ArrayList<File>();
        long total = 0;
        for (int i = 0; i < fs.length; i++) {
            if (fs[i].getName().startsWith("tfz-")) { mine.add(fs[i]); total += fs[i].length(); }
        }
        if (total <= MAX_CACHE_BYTES) return;
        Collections.sort(mine, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.valueOf(a.lastModified()).compareTo(Long.valueOf(b.lastModified()));
            }
        });
        for (int i = 0; i < mine.size() && total > MAX_CACHE_BYTES; i++) {
            File f = mine.get(i);
            boolean inUse = false;
            for (int j = 0; j < containers.size(); j++) {
                if (f.equals(containers.get(j).cacheFile)) { inUse = true; break; }
            }
            if (!inUse) { long sz = f.length(); if (f.delete()) total -= sz; }
        }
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
     * Read one entry's bytes. With ZipFile this touches ONLY that entry; peak
     * memory is one entry, never the whole container.
     */
    public synchronized byte[] readEntry(Container c, String innerPath) {
        if (c == null || innerPath == null) return null;
        String want = normalizeInner(innerPath);
        if (want == null) return null;
        String real = c.entries.get(want.toLowerCase(Locale.US));
        if (real == null) return null;

        if (c.zip != null) {
            InputStream in = null;
            try {
                ZipEntry e = c.zip.getEntry(real);
                if (e == null) return null;
                in = c.zip.getInputStream(e);
                return drain(in, MAX_ENTRY_BYTES);
            } catch (Exception ex) {
                return null;
            } finally {
                if (in != null) { try { in.close(); } catch (Exception ignored) {} }
            }
        }
        return streamRead(c, real);
    }

    /** Sequential fallback used only when no ZipFile could be opened. */
    private byte[] streamRead(Container c, String real) {
        String lcWant = real.toLowerCase(Locale.US);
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
                    while (zin.read(scratch) > 0) { /* skip */ }
                    continue;
                }
                return drain(zin, MAX_ENTRY_BYTES);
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

    /**
     * Only reports that encryption.xml EXISTS. It does NOT mean the content is
     * encrypted: Adobe font obfuscation uses the same file for .ttf fonts only.
     * Do not use this to block a book -- FormatConverter.contentEncrypted() parses
     * the CipherReference targets and is the authoritative check.
     */
    public synchronized boolean hasEncryptionXml(Container c) {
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
