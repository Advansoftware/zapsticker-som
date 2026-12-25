package com.advansoftware.zapstickersom;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ZapSticker Som v3.2.0 Android host:
 * - Video/audio/sticker processing stays 100% offline on-device
 * - Automatic & manual self-updates from GitHub Releases (Advansoftware/zapsticker-som)
 * - Receives shared videos directly from TikTok, Instagram, Kwai, WhatsApp & Gallery (ACTION_SEND / VIEW)
 * - Native video/audio pickers, camera capture & MediaRecorder AAC mic dubbing
 * - Chromium AndroidStreamReaderURLLoader-safe local media streaming + Blob fast-path for freeze-free trimming
 * - Keeps pack identifiers immutable and bumps image_data_version so WhatsApp updates packs in-place without duplicating
 */
public class MainActivity extends Activity {
    private static final String APP_HOST = "app.zapstickersom.local";
    private static final String APP_ORIGIN = "https://" + APP_HOST;
    private static final String APP_URL = APP_ORIGIN + "/index.html";

    private static final int REQ_PICK_VIDEO = 101;
    private static final int REQ_RECORD_VIDEO = 102;
    private static final int REQ_PICK_AUDIO = 103;
    private static final int REQ_ADD_PACK = 200;
    private static final int REQ_MIC_PERMISSION = 301;
    private static final int REQ_UNKNOWN_SOURCES = 401;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService updateExecutor = Executors.newSingleThreadExecutor();
    private final Object pendingVideoLock = new Object();
    private final AtomicBoolean updateDownloadCancelled = new AtomicBoolean(false);

    private WebView webView;
    private FrameLayout rootLayout;
    private MediaRecorder micRecorder;
    private boolean isRecordingMic = false;
    private boolean uiReady = false;
    private JSONObject pendingVideoPayload = null;

    private volatile boolean canJsHandleBack = false;
    private volatile GithubUpdater.ReleaseInfo latestRelease = null;
    private volatile boolean pendingInstallAfterPermission = false;
    private volatile boolean updateCheckInFlight = false;
    private volatile boolean updateDownloadInFlight = false;
    private String lastPackId = "";
    private String lastPackName = "";
    private int lastUserCount = 0;
    private boolean lastWasAlreadyWhitelisted = false;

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
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(settings.getUserAgentString() + " ZapStickerSomApp/" + GithubUpdater.getInstalledVersionName(this));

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
                if (APP_HOST.equalsIgnoreCase(uri.getHost())) {
                    return false;
                }
                String scheme = uri.getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }
        });

        webView.loadUrl(APP_URL);
        handleIncomingShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingShareIntent(intent);
    }

    private File getWorkDir() {
        File dir = new File(getCacheDir(), "work");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private File getDraftDir() {
        File dir = new File(getCacheDir(), "draft");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private WebResourceResponse handleLocalOriginRequest(Uri uri, Map<String, String> headers) {
        String path = uri.getPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            path = "/index.html";
        }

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

        if (path.startsWith("/local-work/")) {
            String name = uri.getLastPathSegment();
            if (name != null && name.matches("[a-zA-Z0-9._-]+")) {
                File f = new File(getWorkDir(), name);
                if (f.exists() && f.isFile()) {
                    return serveFileWithRange(f, mimeForPath(name), headers);
                }
            }
            return notFoundResponse();
        }

        if (path.startsWith("/local-draft/")) {
            String name = uri.getLastPathSegment();
            if (name != null && name.matches("[a-zA-Z0-9._-]+")) {
                File f = new File(getDraftDir(), name);
                if (f.exists() && f.isFile()) {
                    return serveFileWithRange(f, mimeForPath(name), headers);
                }
            }
            return notFoundResponse();
        }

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
                    long end = endStr.isEmpty() ? (fileLen - 1L) : Long.parseLong(endStr);
                    if (start < 0) start = 0;
                    if (end >= fileLen) end = fileLen - 1L;
                    if (fileLen <= 0 || start > end || start >= fileLen) {
                        respHeaders.put("Content-Range", "bytes */" + fileLen);
                        return new WebResourceResponse("text/plain", "UTF-8", 416, "Range Not Satisfiable", respHeaders,
                                new ByteArrayInputStream(new byte[0]));
                    }
                    // Chromium's C++ AndroidStreamReaderURLLoader parses the Range request header itself,
                    // calls InputStream.skip(start) itself, and injects Content-Length itself (crbug.com/40739128).
                    // Passing an un-skipped FileInputStream without a duplicate Content-Length header prevents
                    // the 1-second video freeze and ERR_RESPONSE_HEADERS_MULTIPLE_CONTENT_LENGTH on seeks!
                    FileInputStream fis = new FileInputStream(file);
                    respHeaders.put("Content-Range", "bytes " + start + "-" + end + "/" + fileLen);
                    return new WebResourceResponse(mime, null, 206, "Partial Content", respHeaders, fis);
                }
            }

            FileInputStream fis = new FileInputStream(file);
            return new WebResourceResponse(mime, null, 200, "OK", respHeaders, fis);
        } catch (Exception e) {
            return notFoundResponse();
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
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".opus") || lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        return "application/octet-stream";
    }

    private void copyUriToFile(Uri uri, File dest) throws IOException {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IOException("Não foi possível abrir o arquivo escolhido.");
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.getFD().sync();
        }
        if (!tmp.renameTo(dest)) {
            try (FileInputStream fis = new FileInputStream(tmp);
                 FileOutputStream fos = new FileOutputStream(dest)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private String queryDisplayName(Uri uri, String fallback) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) {
                    return n.replaceAll("\\.[a-zA-Z0-9]+$", "");
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        return fallback;
    }

    @SuppressWarnings("deprecation")
    private Uri extractSharedVideoUri(Intent intent) {
        if (intent == null || intent.getBooleanExtra("__zap_handled", false)) return null;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null) return stream;
            ClipData clip = intent.getClipData();
            if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getUri() != null) {
                return clip.getItemAt(0).getUri();
            }
            return intent.getData();
        }
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null && !list.isEmpty() && list.get(0) != null) {
                return list.get(0);
            }
            ClipData clip = intent.getClipData();
            if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getUri() != null) {
                return clip.getItemAt(0).getUri();
            }
        }
        if (Intent.ACTION_VIEW.equals(action)) {
            if (intent.getData() != null) return intent.getData();
            ClipData clip = intent.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                return clip.getItemAt(0).getUri();
            }
        }
        return null;
    }

    private void handleIncomingShareIntent(Intent intent) {
        final Uri uri = extractSharedVideoUri(intent);
        if (uri == null) return;
        intent.putExtra("__zap_handled", true);

        synchronized (pendingVideoLock) {
            if (uiReady) {
                emitJs("window.__onSharedVideoLoading && window.__onSharedVideoLoading();");
            }
        }

        executor.execute(() -> {
            try {
                String title = queryDisplayName(uri, "Vídeo recebido");
                File outVideo = new File(getWorkDir(), "input_video.mp4");
                copyUriToFile(uri, outVideo);
                //noinspection ResultOfMethodCallIgnored
                new File(getWorkDir(), "custom_audio.m4a").delete();
                prepareVideoAndEmit(outVideo, title, true);
            } catch (Exception e) {
                try {
                    JSONObject err = new JSONObject();
                    err.put("ok", false);
                    err.put("error", e.getMessage() != null ? e.getMessage() : "Não foi possível abrir o vídeo compartilhado.");
                    deliverVideoReadyPayload(err);
                } catch (Exception ignored) {}
            }
        });
    }

    private void deliverVideoReadyPayload(JSONObject payload) {
        boolean emitNow;
        synchronized (pendingVideoLock) {
            emitNow = uiReady;
            if (!emitNow) {
                pendingVideoPayload = payload;
            }
        }
        if (emitNow) {
            emitJs("window.__onLocalVideoReady && window.__onLocalVideoReady(" + payload.toString() + ");");
        }
    }

    private void prepareVideoAndEmit(File videoFile, String title, boolean fromShare) {
        try {
            LocalStickerEngine.VideoMeta meta = LocalStickerEngine.probeVideo(videoFile);
            File filmstrip = new File(getWorkDir(), "filmstrip.jpg");
            boolean hasStrip = LocalStickerEngine.generateFilmstripJpeg(videoFile, filmstrip, meta.durationSec);
            long stamp = System.currentTimeMillis();

            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("videoUrl", APP_ORIGIN + "/local-work/" + videoFile.getName() + "?t=" + stamp);
            o.put("filmstripUrl", hasStrip ? APP_ORIGIN + "/local-work/filmstrip.jpg?t=" + stamp : JSONObject.NULL);
            o.put("fileBytes", videoFile.length());
            o.put("shared", fromShare);
            o.put("duration", Math.round(meta.durationSec * 100.0) / 100.0);
            o.put("width", meta.width);
            o.put("height", meta.height);
            o.put("hasAudio", meta.hasAudio);
            o.put("title", title);
            deliverVideoReadyPayload(o);
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", e.getMessage() != null ? e.getMessage() : "Erro ao ler o vídeo selecionado.");
                deliverVideoReadyPayload(err);
            } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if ((requestCode == REQ_PICK_VIDEO || requestCode == REQ_RECORD_VIDEO)) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                executor.execute(() -> {
                    try {
                        String title = queryDisplayName(uri, "Figurinha");
                        File outVideo = new File(getWorkDir(), "input_video.mp4");
                        copyUriToFile(uri, outVideo);
                        // Clear previous custom audio when choosing a new video
                        //noinspection ResultOfMethodCallIgnored
                        new File(getWorkDir(), "custom_audio.m4a").delete();
                        prepareVideoAndEmit(outVideo, title, false);
                    } catch (Exception e) {
                        try {
                            JSONObject err = new JSONObject();
                            err.put("ok", false);
                            err.put("error", e.getMessage() != null ? e.getMessage() : "Falha ao abrir vídeo.");
                            deliverVideoReadyPayload(err);
                        } catch (Exception ignored) {}
                    }
                });
            }
            return;
        }

        if (requestCode == REQ_PICK_AUDIO) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                executor.execute(() -> {
                    try {
                        String name = queryDisplayName(uri, "Áudio personalizado");
                        File outAudio = new File(getWorkDir(), "custom_audio.m4a");
                        copyUriToFile(uri, outAudio);
                        JSONObject o = new JSONObject();
                        o.put("ok", true);
                        o.put("name", name);
                        emitJs("window.__onLocalAudioReady && window.__onLocalAudioReady(" + o.toString() + ");");
                    } catch (Exception e) {
                        try {
                            JSONObject err = new JSONObject();
                            err.put("ok", false);
                            err.put("error", e.getMessage() != null ? e.getMessage() : "Falha ao carregar áudio.");
                            emitJs("window.__onLocalAudioReady && window.__onLocalAudioReady(" + err.toString() + ");");
                        } catch (Exception ignored) {}
                    }
                });
            }
            return;
        }

        if (requestCode == REQ_ADD_PACK) {
            try {
                JSONObject res = new JSONObject();
                res.put("packId", lastPackId);
                res.put("packName", lastPackName);
                res.put("userCount", lastUserCount);
                res.put("updatedInPlace", lastWasAlreadyWhitelisted);

                if (resultCode == Activity.RESULT_OK) {
                    res.put("ok", true);
                    res.put("added", true);
                    if (lastWasAlreadyWhitelisted) {
                        res.put("message", "Pack \"" + lastPackName + "\" atualizado no WhatsApp com suas " + lastUserCount + " figurinhas (mesmo pack, sem duplicar)!");
                    } else {
                        res.put("message", "Pack adicionado ao WhatsApp! Abra a aba de figurinhas e toque no ícone do ZapSticker Som.");
                    }
                } else {
                    String validationError = data != null ? data.getStringExtra("validation_error") : null;
                    if (validationError != null && !validationError.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "WhatsApp recusou o pack: " + validationError);
                    } else if (lastWasAlreadyWhitelisted) {
                        // WhatsApp queried the updated image_data_version and returned RESULT_CANCELED with no error ("Este pacote já foi adicionado")
                        res.put("ok", true);
                        res.put("added", false);
                        res.put("message", "Pack \"" + lastPackName + "\" atualizado no mesmo pack (sem duplicar — " + lastUserCount + " figurinhas)! Abra o WhatsApp. Se a figurinha nova não aparecer na hora, toque em \"Gerenciar\" nas figurinhas e volte.");
                    } else {
                        res.put("ok", false);
                        res.put("cancelled", true);
                        res.put("error", "Adição cancelada ou WhatsApp desatualizado. Atualize na Play Store e tente novamente.");
                    }
                }
                emitResultToJs(res);
                emitPacksUpdatedToJs();
            } catch (Exception ignored) {}
            return;
        }

        if (requestCode == REQ_UNKNOWN_SOURCES) {
            pendingInstallAfterPermission = false;
            if (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()) {
                launchApkInstaller();
            } else {
                GithubUpdater.ReleaseInfo rel = latestRelease;
                JSONObject s = new JSONObject();
                try {
                    s.put("state", "permission_required");
                    s.put("message", "Ative \"Permitir desta fonte\" nas configurações do Android para instalar a atualização.");
                    s.put("installedVersion", GithubUpdater.getInstalledVersionName(this));
                    s.put("installedCode", GithubUpdater.getInstalledVersionCode(this));
                    if (rel != null) {
                        s.put("release", rel.toJson(GithubUpdater.getInstalledVersionName(this), GithubUpdater.getInstalledVersionCode(this)));
                    }
                } catch (Exception ignored) {}
                emitUpdateState(s);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC_PERMISSION) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                beginMicRecordingInternal();
            } else {
                emitMicState(false, "Permita o microfone nas configurações do celular para gravar sua voz.");
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void beginMicRecordingInternal() {
        try {
            stopMicRecordingInternal(false);
            File out = new File(getWorkDir(), "custom_audio.m4a");
            micRecorder = new MediaRecorder();
            micRecorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            micRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            micRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            micRecorder.setAudioEncodingBitRate(64000);
            micRecorder.setAudioSamplingRate(44100);
            micRecorder.setMaxDuration(10000);
            micRecorder.setOutputFile(out.getAbsolutePath());
            micRecorder.prepare();
            micRecorder.start();
            isRecordingMic = true;
            emitMicState(true, null);
        } catch (Exception e) {
            isRecordingMic = false;
            emitMicState(false, "Não foi possível iniciar a gravação do microfone.");
        }
    }

    private void stopMicRecordingInternal(boolean notifyReady) {
        if (micRecorder == null) return;
        try {
            if (isRecordingMic) micRecorder.stop();
        } catch (Exception ignored) {}
        try { micRecorder.reset(); } catch (Exception ignored) {}
        try { micRecorder.release(); } catch (Exception ignored) {}
        micRecorder = null;
        isRecordingMic = false;
        emitMicState(false, null);
        if (notifyReady) {
            File out = new File(getWorkDir(), "custom_audio.m4a");
            if (out.exists() && out.length() > 128) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("name", "Voz gravada ✓");
                    emitJs("window.__onLocalAudioReady && window.__onLocalAudioReady(" + o.toString() + ");");
                } catch (Exception ignored) {}
            }
        }
    }

    private void emitMicState(boolean recording, String error) {
        try {
            JSONObject o = new JSONObject();
            o.put("recording", recording);
            if (error != null) o.put("error", error);
            emitJs("window.__onMicState && window.__onMicState(" + o.toString() + ");");
        } catch (Exception ignored) {}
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
        updateDownloadCancelled.set(true);
        stopMicRecordingInternal(false);
        executor.shutdownNow();
        updateExecutor.shutdownNow();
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
                getContentResolver().notifyChange(StickerContentProvider.buildSingleMetadataUri(packId), null);
                getContentResolver().notifyChange(StickerContentProvider.buildStickersUri(packId), null);
            }
        } catch (Exception ignored) {}
    }

    private void emitJs(final String js) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private void emitResultToJs(final JSONObject payload) {
        emitJs("window.__onAndroidStickerResult && window.__onAndroidStickerResult(" + payload.toString() + ");");
    }

    private void emitPacksUpdatedToJs() {
        executor.execute(() -> {
            final String packsJson = StickerStore.getPacksSummaryJson(MainActivity.this, APP_ORIGIN);
            emitJs("window.__onAndroidPacksUpdated && window.__onAndroidPacksUpdated(" + packsJson + ");");
        });
    }

    private void emitUpdateState(final JSONObject payload) {
        emitJs("window.__onAppUpdateState && window.__onAppUpdateState(" + payload.toString() + ");");
    }

    private JSONObject baseUpdatePayload(String stateName) {
        JSONObject o = new JSONObject();
        try {
            String curName = GithubUpdater.getInstalledVersionName(this);
            long curCode = GithubUpdater.getInstalledVersionCode(this);
            o.put("state", stateName);
            o.put("installedVersion", curName);
            o.put("installedCode", curCode);
            o.put("autoUpdateEnabled", GithubUpdater.isAutoCheckEnabled(this));
            o.put("repoReleasesUrl", GithubUpdater.REPO_RELEASES_URL);
            GithubUpdater.ReleaseInfo rel = latestRelease;
            if (rel != null) {
                o.put("release", rel.toJson(curName, curCode));
            }
        } catch (Exception ignored) {}
        return o;
    }

    private void runUpdateCheck(final boolean manual) {
        if (updateCheckInFlight) return;
        if (updateDownloadInFlight) return;
        updateCheckInFlight = true;

        if (manual) {
            JSONObject checking = baseUpdatePayload("checking");
            try {
                checking.put("manual", true);
                checking.put("message", "Consultando lançamentos no GitHub...");
            } catch (Exception ignored) {}
            emitUpdateState(checking);
        }

        updateExecutor.execute(() -> {
            try {
                String curName = GithubUpdater.getInstalledVersionName(MainActivity.this);
                long curCode = GithubUpdater.getInstalledVersionCode(MainActivity.this);
                GithubUpdater.ReleaseInfo rel = GithubUpdater.fetchLatestRelease(MainActivity.this);
                boolean newer = GithubUpdater.isNewer(rel, curName, curCode);
                if (newer) {
                    latestRelease = rel;
                    boolean cached = GithubUpdater.isCachedApkValidForRelease(MainActivity.this, rel);
                    JSONObject o = baseUpdatePayload(cached ? "ready_to_install" : "available");
                    o.put("manual", manual);
                    o.put("cached", cached);
                    o.put("message", cached
                            ? "A versão " + rel.tagName + " já está baixada e verificada. Toque para instalar!"
                            : "Nova versão " + rel.tagName + " disponível no GitHub.");
                    emitUpdateState(o);
                } else {
                    latestRelease = null;
                    if (manual) {
                        JSONObject o = baseUpdatePayload("up_to_date");
                        o.put("manual", true);
                        o.put("message", "Você já está usando a versão mais recente (v" + curName + ").");
                        emitUpdateState(o);
                    }
                }
            } catch (Exception e) {
                if (manual) {
                    String errMsg = e.getMessage() != null ? e.getMessage() : "Sem conexão com o GitHub agora.";
                    boolean looksOffline = e instanceof java.net.UnknownHostException
                            || e instanceof java.net.ConnectException
                            || e instanceof java.net.SocketTimeoutException;
                    JSONObject o = baseUpdatePayload(looksOffline ? "offline" : "error");
                    try {
                        o.put("manual", true);
                        o.put("message", looksOffline
                                ? "Sem internet para buscar atualizações agora. Você pode continuar criando figurinhas offline normalmente."
                                : errMsg);
                    } catch (Exception ignored) {}
                    emitUpdateState(o);
                }
            } finally {
                updateCheckInFlight = false;
            }
        });
    }

    private void runUpdateDownload() {
        final GithubUpdater.ReleaseInfo rel = latestRelease;
        if (rel == null) {
            runUpdateCheck(true);
            return;
        }
        if (updateDownloadInFlight) return;

        updateDownloadCancelled.set(false);
        updateDownloadInFlight = true;

        JSONObject start = baseUpdatePayload("downloading");
        try {
            start.put("percent", 0);
            start.put("downloadedBytes", 0L);
            start.put("totalBytes", rel.apkSizeBytes);
            start.put("message", "Baixando " + rel.tagName + " do GitHub...");
        } catch (Exception ignored) {}
        emitUpdateState(start);

        updateExecutor.execute(() -> {
            try {
                GithubUpdater.downloadAndVerifyApk(
                        MainActivity.this,
                        rel,
                        updateDownloadCancelled,
                        (percent, downloadedBytes, totalBytes) -> {
                            JSONObject p = baseUpdatePayload("downloading");
                            try {
                                p.put("percent", percent);
                                p.put("downloadedBytes", downloadedBytes);
                                p.put("totalBytes", totalBytes);
                                p.put("message", percent >= 100
                                        ? "Verificando integridade do APK..."
                                        : "Baixando " + rel.tagName + " do GitHub...");
                            } catch (Exception ignored) {}
                            emitUpdateState(p);
                        }
                );
                updateDownloadInFlight = false;
                mainHandler.post(this::triggerApkInstallOrPermission);
            } catch (GithubUpdater.CancelledException ce) {
                updateDownloadInFlight = false;
                JSONObject c = baseUpdatePayload("cancelled");
                try {
                    c.put("message", "Download cancelado. Toque em Baixar quando quiser tentar novamente.");
                } catch (Exception ignored) {}
                emitUpdateState(c);
            } catch (Exception e) {
                updateDownloadInFlight = false;
                JSONObject err = baseUpdatePayload("error");
                try {
                    err.put("message", e.getMessage() != null ? e.getMessage() : "Falha ao baixar a atualização.");
                } catch (Exception ignored) {}
                emitUpdateState(err);
            }
        });
    }

    private void triggerApkInstallOrPermission() {
        File apkFile = ApkUpdateProvider.getUpdateApkFile(this);
        if (!apkFile.exists() || !apkFile.isFile()) {
            runUpdateDownload();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            JSONObject p = baseUpdatePayload("permission_required");
            try {
                p.put("message", "Download concluído e verificado! Na próxima tela, ative \"Permitir desta fonte\" para instalar a atualização.");
            } catch (Exception ignored) {}
            emitUpdateState(p);
            return;
        }
        launchApkInstaller();
    }

    private void launchApkInstaller() {
        try {
            File apkFile = ApkUpdateProvider.getUpdateApkFile(this);
            if (!apkFile.exists() || !apkFile.isFile()) {
                JSONObject err = baseUpdatePayload("error");
                err.put("message", "Arquivo de atualização não encontrado. Baixe novamente.");
                emitUpdateState(err);
                return;
            }
            Uri apkUri = ApkUpdateProvider.getApkUri();
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.setClipData(ClipData.newRawUri("ZapStickerSom", apkUri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);

            JSONObject ready = baseUpdatePayload("ready_to_install");
            ready.put("message", "Instalador do Android aberto. Confirme para atualizar mantendo todos os seus packs.");
            emitUpdateState(ready);
        } catch (Exception e) {
            JSONObject err = baseUpdatePayload("error");
            try {
                err.put("message", "Não foi possível abrir o instalador do Android. Tente baixar pelo GitHub.");
            } catch (Exception ignored) {}
            emitUpdateState(err);
        }
    }

    private final class AndroidStickerBridge {
        @JavascriptInterface
        public boolean isNativeApp() { return true; }

        @JavascriptInterface
        public void notifyUiReady() {
            JSONObject pending;
            synchronized (pendingVideoLock) {
                uiReady = true;
                pending = pendingVideoPayload;
                pendingVideoPayload = null;
            }
            if (pending != null) {
                emitJs("window.__onLocalVideoReady && window.__onLocalVideoReady(" + pending.toString() + ");");
            } else if (GithubUpdater.shouldRunAutoCheck(MainActivity.this)) {
                mainHandler.postDelayed(() -> runUpdateCheck(false), 1200L);
            }
        }

        @JavascriptInterface
        public void setCanHandleBack(boolean canHandle) { canJsHandleBack = canHandle; }

        @JavascriptInterface
        public void hapticTick() {
            mainHandler.post(() -> {
                if (rootLayout != null) rootLayout.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            });
        }

        @JavascriptInterface
        public void hapticSuccess() {
            mainHandler.post(() -> {
                if (rootLayout != null) rootLayout.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            });
        }

        @JavascriptInterface
        public void pickVideo() {
            mainHandler.post(() -> {
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("video/*");
                try {
                    startActivityForResult(Intent.createChooser(intent, "Escolher vídeo"), REQ_PICK_VIDEO);
                } catch (ActivityNotFoundException ignored) {}
            });
        }

        @JavascriptInterface
        public void recordVideo() {
            mainHandler.post(() -> {
                Intent intent = new Intent(MediaStore.ACTION_VIDEO_CAPTURE);
                intent.putExtra(MediaStore.EXTRA_DURATION_LIMIT, 15);
                try {
                    startActivityForResult(intent, REQ_RECORD_VIDEO);
                } catch (ActivityNotFoundException e) {
                    pickVideo();
                }
            });
        }

        @JavascriptInterface
        public void loadDemoVideo() {
            executor.execute(() -> {
                try {
                    File outVideo = new File(getWorkDir(), "input_video.mp4");
                    try (InputStream in = getAssets().open("defaults/demo_sample.mp4");
                         FileOutputStream out = new FileOutputStream(outVideo)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                        out.getFD().sync();
                    }
                    //noinspection ResultOfMethodCallIgnored
                    new File(getWorkDir(), "custom_audio.m4a").delete();
                    prepareVideoAndEmit(outVideo, "Exemplo", false);
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", "Falha ao abrir vídeo exemplo offline.");
                        deliverVideoReadyPayload(err);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void pickAudio() {
            mainHandler.post(() -> {
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("audio/*");
                try {
                    startActivityForResult(Intent.createChooser(intent, "Escolher áudio"), REQ_PICK_AUDIO);
                } catch (ActivityNotFoundException ignored) {}
            });
        }

        @JavascriptInterface
        public void clearCustomAudio() {
            executor.execute(() -> {
                //noinspection ResultOfMethodCallIgnored
                new File(getWorkDir(), "custom_audio.m4a").delete();
            });
        }

        @JavascriptInterface
        public void startMicRecording() {
            mainHandler.post(() -> {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC_PERMISSION);
                } else {
                    beginMicRecordingInternal();
                }
            });
        }

        @JavascriptInterface
        public void stopMicRecording() {
            mainHandler.post(() -> stopMicRecordingInternal(true));
        }

        @JavascriptInterface
        public void startLocalStickerJob(final String paramsJson) {
            executor.execute(() -> {
                try {
                    JSONObject params = new JSONObject(paramsJson);
                    File videoFile = new File(getWorkDir(), "input_video.mp4");
                    File customAudio = new File(getWorkDir(), "custom_audio.m4a");
                    LocalStickerEngine.process(
                            MainActivity.this,
                            videoFile,
                            customAudio.exists() ? customAudio : null,
                            params,
                            APP_ORIGIN,
                            new LocalStickerEngine.Callback() {
                                @Override
                                public void onProgress(int percent, int stepIndex, String stepLabel, float elapsedSec) {
                                    try {
                                        JSONObject p = new JSONObject();
                                        p.put("percent", percent);
                                        p.put("stepIndex", stepIndex);
                                        p.put("stepLabel", stepLabel);
                                        p.put("elapsedSec", Math.round(elapsedSec * 10.0) / 10.0);
                                        emitJs("window.__onLocalJobProgress && window.__onLocalJobProgress(" + p.toString() + ");");
                                    } catch (Exception ignored) {}
                                }

                                @Override
                                public void onDone(JSONObject resultJson) {
                                    emitJs("window.__onLocalJobDone && window.__onLocalJobDone(" + resultJson.toString() + ");");
                                }

                                @Override
                                public void onError(String message) {
                                    try {
                                        JSONObject err = new JSONObject();
                                        err.put("error", message);
                                        emitJs("window.__onLocalJobError && window.__onLocalJobError(" + err.toString() + ");");
                                    } catch (Exception ignored) {}
                                }
                            }
                    );
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Erro ao processar figurinha.");
                        emitJs("window.__onLocalJobError && window.__onLocalJobError(" + err.toString() + ");");
                    } catch (Exception ignored) {}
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
                for (StickerStore.PackRecord p : allPacks) totalStickers += p.userStickers.size();

                JSONObject o = new JSONObject();
                o.put("appVersion", GithubUpdater.getInstalledVersionName(MainActivity.this));
                o.put("appVersionCode", GithubUpdater.getInstalledVersionCode(MainActivity.this));
                o.put("autoUpdateEnabled", GithubUpdater.isAutoCheckEnabled(MainActivity.this));
                o.put("repoUrl", GithubUpdater.REPO_RELEASES_URL);
                o.put("offlineEngine", true);
                o.put("whatsappInstalled", hasConsumer || hasSmb);
                o.put("whatsappConsumer", hasConsumer);
                o.put("whatsappBusiness", hasSmb);
                o.put("totalPacks", allPacks.size());
                o.put("totalStickers", totalStickers);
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
        public void addDraftStickerToWhatsApp(final String jsonStr) {
            executor.execute(() -> {
                try {
                    JSONObject req = new JSONObject(jsonStr);
                    String title = req.optString("title", "Figurinha");
                    String packName = req.optString("packName", "ZapSticker Som");
                    String targetPackId = req.has("targetPackId") && !req.isNull("targetPackId")
                            ? req.optString("targetPackId", null) : null;
                    boolean createNewPack = req.optBoolean("createNewPack", false);
                    boolean hasAudio = req.optBoolean("hasAudio", false);

                    File draftDir = getDraftDir();
                    File webpFile = new File(draftDir, "draft_sticker.webp");
                    File soundFile = hasAudio ? new File(draftDir, "draft_sound.m4a") : null;
                    File trayFile = new File(draftDir, "draft_tray.png");

                    StickerStore.AddResult added = StickerStore.addStickerFromLocalFiles(
                            MainActivity.this,
                            targetPackId,
                            packName,
                            title,
                            webpFile,
                            soundFile,
                            trayFile,
                            createNewPack
                    );

                    notifyPackChanged(added.packId);
                    lastPackId = added.packId;
                    lastPackName = added.packName;
                    lastUserCount = added.userCount;
                    lastWasAlreadyWhitelisted = added.alreadyWhitelisted;

                    emitPacksUpdatedToJs();
                    mainHandler.post(() -> launchWhatsAppIntent(added));
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Erro ao salvar figurinha.");
                        emitResultToJs(err);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void pushPackToWhatsApp(final String packId) {
            executor.execute(() -> {
                try {
                    StickerStore.AddResult res = StickerStore.preparePackForWhatsAppPush(MainActivity.this, packId);
                    if (res == null) {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", "Pack não encontrado neste celular.");
                        emitResultToJs(err);
                        return;
                    }
                    notifyPackChanged(res.packId);
                    lastPackId = res.packId;
                    lastPackName = res.packName;
                    lastUserCount = res.userCount;
                    lastWasAlreadyWhitelisted = res.alreadyWhitelisted;
                    emitPacksUpdatedToJs();
                    mainHandler.post(() -> launchWhatsAppIntent(res));
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Erro ao enviar pack ao WhatsApp.");
                        emitResultToJs(err);
                    } catch (Exception ignored) {}
                }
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

        @JavascriptInterface
        public String getUpdateConfigJson() {
            JSONObject o = new JSONObject();
            try {
                String curName = GithubUpdater.getInstalledVersionName(MainActivity.this);
                long curCode = GithubUpdater.getInstalledVersionCode(MainActivity.this);
                o.put("installedVersion", curName);
                o.put("installedCode", curCode);
                o.put("autoUpdateEnabled", GithubUpdater.isAutoCheckEnabled(MainActivity.this));
                o.put("repoReleasesUrl", GithubUpdater.REPO_RELEASES_URL);
                GithubUpdater.ReleaseInfo rel = latestRelease;
                if (rel != null) {
                    o.put("latestRelease", rel.toJson(curName, curCode));
                    o.put("cached", GithubUpdater.isCachedApkValidForRelease(MainActivity.this, rel));
                }
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public void checkForUpdates(final boolean manual) {
            runUpdateCheck(manual);
        }

        @JavascriptInterface
        public void startUpdateDownload() {
            mainHandler.post(MainActivity.this::runUpdateDownload);
        }

        @JavascriptInterface
        public void cancelUpdateDownload() {
            updateDownloadCancelled.set(true);
        }

        @JavascriptInterface
        public void installDownloadedUpdate() {
            mainHandler.post(MainActivity.this::triggerApkInstallOrPermission);
        }

        @JavascriptInterface
        public void openUnknownSourcesSettings() {
            mainHandler.post(() -> {
                if (Build.VERSION.SDK_INT < 26) {
                    launchApkInstaller();
                    return;
                }
                pendingInstallAfterPermission = true;
                try {
                    Intent intent = new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())
                    );
                    startActivityForResult(intent, REQ_UNKNOWN_SOURCES);
                } catch (Exception e) {
                    pendingInstallAfterPermission = false;
                    JSONObject err = baseUpdatePayload("error");
                    try {
                        err.put("message", "Abra as configurações do celular e permita instalar apps desconhecidos para o ZapSticker Som.");
                    } catch (Exception ignored) {}
                    emitUpdateState(err);
                }
            });
        }

        @JavascriptInterface
        public void setAutoUpdateEnabled(final boolean enabled) {
            GithubUpdater.setAutoCheckEnabled(MainActivity.this, enabled);
        }

        @JavascriptInterface
        public void openExternalUrl(final String url) {
            if (url == null) return;
            final String clean = url.trim();
            if (!clean.startsWith("https://github.com/Advansoftware/zapsticker-som")) return;
            mainHandler.post(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(clean)));
                } catch (Exception ignored) {}
            });
        }
    }

    private void launchWhatsAppIntent(StickerStore.AddResult added) {
        PackageManager pm = getPackageManager();
        boolean hasConsumer = WhitelistCheck.isWhatsAppConsumerAppInstalled(pm);
        boolean hasSmb = WhitelistCheck.isWhatsAppSmbAppInstalled(pm);

        if (!hasConsumer && !hasSmb) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "WhatsApp não encontrado neste celular.");
                emitResultToJs(err);
            } catch (Exception ignored) {}
            return;
        }

        Intent intent = new Intent();
        intent.setAction("com.whatsapp.intent.action.ENABLE_STICKER_PACK");
        intent.putExtra("sticker_pack_id", added.packId);
        intent.putExtra("sticker_pack_authority", StickerContentProvider.AUTHORITY);
        intent.putExtra("sticker_pack_name", added.packName);

        boolean consumerHas = hasConsumer && WhitelistCheck.isStickerPackWhitelistedInConsumer(this, added.packId);
        boolean smbHas = hasSmb && WhitelistCheck.isStickerPackWhitelistedInSmb(this, added.packId);

        try {
            if (hasConsumer && !hasSmb) {
                lastWasAlreadyWhitelisted = consumerHas;
                intent.setPackage(WhitelistCheck.CONSUMER_WHATSAPP_PACKAGE_NAME);
                startActivityForResult(intent, REQ_ADD_PACK);
            } else if (!hasConsumer && hasSmb) {
                lastWasAlreadyWhitelisted = smbHas;
                intent.setPackage(WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME);
                startActivityForResult(intent, REQ_ADD_PACK);
            } else if (!consumerHas && smbHas) {
                lastWasAlreadyWhitelisted = false;
                intent.setPackage(WhitelistCheck.CONSUMER_WHATSAPP_PACKAGE_NAME);
                startActivityForResult(intent, REQ_ADD_PACK);
            } else if (consumerHas && !smbHas) {
                lastWasAlreadyWhitelisted = false;
                intent.setPackage(WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME);
                startActivityForResult(intent, REQ_ADD_PACK);
            } else {
                lastWasAlreadyWhitelisted = consumerHas && smbHas;
                startActivityForResult(
                        Intent.createChooser(intent, lastWasAlreadyWhitelisted ? "Atualizar no WhatsApp" : "Adicionar ao WhatsApp"),
                        REQ_ADD_PACK
                );
            }
        } catch (ActivityNotFoundException e) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "Não foi possível abrir o WhatsApp. Verifique se o app está atualizado na Play Store.");
                emitResultToJs(err);
            } catch (Exception ignored) {}
        }
    }
}
