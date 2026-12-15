package com.venom.officeapp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Full-screen WebView that serves the bundled (offline) web office app from the APK's assets. */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + HOST + "/";
    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_SAVE_FILE = 1002;

    private WebView web;
    private ProgressBar progress;
    private WebViewAssetLoader loader;
    private SharedPreferences prefs;

    private ValueCallback<Uri[]> fileCallback;
    private File pendingSave;
    private final java.util.ArrayList<String> errorLog = new java.util.ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("office", MODE_PRIVATE);

        loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/", new SiteHandler(this))
                .build();

        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        root.addView(progress, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (3 * getResources().getDisplayMetrics().density)));
        setContentView(root);

        setupWebView();
        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(START_URL);
        }
    }

    private boolean desktopMode() {
        return "desktop".equals(prefs.getString("ui", "desktop"));
    }

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setUserAgentString(s.getUserAgentString() + " OfficeApk/1.0");

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // Also runs inside the editor's iframe, before any page script.
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, Hooks.script(),
                    java.util.Collections.singleton("https://" + HOST));
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (HOST.equals(u.getHost())) return false;
                // The app is fully offline: never navigate to outside sites inside the app.
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                view.evaluateJavascript(Hooks.script(), null);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int p) {
                progress.setProgress(p);
                progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE_CHOOSER);
                } catch (Exception e) {
                    fileCallback = null;
                    Toast.makeText(MainActivity.this, "No file picker available", Toast.LENGTH_LONG).show();
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                android.util.Log.d("OfficeWeb", m.message() + " (" + m.sourceId() + ":" + m.lineNumber() + ")");
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                        || m.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
                    String src = m.sourceId() == null ? "" : m.sourceId().replaceFirst("^https://[^/]+", "");
                    synchronized (errorLog) {
                        errorLog.add(m.messageLevel() + ": " + m.message() + "  [" + src + ":" + m.lineNumber() + "]");
                        while (errorLog.size() > 150) errorLog.remove(0);
                    }
                }
                return true;
            }
        });

        // Service workers (used by the editor) also load their scripts from the bundled assets.
        if (Build.VERSION.SDK_INT >= 24) {
            ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                    return loader.shouldInterceptRequest(request.getUrl());
                }
            });
        }

        web.setDownloadListener((url, ua, cd, mime, len) -> {
            Toast.makeText(this, "Download is handled inside the app", Toast.LENGTH_SHORT).show();
        });
    }

    // ------------------------------------------------------------ JS bridge

    /** Methods callable from the page. Used to save files that the web app "downloads". */
    public class Bridge {
        private FileOutputStream stream;
        private File tmp;
        private String name;
        private String mime;

        @JavascriptInterface
        public void begin(String fileName, String mimeType) throws Exception {
            name = fileName == null || fileName.isEmpty() ? "document" : fileName;
            mime = mimeType == null || mimeType.isEmpty() ? "application/octet-stream" : mimeType;
            tmp = new File(getCacheDir(), "export.tmp");
            stream = new FileOutputStream(tmp);
        }

        @JavascriptInterface
        public void chunk(String base64) throws Exception {
            stream.write(Base64.decode(base64, Base64.DEFAULT));
        }

        @JavascriptInterface
        public void end() throws Exception {
            stream.close();
            stream = null;
            final File f = tmp;
            final String n = name;
            final String m = mime;
            runOnUiThread(() -> {
                pendingSave = f;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType(m);
                i.putExtra(Intent.EXTRA_TITLE, n);
                startActivityForResult(i, REQ_SAVE_FILE);
            });
        }

        @JavascriptInterface
        public int uiWidth() {
            return prefs.getInt("uiw", 720);
        }

        @JavascriptInterface
        public String uiMode() {
            return desktopMode() ? "desktop" : "mobile";
        }
    }

    // ------------------------------------------------------------ results / keys

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE_CHOOSER) {
            Uri[] result = null;
            if (res == RESULT_OK && data != null) {
                result = WebChromeClient.FileChooserParams.parseResult(res, data);
            }
            if (fileCallback != null) fileCallback.onReceiveValue(result);
            fileCallback = null;
        } else if (req == REQ_SAVE_FILE) {
            if (res == RESULT_OK && data != null && data.getData() != null && pendingSave != null) {
                try (InputStream in = new java.io.FileInputStream(pendingSave);
                     OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt")) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Could not save: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
            if (pendingSave != null) pendingSave.delete();
            pendingSave = null;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        // Let the web app handle "back" (closing dialogs, leaving the editor) first.
        if (web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    private void showMenu() {
        final String[] items = {
                "Ribbon on top - large text (best for small phones)",
                "Ribbon on top - medium",
                "Ribbon on top - small text (more tools visible)",
                "Phone layout (tools in bottom panel)",
                "Reload",
                "Home",
                "Error log (send to developer)"};
        new AlertDialog.Builder(this).setTitle("Office layout")
                .setItems(items, (d, which) -> {
                    if (which <= 2) {
                        int[] widths = {480, 560, 720};
                        prefs.edit().putString("ui", "desktop").putInt("uiw", widths[which]).apply();
                        web.loadUrl(START_URL);
                    } else if (which == 3) {
                        prefs.edit().putString("ui", "mobile").apply();
                        web.loadUrl(START_URL);
                    } else if (which == 4) {
                        web.reload();
                    } else if (which == 5) {
                        showErrorLog();
                    } else {
                        web.loadUrl(START_URL);
                    }
                }).show();
    }

    private void showErrorLog() {
        final StringBuilder sb = new StringBuilder();
        synchronized (errorLog) {
            for (String l : errorLog) sb.append(l).append("\n\n");
        }
        final String text = sb.length() == 0 ? "(no errors recorded yet)" : sb.toString();
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        android.widget.TextView tv = new android.widget.TextView(this);
        tv.setText(text);
        tv.setTextSize(11);
        tv.setTextIsSelectable(true);
        tv.setPadding(24, 24, 24, 24);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("Error log").setView(sv)
                .setPositiveButton("Share", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, "Share error log"));
                })
                .setNegativeButton("Close", null).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
        }
        super.onDestroy();
    }
}
