package com.venom.officeapp;

import android.content.Context;
import android.content.res.AssetManager;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceResponse;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.webkit.WebViewAssetLoader;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/** Serves files from assets/www like a small static web server (clean URLs, correct MIME types). */
final class SiteHandler implements WebViewAssetLoader.PathHandler {

    private static final String ROOT = "www";
    private final AssetManager assets;

    SiteHandler(Context ctx) {
        assets = ctx.getAssets();
    }

    @Nullable
    @Override
    public WebResourceResponse handle(@NonNull String path) {
        String p = path;
        if (p.startsWith("/")) p = p.substring(1);
        if (p.contains("..")) return null;

        String[] candidates;
        if (p.isEmpty()) {
            candidates = new String[]{"index.html"};
        } else if (p.endsWith("/")) {
            candidates = new String[]{p + "index.html"};
        } else if (p.lastIndexOf('.') > p.lastIndexOf('/')) {
            candidates = new String[]{p};
        } else {
            candidates = new String[]{p, p + ".html", p + "/index.html"};
        }

        for (String c : candidates) {
            try {
                InputStream in = assets.open(ROOT + "/" + c, AssetManager.ACCESS_STREAMING);
                return respond(c, in);
            } catch (IOException ignored) {
                // try next candidate
            }
        }
        return notFound();
    }

    private static WebResourceResponse respond(String file, InputStream in) {
        String mime = mimeFor(file);
        String enc = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json")
                || mime.contains("xml") ? "utf-8" : null;
        WebResourceResponse r = new WebResourceResponse(mime, enc, in);
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "no-cache");
        r.setResponseHeaders(h);
        return r;
    }

    private static WebResourceResponse notFound() {
        WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8",
                new java.io.ByteArrayInputStream("Not found".getBytes()));
        r.setStatusCodeAndReasonPhrase(404, "Not Found");
        return r;
    }

    private static String mimeFor(String file) {
        int dot = file.lastIndexOf('.');
        String ext = dot < 0 ? "" : file.substring(dot + 1).toLowerCase();
        switch (ext) {
            case "js":
            case "mjs":
                return "text/javascript";
            case "css":
                return "text/css";
            case "html":
                return "text/html";
            case "json":
            case "map":
                return "application/json";
            case "webmanifest":
                return "application/manifest+json";
            case "wasm":
                return "application/wasm";
            case "svg":
                return "image/svg+xml";
            case "xml":
                return "text/xml";
            case "woff":
                return "font/woff";
            case "woff2":
                return "font/woff2";
            case "ttf":
                return "font/ttf";
            case "otf":
                return "font/otf";
            case "docx":
                return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx":
                return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pptx":
                return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            default:
                String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                return m != null ? m : "application/octet-stream";
        }
    }
}
