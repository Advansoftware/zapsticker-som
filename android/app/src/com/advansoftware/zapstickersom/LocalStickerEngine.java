package com.advansoftware.zapstickersom;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.text.TextUtils;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 100% on-device animated WhatsApp sound sticker engine (zero cloud / zero internet).
 * Extracts frames via MediaMetadataRetriever, renders crop/zoom/pan/mask/captions on Canvas,
 * compresses per-frame WebP via Bitmap.compress, muxes RFC 9649 animated WebP (< 488 KiB),
 * and produces edit-list-free M4A audio (<= 256 KiB, <= 10s) via LocalAudioProcessor.
 */
final class LocalStickerEngine {
    static final int STICKER_PX = 512;
    static final int MAX_WEBP_BYTES = 488 * 1024;
    static final int TRAY_PX = 96;

    interface Callback {
        void onProgress(int percent, int stepIndex, String stepLabel, float elapsedSec);
        void onDone(JSONObject resultJson);
        void onError(String message);
    }

    static final class VideoMeta {
        final double durationSec;
        final int width;
        final int height;
        final boolean hasAudio;

        VideoMeta(double durationSec, int width, int height, boolean hasAudio) {
            this.durationSec = durationSec;
            this.width = width;
            this.height = height;
            this.hasAudio = hasAudio;
        }
    }

    private LocalStickerEngine() {}

    static VideoMeta probeVideo(File videoFile) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(videoFile.getAbsolutePath());
            long durMs = parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 4000L);
            int w = (int) parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), 512L);
            int h = (int) parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT), 512L);
            int rot = (int) (Math.abs(parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION), 0L)) % 360);
            String hasAudioStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO);
            boolean hasAudio = "yes".equalsIgnoreCase(hasAudioStr);
            if (rot == 90 || rot == 270) {
                int tmp = w;
                w = h;
                h = tmp;
            }
            return new VideoMeta(Math.max(0.2, durMs / 1000.0), Math.max(1, w), Math.max(1, h), hasAudio);
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
    }

    static boolean generateFilmstripJpeg(File videoFile, File outJpeg, double durationSec) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        int count = 10;
        int cellW = 64;
        int cellH = 60;
        Bitmap strip = Bitmap.createBitmap(count * cellW, cellH, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(strip);
        canvas.drawColor(Color.parseColor("#1A202C"));
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

        try {
            mmr.setDataSource(videoFile.getAbsolutePath());
            double safeDur = Math.max(0.3, durationSec);
            for (int i = 0; i < count; i++) {
                double tSec = Math.min(safeDur - 0.05, ((i + 0.5) / count) * safeDur);
                long tUs = Math.max(0L, Math.round(tSec * 1_000_000.0));
                Bitmap frame = fetchScaledFrame(mmr, tUs, 160);
                if (frame != null) {
                    drawCenterCrop(canvas, frame, new Rect(i * cellW, 0, (i + 1) * cellW, cellH), paint);
                    frame.recycle();
                }
            }
            File parent = outJpeg.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            try (FileOutputStream fos = new FileOutputStream(outJpeg)) {
                strip.compress(Bitmap.CompressFormat.JPEG, 78, fos);
                fos.getFD().sync();
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            strip.recycle();
            try { mmr.release(); } catch (Exception ignored) {}
        }
    }

    static void process(
            Context context,
            File videoFile,
            File customAudioFile,
            JSONObject params,
            String localOrigin,
            Callback cb
    ) {
        long t0 = System.currentTimeMillis();
        try {
            if (videoFile == null || !videoFile.exists()) {
                throw new IOException("Vídeo não encontrado no celular. Escolha o vídeo novamente.");
            }

            VideoMeta meta = probeVideo(videoFile);
            double startSec = clamp(params.optDouble("startTime", 0.0), 0.0, Math.max(0.0, meta.durationSec - 0.2));
            double speed = clamp(params.optDouble("speed", 1.0), 0.75, 2.0);
            double maxRemaining = Math.max(0.5, meta.durationSec - startSec);
            double clipDurSec = clamp(params.optDouble("duration", 5.0), 0.5, Math.min(maxRemaining, 15.0));
            if (clipDurSec / speed > 9.5) {
                clipDurSec = 9.5 * speed;
            }
            double finalDurSec = Math.max(0.5, clipDurSec / speed);

            String fitMode = params.optString("fitMode", "cover");
            boolean isContain = "contain".equals(fitMode);
            double zoom = clamp(params.optDouble("zoom", 1.0), 1.0, 3.0);
            double panX = clamp(params.optDouble("panX", 0.0), -1.0, 1.0);
            double panY = clamp(params.optDouble("panY", 0.0), -1.0, 1.0);
            String shape = isContain ? "square" : params.optString("shape", "rounded");
            String topText = params.optString("topText", "").trim();
            String bottomText = params.optString("bottomText", "").trim();
            String textStyle = params.optString("textStyle", "meme");
            boolean audioEnabled = params.optBoolean("audioEnabled", true);
            String voiceEffect = params.optString("voiceEffect", "normal");
            String rawTitle = params.optString("stickerTitle", "Figurinha");

            File draftDir = new File(context.getCacheDir(), "draft");
            if (!draftDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                draftDir.mkdirs();
            }
            File trayFile = new File(draftDir, "draft_tray.png");
            File soundFile = new File(draftDir, "draft_sound.m4a");
            File webpFile = new File(draftDir, "draft_sticker.webp");
            //noinspection ResultOfMethodCallIgnored
            soundFile.delete();

            // STAGE 1 (0 -> 14%): Tray Icon & Prep
            emitProgress(cb, t0, 5, 1, "Etapa 1/4 · Preparando recorte 512×512...");
            generateTrayIcon(videoFile, trayFile, startSec);
            emitProgress(cb, t0, 14, 2, "Etapa 2/4 · Processando áudio no celular...");

            // STAGE 2 (14 -> 36%): On-device Audio Processing (M4A edit-list-free)
            LocalAudioProcessor.AudioResult audioResult = null;
            if (audioEnabled) {
                boolean hasCustom = customAudioFile != null && customAudioFile.exists() && customAudioFile.length() > 128;
                File audioSource = hasCustom ? customAudioFile : videoFile;
                double audioStart = hasCustom ? 0.0 : startSec;
                double audioDur = hasCustom ? finalDurSec : clipDurSec;
                double audioSpeed = hasCustom ? 1.0 : speed;
                if (hasCustom || meta.hasAudio) {
                    try {
                        audioResult = LocalAudioProcessor.processToM4a(
                                audioSource,
                                soundFile,
                                audioStart,
                                audioDur,
                                audioSpeed,
                                voiceEffect,
                                (r, label) -> emitProgress(cb, t0, Math.round(14 + r * 22), 2, label)
                        );
                    } catch (Exception audioErr) {
                        // Fall back cleanly if an exotic audio track cannot be decoded
                        audioResult = null;
                        //noinspection ResultOfMethodCallIgnored
                        soundFile.delete();
                    }
                }
            }

            // STAGE 3 (36 -> 94%): Frame Extraction, Canvas Compositing & Animated WebP (< 488 KiB)
            int initialFps = finalDurSec <= 3.5 ? 12 : (finalDurSec <= 6.5 ? 10 : 8);
            int initialQ = finalDurSec <= 3.5 ? 66 : (finalDurSec <= 6.5 ? 50 : 38);
            int frameCount = Math.max(4, Math.min(80, (int) Math.round(finalDurSec * initialFps)));
            int baseFrameMs = Math.max(40, (int) Math.round((finalDurSec * 1000.0) / frameCount));

            emitProgress(cb, t0, 38, 3, "Etapa 3/4 · Renderizando quadros no celular...");

            // Render frames & keep compressed byte[] list; recycle full-res Bitmaps immediately for low RAM!
            List<byte[]> encodedFrames = new ArrayList<>(frameCount);
            List<Bitmap> smallCache = new ArrayList<>(frameCount); // used only if re-encoding needed
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            Bitmap canvasBmp = Bitmap.createBitmap(STICKER_PX, STICKER_PX, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(canvasBmp);
            Bitmap maskBmp = buildShapeMask(shape, isContain);
            Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));

            byte[] webpBytes = null;
            int finalFps = initialFps;

            try {
                mmr.setDataSource(videoFile.getAbsolutePath());
                for (int i = 0; i < frameCount; i++) {
                    double frac = frameCount > 1 ? i / (double) (frameCount - 1) : 0.0;
                    double tSec = startSec + frac * clipDurSec;
                    long tUs = Math.max(0L, Math.round(tSec * 1_000_000.0));
                    Bitmap raw = fetchScaledFrame(mmr, tUs, 640);
                    if (raw == null && i > 0 && !smallCache.isEmpty()) {
                        // Reuse last valid frame cleanly if decoder skips a timestamp
                        Bitmap prev = smallCache.get(smallCache.size() - 1);
                        encodedFrames.add(compressWebp(prev, initialQ));
                        continue;
                    }
                    if (raw == null) continue;

                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                    drawFramedVideo(canvas, raw, isContain, zoom, panX, panY, imgPaint);
                    raw.recycle();

                    drawShapeBorder(canvas, shape, isContain);
                    drawCaption(canvas, topText, true, textStyle);
                    drawCaption(canvas, bottomText, false, textStyle);

                    if (maskBmp != null) {
                        canvas.drawBitmap(maskBmp, 0, 0, maskPaint);
                    }

                    encodedFrames.add(compressWebp(canvasBmp, initialQ));
                    // Keep scaled-down? Better yet keep up to 480 KB budget by saving immutable copy only if needed
                    if (i % 1 == 0 && frameCount <= 45) {
                        smallCache.add(canvasBmp.copy(Bitmap.Config.ARGB_8888, false));
                    }

                    int pct = 38 + Math.round(((i + 1) / (float) frameCount) * 44f);
                    emitProgress(cb, t0, pct, 3, "Etapa 3/4 · Quadro " + (i + 1) + "/" + frameCount + "...");
                }

                if (encodedFrames.size() < 2) {
                    throw new IOException("Não foi possível extrair quadros suficientes desse vídeo.");
                }

                webpBytes = AnimatedWebpMuxer.mux(encodedFrames, STICKER_PX, STICKER_PX, baseFrameMs);

                // Adaptive size-budget compression passes if > 488 KiB
                int[] fallbackQualities = new int[]{34, 24, 16};
                int[] fallbackSteps = new int[]{1, 2, 2};
                int attempt = 0;

                while (webpBytes.length > MAX_WEBP_BYTES && attempt < fallbackQualities.length) {
                    int q = fallbackQualities[attempt];
                    int stride = fallbackSteps[attempt];
                    emitProgress(cb, t0, 84 + attempt * 3, 3, "Etapa 3/4 · Ajustando peso (< 500 KB)...");

                    List<byte[]> retryFrames = new ArrayList<>();
                    if (!smallCache.isEmpty()) {
                        for (int i = 0; i < smallCache.size(); i += stride) {
                            retryFrames.add(compressWebp(smallCache.get(i), q));
                        }
                        if (retryFrames.size() < 2 && smallCache.size() >= 2) {
                            retryFrames.clear();
                            retryFrames.add(compressWebp(smallCache.get(0), q));
                            retryFrames.add(compressWebp(smallCache.get(smallCache.size() - 1), q));
                        }
                        int adjustedMs = Math.max(40, (int) Math.round((finalDurSec * 1000.0) / retryFrames.size()));
                        webpBytes = AnimatedWebpMuxer.mux(retryFrames, STICKER_PX, STICKER_PX, adjustedMs);
                        finalFps = Math.max(3, (int) Math.round(retryFrames.size() / finalDurSec));
                    } else {
                        // Drop frames evenly without re-decoding
                        for (int i = 0; i < encodedFrames.size(); i += 2) {
                            retryFrames.add(encodedFrames.get(i));
                        }
                        if (retryFrames.size() >= 2) {
                            encodedFrames = retryFrames;
                            int adjustedMs = Math.max(40, (int) Math.round((finalDurSec * 1000.0) / encodedFrames.size()));
                            webpBytes = AnimatedWebpMuxer.mux(encodedFrames, STICKER_PX, STICKER_PX, adjustedMs);
                            finalFps = Math.max(3, (int) Math.round(encodedFrames.size() / finalDurSec));
                        } else {
                            break;
                        }
                    }
                    attempt++;
                }

                // If STILL > 488 KiB after dropping & low quality, re-decode a lean 6-fps q18 fallback directly
                if (webpBytes.length > MAX_WEBP_BYTES) {
                    emitProgress(cb, t0, 91, 3, "Etapa 3/4 · Compactação extra (< 500 KB)...");
                    int leanCount = Math.max(4, Math.min(28, (int) Math.round(finalDurSec * 5)));
                    List<byte[]> leanFrames = new ArrayList<>(leanCount);
                    for (int i = 0; i < leanCount; i++) {
                        double frac = leanCount > 1 ? i / (double) (leanCount - 1) : 0.0;
                        long tUs = Math.max(0L, Math.round((startSec + frac * clipDurSec) * 1_000_000.0));
                        Bitmap raw = fetchScaledFrame(mmr, tUs, 512);
                        if (raw == null) continue;
                        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                        drawFramedVideo(canvas, raw, isContain, zoom, panX, panY, imgPaint);
                        raw.recycle();
                        drawShapeBorder(canvas, shape, isContain);
                        drawCaption(canvas, topText, true, textStyle);
                        drawCaption(canvas, bottomText, false, textStyle);
                        if (maskBmp != null) canvas.drawBitmap(maskBmp, 0, 0, maskPaint);
                        leanFrames.add(compressWebp(canvasBmp, 16));
                    }
                    if (leanFrames.size() >= 2) {
                        int leanMs = Math.max(40, (int) Math.round((finalDurSec * 1000.0) / leanFrames.size()));
                        webpBytes = AnimatedWebpMuxer.mux(leanFrames, STICKER_PX, STICKER_PX, leanMs);
                        finalFps = Math.max(2, (int) Math.round(leanFrames.size() / finalDurSec));
                    }
                }
            } finally {
                for (Bitmap b : smallCache) b.recycle();
                if (maskBmp != null) maskBmp.recycle();
                canvasBmp.recycle();
                try { mmr.release(); } catch (Exception ignored) {}
            }

            // STAGE 4 (94 -> 100%): Write & Validate against Meta Dec 2026 spec
            emitProgress(cb, t0, 96, 4, "Etapa 4/4 · Validando padrão oficial do WhatsApp...");
            StickerStore.validateWebp(webpBytes);
            try (FileOutputStream fos = new FileOutputStream(webpFile)) {
                fos.write(webpBytes);
                fos.getFD().sync();
            }

            long stamp = System.currentTimeMillis();
            boolean hasSound = audioResult != null && soundFile.exists();
            String safeTitle = TextUtils.isEmpty(rawTitle) ? "Figurinha" : rawTitle.trim();
            if (safeTitle.length() > 48) safeTitle = safeTitle.substring(0, 48);

            JSONObject specs = new JSONObject();
            specs.put("width", STICKER_PX);
            specs.put("height", STICKER_PX);
            specs.put("webpKb", Math.round((webpBytes.length / 1024.0) * 10.0) / 10.0);
            specs.put("soundKb", hasSound ? Math.round((audioResult.bytes / 1024.0) * 10.0) / 10.0 : 0);
            specs.put("soundDurationMs", hasSound ? audioResult.durationMs : 0);
            specs.put("durationSec", Math.round(finalDurSec * 10.0) / 10.0);
            specs.put("fps", finalFps);
            specs.put("hasAudio", hasSound);
            specs.put("whatsappValid", true);

            JSONObject result = new JSONObject();
            result.put("title", safeTitle);
            result.put("webpUrl", localOrigin + "/local-draft/draft_sticker.webp?t=" + stamp);
            result.put("soundUrl", hasSound ? localOrigin + "/local-draft/draft_sound.m4a?t=" + stamp : JSONObject.NULL);
            result.put("trayUrl", localOrigin + "/local-draft/draft_tray.png?t=" + stamp);
            result.put("specs", specs);

            emitProgress(cb, t0, 100, 4, "Concluído! Figurinha pronta no celular.");
            cb.onDone(result);
        } catch (Exception e) {
            cb.onError(e.getMessage() != null ? e.getMessage() : "Erro ao processar figurinha no celular.");
        }
    }

    private static void emitProgress(Callback cb, long t0, int pct, int step, String label) {
        float elapsed = (System.currentTimeMillis() - t0) / 1000f;
        cb.onProgress(Math.max(0, Math.min(100, pct)), step, label, elapsed);
    }

    private static void generateTrayIcon(File videoFile, File outPng, double startSec) throws IOException {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        Bitmap tray = Bitmap.createBitmap(TRAY_PX, TRAY_PX, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(tray);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        try {
            mmr.setDataSource(videoFile.getAbsolutePath());
            Bitmap frame = fetchScaledFrame(mmr, Math.max(0L, Math.round(startSec * 1_000_000.0)), 192);
            if (frame != null) {
                Path clip = new Path();
                clip.addRoundRect(new RectF(2, 2, TRAY_PX - 2, TRAY_PX - 2), 18, 18, Path.Direction.CW);
                c.clipPath(clip);
                drawCenterCrop(c, frame, new Rect(0, 0, TRAY_PX, TRAY_PX), p);
                frame.recycle();
            } else {
                c.drawColor(Color.parseColor("#10B956"));
            }
            try (FileOutputStream fos = new FileOutputStream(outPng)) {
                tray.compress(Bitmap.CompressFormat.PNG, 90, fos);
                fos.getFD().sync();
            }
        } finally {
            tray.recycle();
            try { mmr.release(); } catch (Exception ignored) {}
        }
    }

    private static Bitmap fetchScaledFrame(MediaMetadataRetriever mmr, long timeUs, int targetSize) {
        Bitmap bmp = null;
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                bmp = mmr.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, targetSize, targetSize);
            } catch (Exception ignored) {}
            if (bmp == null) {
                try {
                    bmp = mmr.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetSize, targetSize);
                } catch (Exception ignored) {}
            }
        }
        if (bmp == null) {
            try {
                bmp = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST);
            } catch (Exception ignored) {}
        }
        if (bmp == null) {
            try {
                bmp = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            } catch (Exception ignored) {}
        }
        return bmp;
    }

    private static void drawFramedVideo(Canvas canvas, Bitmap src, boolean isContain, double zoom, double panX, double panY, Paint paint) {
        float sw = src.getWidth();
        float sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return;

        if (isContain) {
            float scale = Math.min(STICKER_PX / sw, STICKER_PX / sh);
            float dw = sw * scale;
            float dh = sh * scale;
            float dx = (STICKER_PX - dw) / 2f;
            float dy = (STICKER_PX - dh) / 2f;
            canvas.drawBitmap(src, null, new RectF(dx, dy, dx + dw, dy + dh), paint);
        } else {
            float coverScale = Math.max(STICKER_PX / sw, STICKER_PX / sh) * (float) zoom;
            float dw = sw * coverScale;
            float dh = sh * coverScale;
            float maxShiftX = Math.max(0f, (dw - STICKER_PX) / 2f);
            float maxShiftY = Math.max(0f, (dh - STICKER_PX) / 2f);
            float dx = ((STICKER_PX - dw) / 2f) - ((float) panX * maxShiftX);
            float dy = ((STICKER_PX - dh) / 2f) - ((float) panY * maxShiftY);
            canvas.drawBitmap(src, null, new RectF(dx, dy, dx + dw, dy + dh), paint);
        }
    }

    private static void drawCenterCrop(Canvas canvas, Bitmap src, Rect dst, Paint paint) {
        float sw = src.getWidth();
        float sh = src.getHeight();
        float dw = dst.width();
        float dh = dst.height();
        float sAspect = sw / sh;
        float dAspect = dw / dh;
        Rect srcRect;
        if (sAspect > dAspect) {
            int cw = Math.round(sh * dAspect);
            int cx = Math.round((sw - cw) / 2f);
            srcRect = new Rect(cx, 0, cx + cw, Math.round(sh));
        } else {
            int ch = Math.round(sw / dAspect);
            int cy = Math.round((sh - ch) / 2f);
            srcRect = new Rect(0, cy, Math.round(sw), cy + ch);
        }
        canvas.drawBitmap(src, srcRect, dst, paint);
    }

    private static Bitmap buildShapeMask(String shape, boolean isContain) {
        if (isContain || "square".equals(shape)) return null;
        Bitmap mask = Bitmap.createBitmap(STICKER_PX, STICKER_PX, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(mask);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        if ("circle".equals(shape)) {
            c.drawCircle(256f, 256f, 248f, p);
        } else if ("border".equals(shape)) {
            c.drawRoundRect(new RectF(10f, 10f, 502f, 502f), 76f, 76f, p);
        } else {
            c.drawRoundRect(new RectF(0f, 0f, STICKER_PX, STICKER_PX), 72f, 72f, p);
        }
        return mask;
    }

    private static void drawShapeBorder(Canvas canvas, String shape, boolean isContain) {
        if (isContain || !"border".equals(shape)) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Color.WHITE);
        p.setStrokeWidth(16f);
        canvas.drawRoundRect(new RectF(18f, 18f, 494f, 494f), 70f, 70f, p);
    }

    private static void drawCaption(Canvas canvas, String rawText, boolean isTop, String style) {
        if (TextUtils.isEmpty(rawText)) return;
        String display = "meme".equals(style) ? rawText.toUpperCase(Locale.ROOT) : rawText;
        List<String> lines = wrapLines(display, 19);
        if (lines.isEmpty()) return;

        float fontSize = 44f;
        float lineHeight = 52f;
        float blockH = lines.size() * lineHeight;
        float startY = isTop ? (36f + fontSize) : (STICKER_PX - 34f - (lines.size() - 1) * lineHeight);

        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(fontSize);
        textPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        if ("pill".equals(style)) {
            float maxW = 0f;
            for (String line : lines) {
                maxW = Math.max(maxW, textPaint.measureText(line));
            }
            float padX = 20f;
            float padY = 12f;
            float rectW = Math.min(476f, maxW + padX * 2f);
            float rectLeft = (STICKER_PX - rectW) / 2f;
            float rectTop = startY - fontSize + 4f - padY;
            float rectBottom = rectTop + blockH + padY * 2f - 4f;

            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(Color.parseColor("#FACC15"));
            canvas.drawRoundRect(new RectF(rectLeft, rectTop, rectLeft + rectW, rectBottom), 18f, 18f, bg);

            Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(4f);
            border.setColor(Color.parseColor("#0F172A"));
            canvas.drawRoundRect(new RectF(rectLeft, rectTop, rectLeft + rectW, rectBottom), 18f, 18f, border);

            textPaint.setColor(Color.parseColor("#0F172A"));
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawText(lines.get(i), 256f, startY + i * lineHeight, textPaint);
            }
        } else {
            Paint stroke = new Paint(textPaint);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(10f);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setColor(Color.BLACK);

            textPaint.setColor(Color.WHITE);
            for (int i = 0; i < lines.size(); i++) {
                float y = startY + i * lineHeight;
                canvas.drawText(lines.get(i), 256f, y, stroke);
                canvas.drawText(lines.get(i), 256f, y, textPaint);
            }
        }
    }

    private static List<String> wrapLines(String text, int maxChars) {
        String[] words = text.trim().split("\\s+");
        List<String> lines = new ArrayList<>();
        String current = "";
        for (String w : words) {
            if (w.isEmpty()) continue;
            String candidate = current.isEmpty() ? w : (current + " " + w);
            if (candidate.length() <= maxChars || current.isEmpty()) {
                current = candidate.length() > maxChars + 6 ? candidate.substring(0, maxChars + 6) : candidate;
            } else {
                lines.add(current);
                current = w;
                if (lines.size() >= 3) break;
            }
        }
        if (!current.isEmpty() && lines.size() < 3) lines.add(current);
        return lines;
    }

    @SuppressWarnings("deprecation")
    private static byte[] compressWebp(Bitmap bmp, int quality) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(24 * 1024);
        Bitmap.CompressFormat fmt = Build.VERSION.SDK_INT >= 30
                ? Bitmap.CompressFormat.WEBP_LOSSY
                : Bitmap.CompressFormat.WEBP;
        bmp.compress(fmt, Math.max(5, Math.min(100, quality)), bos);
        return bos.toByteArray();
    }

    private static double clamp(double v, double min, double max) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return min;
        return Math.min(max, Math.max(min, v));
    }

    private static long parseLong(String s, long fallback) {
        if (s == null) return fallback;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
