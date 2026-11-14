package song.tools.tfreader;

import android.net.Uri;
import java.util.List;

/** Common surface the HTTP server and UI rely on, implemented by both the SAF
 *  backed index (API 21+) and the legacy file-backed index (API 19, auto-locates
 *  /Books on the storage root). Keeping the server/UI blind to the backing store
 *  means the same source compiles into both the main (minSdk 24) and legacy
 *  (minSdk 19) APKs. */
interface DocIndex {
    /** Resolve a relative URL path (no leading slash) to a Uri the server can open. */
    Uri resolve(String rel);
    boolean exists(String rel);
    List<String> getHtmlFiles();
    int size();
    int getPdfCount();
    String getLibraryLabel();
}
