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
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native Android shell wrapping the ZapSticker Som studio with:
 * - Full gallery/audio file chooser & microphone recording permissions
 * - Official StickerContentProvider + ENABLE_STICKER_PACK bridge for 1-tap
 *   real animated sound stickers directly inside WhatsApp.
 */
public class MainActivity extends Activity {
    private static final String APP_URL = "https://zapsticker-som-669077701655.us-west2.run.app/?app=android";
    private static final String APP_HOST = "zapsticker-som-669077701655.us-west2.run.app";

    private static final int REQ_FILE_CHOOSER = 101;
    private static final int REQ_ADD_PACK = 200;
    private static final int REQ_AUDIO_PERMISSION = 301;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingMicRequest;

    private String lastPackId = "";
    private String lastPackName = "";
    private int lastUserCount = 0;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        if (window != null) {
            window.setStatusBarColor(Color.parseColor("#586079"));
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#586079"));
        root.setFitsSystemWindows(true);

        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        root.addView(webView);
        setContentView(root);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUserAgentString(settings.getUserAgentString() + " ZapStickerSomApp/1.0");

        webView.addJavascriptInterface(new AndroidStickerBridge(), "AndroidStickerBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) return false;
                String host = uri.getHost();
                if (APP_HOST.equalsIgnoreCase(host)) {
                    return false;
                }
                // Open external links outside the WebView
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    String offlineHtml = "<!DOCTYPE html><html lang='pt-BR'><head><meta charset='utf-8'>"
                            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                            + "<style>body{font-family:system-ui,sans-serif;background:#586079;color:#182033;margin:0;padding:24px;display:grid;place-items:center;min-height:90vh;}"
                            + ".card{background:#fff;border-radius:22px;padding:24px;text-align:center;max-width:340px;box-shadow:0 12px 30px rgba(0,0,0,.2)}"
                            + "button{background:#1cc861;color:#042411;border:none;border-radius:999px;padding:14px 24px;font-size:16px;font-weight:800;margin-top:14px;width:100%}</style></head>"
                            + "<body><div class='card'><h2>Sem conexao</h2><p>Verifique sua internet e tente abrir o estudio novamente.</p>"
                            + "<button onclick=\"location.href='" + APP_URL + "'\">Tentar novamente</button></div></body></html>";
                    view.loadDataWithBaseURL(null, offlineHtml, "text/html", "UTF-8", null);
                }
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

                Intent pickIntent = new Intent(Intent.ACTION_GET_CONTENT);
                pickIntent.addCategory(Intent.CATEGORY_OPENABLE);
                pickIntent.setType(wantsAudio ? "audio/*" : "video/*");

                if (params != null && params.isCaptureEnabled() && !wantsAudio) {
                    Intent captureIntent = new Intent("android.media.action.VIDEO_CAPTURE");
                    try {
                        startActivityForResult(captureIntent, REQ_FILE_CHOOSER);
                        return true;
                    } catch (ActivityNotFoundException ignored) {}
                }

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
                    res.put("message", "Pack adicionado ao seu WhatsApp! Abra a aba de figurinhas e toque no icone do ZapSticker Som.");
                } else {
                    String validationError = data != null ? data.getStringExtra("validation_error") : null;
                    if (validationError != null && !validationError.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "WhatsApp recusou o pack: " + validationError);
                    } else {
                        res.put("ok", false);
                        res.put("cancelled", true);
                        res.put("error", "Adicao cancelada ou WhatsApp desatualizado. Atualize o WhatsApp na Play Store e tente de novo.");
                    }
                }
                emitResultToJs(res);
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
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

    private void emitResultToJs(final JSONObject payload) {
        final String js = "window.__onAndroidStickerResult && window.__onAndroidStickerResult(" + payload.toString() + ");";
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private final class AndroidStickerBridge {
        @JavascriptInterface
        public boolean isNativeApp() {
            return true;
        }

        @JavascriptInterface
        public String getAppStatusJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("whatsappInstalled", WhitelistCheck.isAnyWhatsAppInstalled(getPackageManager()));
                StickerStore.PackRecord active = StickerStore.getActivePack(MainActivity.this);
                if (active != null) {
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
        public void addStickerToWhatsApp(final String jsonStr) {
            executor.execute(() -> {
                try {
                    JSONObject req = new JSONObject(jsonStr);
                    String webpUrl = req.optString("webpUrl", "");
                    String opusUrl = req.has("opusUrl") && !req.isNull("opusUrl") ? req.optString("opusUrl", null) : null;
                    String trayUrl = req.has("trayUrl") && !req.isNull("trayUrl") ? req.optString("trayUrl", null) : null;
                    String title = req.optString("title", "Figurinha");
                    String packName = req.optString("packName", "ZapSticker Som");
                    boolean createNewPack = req.optBoolean("createNewPack", false);

                    StickerStore.AddResult added = StickerStore.addSticker(
                            MainActivity.this,
                            packName,
                            title,
                            webpUrl,
                            opusUrl,
                            trayUrl,
                            createNewPack
                    );

                    // Notify WhatsApp content observers about updated pack version
                    try {
                        getContentResolver().notifyChange(StickerContentProvider.buildMetadataUri(), null);
                        getContentResolver().notifyChange(StickerContentProvider.buildStickersUri(added.packId), null);
                    } catch (Exception ignored) {}

                    lastPackId = added.packId;
                    lastPackName = added.packName;
                    lastUserCount = added.userCount;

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
                ok.put("message", "Figurinha atualizada no seu pack do WhatsApp! Abra a aba de figurinhas no WhatsApp (ou toque em 'Criar novo pack' se nao atualizar na hora).");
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
