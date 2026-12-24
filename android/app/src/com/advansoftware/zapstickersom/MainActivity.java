package com.advansoftware.zapstickersom;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native Android shell for ZapSticker Som v2.0.0:
 * - Serves the bundled premium UI from assets/www/ over virtual HTTPS origin
 * - Serves local saved sticker packs offline with full HTTP Range support
 * - Exposes official StickerContentProvider + ENABLE_STICKER_PACK WhatsApp bridge
 */
public class MainActivity extends Activity {
    private static final String APP_HOST = "app.zapstickersom.local";
    private static final String APP_ORIGIN = "https://" + APP_HOST;
    private static final String APP_URL = APP_ORIGIN + "/index.html";

    private static final int REQ_FILE_CHOOSER = 101;
    private static final int REQ_ADD_PACK = 200;
    private static final int REQ_AUDIO_PERMISSION = 301;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private WebView webView;
    private FrameLayout rootLayout;
    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingMicRequest;

    private volatile boolean canJsHandleBack = false;
    private String lastPackId = "";
    private String lastPackName = "";
    private int lastUserCount = 0;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        if (window != null) {
            window.setStatusBarColor(Color.parseColor("#F5F7FA"));
            window.setNavigationBarColor(Color.parseColor("#FFFFFF"));
            View decor = window.getDecorView();
            if (decor != null) {
                int flags = decor.getSystemUiVisibility();
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 27) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        }

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#F5F7FA"));
        rootLayout.setFitsSystemWindows(true);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#F5F7FA"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        rootLayout.addView(webView);
        setContentView(rootLayout);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(settings.getUserAgentString() + " ZapStickerSomApp/2.0");

        webView.addJavascriptInterface(new AndroidStickerBridge(), "AndroidStickerBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                if (uri == null) return null;
                if (!APP_HOST.equalsIgnoreCase(uri.getHost())) {
                    return null;
                }
                return handleLocalOriginRequest(uri, request.getRequestHeaders());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                if (uri == null) return false;
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if (APP_HOST.equalsIgnoreCase(host)) {
                    return false;
                }
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                    filePathCallback = null;
                }
                filePathCallback = callback;

                String[] accepts = params != null ? params.getAcceptTypes() : null;
                boolean wantsAudio = false;
                if (accepts != null) {
                    for (String a : accepts) {
                        if (a != null && a.toLowerCase().contains("audio")) {
                            wantsAudio = true;
                            break;
                        }
                    }
                }

                if (params != null && params.isCaptureEnabled() && !wantsAudio) {
                    Intent captureIntent = new Intent("android.media.action.VIDEO_CAPTURE");
                    try {
                        startActivityForResult(captureIntent, REQ_FILE_CHOOSER);
                        return true;
                    } catch (ActivityNotFoundException ignored) {}
                }

                Intent pickIntent = new Intent(Intent.ACTION_GET_CONTENT);
                pickIntent.addCategory(Intent.CATEGORY_OPENABLE);
                pickIntent.setType(wantsAudio ? "audio/*" : "video/*");

                try {
                    startActivityForResult(Intent.createChooser(pickIntent, wantsAudio ? "Escolher audio" : "Escolher video"), REQ_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException e) {
                    filePathCallback.onReceiveValue(null);
                    filePathCallback = null;
                    return false;
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                boolean wantsAudio = false;
                for (String res : request.getResources()) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                        wantsAudio = true;
                        break;
                    }
                }
                if (!wantsAudio) {
                    request.deny();
                    return;
                }
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingMicRequest = request;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERMISSION);
                } else {
                    request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                }
            }
        });

        webView.loadUrl(APP_URL);
    }

    private WebResourceResponse handleLocalOriginRequest(Uri uri, Map<String, String> headers) {
        String path = uri.getPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            path = "/index.html";
        }

        // Serve locally persisted sticker packs & audio tracks offline with full HTTP Range support
        if (path.startsWith("/local-packs/")) {
            List<String> segs = uri.getPathSegments();
            if (segs != null && segs.size() == 3) {
                File file = StickerStore.resolveAssetFile(this, segs.get(1), segs.get(2));
                if (file != null && file.exists()) {
                    return serveFileWithRange(file, mimeForPath(segs.get(2)), headers);
                }
            }
            return notFoundResponse();
        }

        // Serve bundled UI assets from android/app/assets/www/
        String cleanRel = path.startsWith("/") ? path.substring(1) : path;
        if (cleanRel.contains("..") || cleanRel.contains("\\")) {
            return notFoundResponse();
        }

        try {
            InputStream is = getAssets().open("www/" + cleanRel);
            String mime = mimeForPath(cleanRel);
            Map<String, String> respHeaders = new HashMap<>();
            respHeaders.put("Cache-Control", "no-cache");
            return new WebResourceResponse(mime, "UTF-8", 200, "OK", respHeaders, is);
        } catch (IOException e) {
            return notFoundResponse();
        }
    }

    private WebResourceResponse serveFileWithRange(File file, String mime, Map<String, String> reqHeaders) {
        long fileLen = file.length();
        String rangeHeader = null;
        if (reqHeaders != null) {
            for (Map.Entry<String, String> entry : reqHeaders.entrySet()) {
                if ("range".equalsIgnoreCase(entry.getKey())) {
                    rangeHeader = entry.getValue();
                    break;
                }
            }
        }

        Map<String, String> respHeaders = new HashMap<>();
        respHeaders.put("Accept-Ranges", "bytes");
        respHeaders.put("Cache-Control", "no-store");

        try {
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String spec = rangeHeader.substring("bytes=".length()).trim();
                int commaIdx = spec.indexOf(',');
                if (commaIdx > 0) spec = spec.substring(0, commaIdx);
                int dashIdx = spec.indexOf('-');
                if (dashIdx >= 0) {
                    String startStr = spec.substring(0, dashIdx).trim();
                    String endStr = spec.substring(dashIdx + 1).trim();
                    long start = startStr.isEmpty() ? 0L : Long.parseLong(startStr);
                    long end = endStr.isEmpty() ? fileLen - 1L : Long.parseLong(endStr);
                    if (start < 0) start = 0;
                    if (end >= fileLen) end = fileLen - 1L;
                    if (start > end || start >= fileLen) {
                        respHeaders.put("Content-Range", "bytes */" + fileLen);
                        return new WebResourceResponse("text/plain", "UTF-8", 416, "Range Not Satisfiable", respHeaders,
                                new ByteArrayInputStream(new byte[0]));
                    }
                    long contentLen = end - start + 1L;
                    FileInputStream fis = new FileInputStream(file);
                    long skipped = 0;
                    while (skipped < start) {
                        long s = fis.skip(start - skipped);
                        if (s <= 0) break;
                        skipped += s;
                    }
                    InputStream bounded = new BoundedInputStream(fis, contentLen);
                    respHeaders.put("Content-Length", String.valueOf(contentLen));
                    respHeaders.put("Content-Range", "bytes " + start + "-" + end + "/" + fileLen);
                    return new WebResourceResponse(mime, null, 206, "Partial Content", respHeaders, bounded);
                }
            }

            FileInputStream fis = new FileInputStream(file);
            respHeaders.put("Content-Length", String.valueOf(fileLen));
            return new WebResourceResponse(mime, null, 200, "OK", respHeaders, fis);
        } catch (Exception e) {
            return notFoundResponse();
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private long remaining;

        BoundedInputStream(InputStream in, long limit) {
            super(in);
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = super.read();
            if (b >= 0) remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            int n = super.read(b, off, toRead);
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private WebResourceResponse notFoundResponse() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null,
                new ByteArrayInputStream("Not Found".getBytes(StandardCharsets.UTF_8)));
    }

    private static String mimeForPath(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".opus") || lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        return "application/octet-stream";
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_AUDIO_PERMISSION && pendingMicRequest != null) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                pendingMicRequest.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            } else {
                pendingMicRequest.deny();
            }
            pendingMicRequest = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                Uri single = data.getData();
                if (single != null) {
                    results = new Uri[]{single};
                } else {
                    ClipData clip = data.getClipData();
                    if (clip != null && clip.getItemCount() > 0) {
                        results = new Uri[clip.getItemCount()];
                        for (int i = 0; i < clip.getItemCount(); i++) {
                            results[i] = clip.getItemAt(i).getUri();
                        }
                    }
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            return;
        }

        if (requestCode == REQ_ADD_PACK) {
            try {
                JSONObject res = new JSONObject();
                res.put("packId", lastPackId);
                res.put("packName", lastPackName);
                res.put("userCount", lastUserCount);

                if (resultCode == Activity.RESULT_OK) {
                    res.put("ok", true);
                    res.put("added", true);
                    res.put("message", "Pack adicionado ao WhatsApp! Abra a aba de figurinhas e procure pelo ZapSticker Som.");
                } else {
                    String validationError = data != null ? data.getStringExtra("validation_error") : null;
                    if (validationError != null && !validationError.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "WhatsApp recusou o pack: " + validationError);
                    } else {
                        res.put("ok", false);
                        res.put("cancelled", true);
                        res.put("error", "Adicao cancelada ou WhatsApp desatualizado. Atualize na Play Store e tente de novo.");
                    }
                }
                emitResultToJs(res);
                emitPacksUpdatedToJs();
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onBackPressed() {
        if (canJsHandleBack && webView != null) {
            webView.evaluateJavascript("window.__handleAndroidBack && window.__handleAndroidBack();", null);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private void notifyPackChanged(String packId) {
        try {
            getContentResolver().notifyChange(StickerContentProvider.buildMetadataUri(), null);
            if (packId != null && !packId.isEmpty()) {
                getContentResolver().notifyChange(StickerContentProvider.buildStickersUri(packId), null);
            }
        } catch (Exception ignored) {}
    }

    private void emitResultToJs(final JSONObject payload) {
        final String js = "window.__onAndroidStickerResult && window.__onAndroidStickerResult(" + payload.toString() + ");";
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private void emitPacksUpdatedToJs() {
        executor.execute(() -> {
            final String packsJson = StickerStore.getPacksSummaryJson(MainActivity.this, APP_ORIGIN);
            final String js = "window.__onAndroidPacksUpdated && window.__onAndroidPacksUpdated(" + packsJson + ");";
            mainHandler.post(() -> {
                if (webView != null) {
                    webView.evaluateJavascript(js, null);
                }
            });
        });
    }

    private final class AndroidStickerBridge {
        @JavascriptInterface
        public boolean isNativeApp() {
            return true;
        }

        @JavascriptInterface
        public void setCanHandleBack(boolean canHandle) {
            canJsHandleBack = canHandle;
        }

        @JavascriptInterface
        public void hapticTick() {
            mainHandler.post(() -> {
                if (rootLayout != null) {
                    rootLayout.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
            });
        }

        @JavascriptInterface
        public void hapticSuccess() {
            mainHandler.post(() -> {
                if (rootLayout != null) {
                    rootLayout.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
            });
        }

        @JavascriptInterface
        public String getAppStatusJson() {
            try {
                PackageManager pm = getPackageManager();
                boolean hasConsumer = WhitelistCheck.isWhatsAppConsumerAppInstalled(pm);
                boolean hasSmb = WhitelistCheck.isWhatsAppSmbAppInstalled(pm);
                List<StickerStore.PackRecord> allPacks = StickerStore.loadPacks(MainActivity.this);
                int totalStickers = 0;
                for (StickerStore.PackRecord p : allPacks) {
                    totalStickers += p.userStickers.size();
                }

                JSONObject o = new JSONObject();
                o.put("appVersion", "2.0.0");
                o.put("whatsappInstalled", hasConsumer || hasSmb);
                o.put("whatsappConsumer", hasConsumer);
                o.put("whatsappBusiness", hasSmb);
                o.put("totalPacks", allPacks.size());
                o.put("totalStickers", totalStickers);

                if (!allPacks.isEmpty()) {
                    StickerStore.PackRecord active = allPacks.get(0);
                    o.put("activePackId", active.identifier);
                    o.put("activePackName", active.name);
                    o.put("userStickerCount", active.userStickers.size());
                    o.put("activePackWhitelisted", WhitelistCheck.isWhitelistedInAnyInstalled(MainActivity.this, active.identifier));
                } else {
                    o.put("activePackId", "");
                    o.put("activePackName", "ZapSticker Som");
                    o.put("userStickerCount", 0);
                    o.put("activePackWhitelisted", false);
                }
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public String getPacksJson() {
            return StickerStore.getPacksSummaryJson(MainActivity.this, APP_ORIGIN);
        }

        @JavascriptInterface
        public void addStickerToWhatsApp(final String jsonStr) {
            executor.execute(() -> {
                try {
                    JSONObject req = new JSONObject(jsonStr);
                    String webpUrl = req.optString("webpUrl", "");
                    String opusUrl = req.has("opusUrl") && !req.isNull("opusUrl") ? req.optString("opusUrl", null) : null;
                    String trayUrl = req.has("trayUrl") && !req.isNull("trayUrl") ? req.optString("trayUrl", null) : null;
                    String title = req.optString("title", "Figurinha");
                    String packName = req.optString("packName", "ZapSticker Som");
                    String targetPackId = req.has("targetPackId") && !req.isNull("targetPackId")
                            ? req.optString("targetPackId", null) : null;
                    boolean createNewPack = req.optBoolean("createNewPack", false);

                    StickerStore.AddResult added = StickerStore.addSticker(
                            MainActivity.this,
                            targetPackId,
                            packName,
                            title,
                            webpUrl,
                            opusUrl,
                            trayUrl,
                            createNewPack
                    );

                    notifyPackChanged(added.packId);
                    lastPackId = added.packId;
                    lastPackName = added.packName;
                    lastUserCount = added.userCount;

                    emitPacksUpdatedToJs();
                    mainHandler.post(() -> launchWhatsAppIntent(added, createNewPack));
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Erro ao salvar figurinha no app.");
                        emitResultToJs(err);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void pushPackToWhatsApp(final String packId) {
            executor.execute(() -> {
                StickerStore.PackRecord pack = StickerStore.findPack(MainActivity.this, packId);
                if (pack == null) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", "Pack nao encontrado neste celular.");
                        emitResultToJs(err);
                    } catch (Exception ignored) {}
                    return;
                }
                notifyPackChanged(pack.identifier);
                StickerStore.AddResult summary = new StickerStore.AddResult(
                        pack.identifier,
                        pack.name,
                        pack.userStickers.size(),
                        StickerStore.getEffectiveStickersForPack(pack).size(),
                        pack.imageDataVersion
                );
                lastPackId = pack.identifier;
                lastPackName = pack.name;
                lastUserCount = pack.userStickers.size();
                mainHandler.post(() -> launchWhatsAppIntent(summary, false));
            });
        }

        @JavascriptInterface
        public void renamePack(final String packId, final String newName) {
            executor.execute(() -> {
                if (StickerStore.renamePack(MainActivity.this, packId, newName)) {
                    notifyPackChanged(packId);
                }
                emitPacksUpdatedToJs();
            });
        }

        @JavascriptInterface
        public void deleteSticker(final String packId, final String imageFileName) {
            executor.execute(() -> {
                if (StickerStore.deleteSticker(MainActivity.this, packId, imageFileName)) {
                    notifyPackChanged(packId);
                }
                emitPacksUpdatedToJs();
            });
        }

        @JavascriptInterface
        public void deletePack(final String packId) {
            executor.execute(() -> {
                if (StickerStore.deletePack(MainActivity.this, packId)) {
                    notifyPackChanged(packId);
                }
                emitPacksUpdatedToJs();
            });
        }

        @JavascriptInterface
        public void openWhatsApp() {
            mainHandler.post(() -> {
                PackageManager pm = getPackageManager();
                Intent launch = pm.getLaunchIntentForPackage(WhitelistCheck.CONSUMER_WHATSAPP_PACKAGE_NAME);
                if (launch == null) {
                    launch = pm.getLaunchIntentForPackage(WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME);
                }
                if (launch != null) {
                    try {
                        startActivity(launch);
                    } catch (Exception ignored) {}
                }
            });
        }
    }

    private void launchWhatsAppIntent(StickerStore.AddResult added, boolean forceNewPack) {
        PackageManager pm = getPackageManager();
        boolean hasConsumer = WhitelistCheck.isWhatsAppConsumerAppInstalled(pm);
        boolean hasSmb = WhitelistCheck.isWhatsAppSmbAppInstalled(pm);

        if (!hasConsumer && !hasSmb) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "WhatsApp nao encontrado neste celular.");
                emitResultToJs(err);
            } catch (Exception ignored) {}
            return;
        }

        boolean consumerHas = !hasConsumer || WhitelistCheck.isStickerPackWhitelistedInConsumer(this, added.packId);
        boolean smbHas = !hasSmb || WhitelistCheck.isStickerPackWhitelistedInSmb(this, added.packId);

        if (!forceNewPack && consumerHas && smbHas) {
            try {
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("alreadyWhitelisted", true);
                ok.put("packId", added.packId);
                ok.put("packName", added.packName);
                ok.put("userCount", added.userCount);
                ok.put("message", "Figurinha salva no seu pack \"" + added.packName + "\"! Abra a aba de figurinhas no WhatsApp (ou toque em \"Novo pack\" se quiser criar um pacote separado).");
                emitResultToJs(ok);
            } catch (Exception ignored) {}
            return;
        }

        Intent intent = new Intent();
        intent.setAction("com.whatsapp.intent.action.ENABLE_STICKER_PACK");
        intent.putExtra("sticker_pack_id", added.packId);
        intent.putExtra("sticker_pack_authority", StickerContentProvider.AUTHORITY);
        intent.putExtra("sticker_pack_name", added.packName);

        try {
            if (hasConsumer && !consumerHas && hasSmb && !smbHas) {
                startActivityForResult(Intent.createChooser(intent, "Adicionar ao WhatsApp"), REQ_ADD_PACK);
            } else if (hasConsumer && !consumerHas) {
                intent.setPackage(WhitelistCheck.CONSUMER_WHATSAPP_PACKAGE_NAME);
                startActivityForResult(intent, REQ_ADD_PACK);
            } else if (hasSmb && !smbHas) {
                intent.setPackage(WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME);
                startActivityForResult(intent, REQ_ADD_PACK);
            } else {
                startActivityForResult(Intent.createChooser(intent, "Adicionar ao WhatsApp"), REQ_ADD_PACK);
            }
        } catch (ActivityNotFoundException e) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "Nao foi possivel abrir o WhatsApp. Verifique se o app esta atualizado na Play Store.");
                emitResultToJs(err);
            } catch (Exception ignored) {}
        }
    }
}
