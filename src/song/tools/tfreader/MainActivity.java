package song.tools.tfreader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_TREE = 1001;
    private static final String PREF = "tf_reader";
    private static final String KEY_TREE = "tree_uri";

    private WebView web;
    private TextView status;
    private SafIndex index;
    private LocalHttpServer server;
    private TtsBridge tts;
    private byte[] bridgeJs;
    private String baseUrl;
    private int textZoom = 100;
    private boolean night = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        disableServiceWorkers();
        buildUi();

        bridgeJs = readAsset("tts_bridge.js");
        index = new SafIndex(getContentResolver());
        try {
            server = new LocalHttpServer(getContentResolver(), index, bridgeJs);
            server.start();
            baseUrl = "http://127.0.0.1:" + server.getPort() + "/";
        } catch (Exception e) {
            Toast.makeText(this, "本地服务启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }

        tts = new TtsBridge(this, web);
        web.addJavascriptInterface(tts, "AndroidTts");

        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String saved = sp.getString(KEY_TREE, null);
        Uri restored = null;
        if (saved != null) {
            Uri candidate = Uri.parse(saved);
            for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(candidate) && p.isReadPermission()) { restored = candidate; break; }
            }
        }
        if (restored != null) loadTree(restored, false);
        else pickFolder();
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
        root.setBackgroundColor(0xFFF7F4EE);

        status = new TextView(this);
        status.setText("TF 卡阅读器 · 未选择目录");
        status.setTextSize(13);
        status.setTextColor(0xFF555555);
        status.setPadding(14, 10, 14, 8);
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(bar);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addButton(bar, "选目录", new View.OnClickListener() {
            public void onClick(View v) { pickFolder(); }
        });
        addButton(bar, "目录", new View.OnClickListener() {
            public void onClick(View v) { showChapterList(); }
        });
        addButton(bar, "朗读本页", new View.OnClickListener() {
            public void onClick(View v) {
                web.evaluateJavascript(
                        "window.__nativeReadPage&&window.__nativeReadPage(document.body.innerText)", null);
            }
        });
        addButton(bar, "停止", new View.OnClickListener() {
            public void onClick(View v) {
                if (tts != null) tts.stopAll();
                web.evaluateJavascript("window.__nativeReadStop&&window.__nativeReadStop()", null);
            }
        });
        addButton(bar, "A+", new View.OnClickListener() {
            public void onClick(View v) { changeZoom(15); }
        });
        addButton(bar, "A-", new View.OnClickListener() {
            public void onClick(View v) { changeZoom(-15); }
        });
        addButton(bar, "夜间", new View.OnClickListener() {
            public void onClick(View v) { toggleNight(); }
        });
        addButton(bar, "返回", new View.OnClickListener() {
            public void onClick(View v) {
                if (web.canGoBack()) web.goBack();
            }
        });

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
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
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
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(web, lp);
        setContentView(root);
    }

    private boolean handleUrl(Uri u) {
        if (u == null) return true;
        if ("127.0.0.1".equals(u.getHost()) || "localhost".equals(u.getHost())) return false;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) {}
        return true;
    }

    private void addButton(LinearLayout bar, String label, View.OnClickListener l) {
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
    }

    private void changeZoom(int delta) {
        textZoom += delta;
        if (textZoom < 60) textZoom = 60;
        if (textZoom > 200) textZoom = 200;
        web.getSettings().setTextZoom(textZoom);
    }

    private void toggleNight() {
        night = !night;
        if (night) {
            web.evaluateJavascript(
                "(function(){var s=document.getElementById('__tf_night');" +
                "if(!s){s=document.createElement('style');s.id='__tf_night';" +
                "s.textContent='html{filter:invert(1) hue-rotate(180deg)!important;" +
                "background:#111!important}img,video,canvas,svg{" +
                "filter:invert(1) hue-rotate(180deg)!important}';" +
                "document.head.appendChild(s);}})()", null);
        } else {
            web.evaluateJavascript(
                "(function(){var s=document.getElementById('__tf_night');" +
                "if(s&&s.parentNode)s.parentNode.removeChild(s);})()", null);
        }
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

    private void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            i.putExtra("android.content.extra.SHOW_ADVANCED", true);
            startActivityForResult(i, REQ_TREE);
        } catch (Exception e) {
            toast("无法打开系统文件选择器：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TREE || resultCode != RESULT_OK || data == null) return;
        Uri tree = data.getData();
        if (tree == null) return;
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            toast("目录授权未能持久化，下次启动可能需要重新选择");
        }
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_TREE, tree.toString()).commit();
        loadTree(tree, true);
    }

    private void loadTree(final Uri tree, final boolean reload) {
        status.setText("正在扫描 TF 卡目录…");
        new Thread(new Runnable() {
            public void run() {
                index.rebuild(tree);
                final int n = index.size();
                runOnUiThread(new Runnable() {
                    public void run() {
                        status.setText("TF 卡阅读器 · 已索引 " + n + " 个文件");
                        if (n == 0) {
                            toast("该目录没有读取到文件，请改选 TF 卡内的子文件夹");
                        }
                        if (reload || web.getUrl() == null) web.loadUrl(baseUrl);
                        else web.reload();
                    }
                });
            }
        }, "tf-index").start();
    }

    private void showChapterList() {
        final List<String> files = index.getHtmlFiles();
        if (files.isEmpty()) { toast("未找到 HTML 页面"); return; }
        String[] items = files.toArray(new String[files.size()]);
        new AlertDialog.Builder(this)
                .setTitle("选择页面（共 " + files.size() + " 个）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        web.loadUrl(baseUrl + SafIndex.encodePath(files.get(which)));
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (tts != null) tts.shutdown();
        if (server != null) server.stop();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
