package song.tools.tfreader;

import android.net.Uri;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Legacy (API 19) index backed by java.io.File. On Android 4.4.4 the app runs
 *  under the old external-storage model, so it can read the shared SD card
 *  directly -- no SAF picker (which needs API 21+) required. The reader
 *  auto-locates a /Books directory at the storage root; this class walks it
 *  recursively and serves each file via Uri.fromFile() so the existing HTTP
 *  server keeps working unchanged. This is the only index path used when
 *  Build.VERSION.SDK_INT < 21. */
public class FileIndex implements DocIndex {

    private final File base;
    private final Map<String, File> files = new HashMap<String, File>();
    private final Map<String, String> lower = new HashMap<String, String>();
    private final List<String> htmlFiles = new ArrayList<String>();
    private int pdfCount = 0;

    public FileIndex(File base) {
        this.base = base;
        if (base != null && base.isDirectory()) walk(base, "", 0);
        Collections.sort(htmlFiles, String.CASE_INSENSITIVE_ORDER);
    }

    private void walk(File dir, String prefix, int depth) {
        if (depth > 24) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String name = f.getName();
            if (name.equals(".") || name.equals("..")) continue;
            String rel = prefix + name;
            if (f.isDirectory()) {
                walk(f, rel + "/", depth + 1);
            } else {
                files.put(rel, f);
                lower.put(rel.toLowerCase(Locale.US), rel);
                if (DocUtil.openable(rel)) htmlFiles.add(rel);
                if (rel.toLowerCase(Locale.US).endsWith(".pdf")) pdfCount++;
            }
        }
    }

    @Override
    public Uri resolve(String rel) {
        if (rel == null) return null;
        String k = rel;
        while (k.startsWith("/")) k = k.substring(1);
        /* Reject real path traversal; keep book titles that merely contain "..". */
        String[] segs = k.split("/");
        for (int i = 0; i < segs.length; i++) {
            if (segs[i].equals("..")) return null;
        }
        File f = files.get(k);
        if (f != null) return Uri.fromFile(f);
        String real = lower.get(k.toLowerCase(Locale.US));
        if (real == null) return null;
        f = files.get(real);
        return f == null ? null : Uri.fromFile(f);
    }

    @Override
    public boolean exists(String rel) { return resolve(rel) != null; }

    @Override
    public List<String> getHtmlFiles() { return new ArrayList<String>(htmlFiles); }

    @Override
    public int size() { return files.size(); }

    @Override
    public int getPdfCount() { return pdfCount; }

    @Override
    public String getLibraryLabel() { return ""; }
}
