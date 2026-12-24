package com.advansoftware.zapstickersom;

import android.content.Context;
import android.content.res.AssetManager;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Thread-safe persistent store for dynamic animated WhatsApp Sound Sticker packs.
 * Stores all WebP stickers, Opus sound files, tray icons, and packs.json atomically
 * under filesDir/sticker_packs/.
 */
final class StickerStore {
    static final int MAX_PACKS = 10;
    static final int MAX_STICKERS_PER_PACK = 30;
    static final int MIN_STICKERS_FOR_WHATSAPP = 3;
    static final long MAX_WEBP_BYTES = 500L * 1024L;
    static final long MAX_OPUS_BYTES = 256L * 1024L;
    static final long MAX_TRAY_BYTES = 50L * 1024L;
    static final long MAX_SOUND_DURATION_MS = 10000L;

    static final String BONUS_1 = "bonus_1.webp";
    static final String BONUS_2 = "bonus_2.webp";
    static final String DEFAULT_TRAY = "tray.png";
    private static final String PACKS_FILE = "packs.json";
    private static final Object LOCK = new Object();

    static final class StickerRecord {
        final String imageFileName;
        final String soundFileName; // null when sticker has no sound
        final String emojis;
        final String accessibilityText;

        StickerRecord(String imageFileName, String soundFileName, String emojis, String accessibilityText) {
            this.imageFileName = imageFileName;
            this.soundFileName = TextUtils.isEmpty(soundFileName) ? null : soundFileName;
            this.emojis = TextUtils.isEmpty(emojis) ? "\uD83D\uDE02,\uD83D\uDD0A" : emojis;
            this.accessibilityText = TextUtils.isEmpty(accessibilityText) ? "Figurinha animada" : accessibilityText;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("imageFileName", imageFileName);
            if (soundFileName != null) {
                o.put("soundFileName", soundFileName);
            }
            o.put("emojis", emojis);
            o.put("accessibilityText", accessibilityText);
            return o;
        }

        static StickerRecord fromJson(JSONObject o) {
            return new StickerRecord(
                    o.optString("imageFileName", ""),
                    o.has("soundFileName") && !o.isNull("soundFileName") ? o.optString("soundFileName", null) : null,
                    o.optString("emojis", "\uD83D\uDE02,\uD83D\uDD0A"),
                    o.optString("accessibilityText", "Figurinha animada")
            );
        }
    }

    static final class PackRecord {
        final String identifier;
        String name;
        String publisher;
        String trayImageFile;
        String imageDataVersion;
        final List<StickerRecord> userStickers = new ArrayList<>();

        PackRecord(String identifier, String name, String publisher, String trayImageFile, String imageDataVersion) {
            this.identifier = identifier;
            this.name = name;
            this.publisher = publisher;
            this.trayImageFile = trayImageFile;
            this.imageDataVersion = imageDataVersion;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("identifier", identifier);
            o.put("name", name);
            o.put("publisher", publisher);
            o.put("trayImageFile", trayImageFile);
            o.put("imageDataVersion", imageDataVersion);
            JSONArray arr = new JSONArray();
            for (StickerRecord sr : userStickers) {
                arr.put(sr.toJson());
            }
            o.put("userStickers", arr);
            return o;
        }

        static PackRecord fromJson(JSONObject o) {
            PackRecord pr = new PackRecord(
                    o.optString("identifier", "zapsticker_som_1"),
                    o.optString("name", "ZapSticker Som"),
                    o.optString("publisher", "ZapSticker Som"),
                    o.optString("trayImageFile", DEFAULT_TRAY),
                    o.optString("imageDataVersion", "1")
            );
            JSONArray arr = o.optJSONArray("userStickers");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item != null) {
                        StickerRecord sr = StickerRecord.fromJson(item);
                        if (!TextUtils.isEmpty(sr.imageFileName)) {
                            pr.userStickers.add(sr);
                        }
                    }
                }
            }
            return pr;
        }
    }

    static final class AddResult {
        final String packId;
        final String packName;
        final int userCount;
        final int totalServedCount;
        final String imageDataVersion;

        AddResult(String packId, String packName, int userCount, int totalServedCount, String imageDataVersion) {
            this.packId = packId;
            this.packName = packName;
            this.userCount = userCount;
            this.totalServedCount = totalServedCount;
            this.imageDataVersion = imageDataVersion;
        }
    }

    private StickerStore() {}

    private static File getRootDir(Context context) {
        File dir = new File(context.getFilesDir(), "sticker_packs");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static File getPackDir(Context context, String packId) {
        File dir = new File(getRootDir(context), packId);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static boolean isSafeSegment(String name) {
        if (TextUtils.isEmpty(name) || name.length() > 128) return false;
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return false;
        return name.matches("[a-zA-Z0-9_.'\\-\\s]+");
    }

    static List<PackRecord> loadPacks(Context context) {
        synchronized (LOCK) {
            File file = new File(getRootDir(context), PACKS_FILE);
            if (!file.exists()) {
                return new ArrayList<>();
            }
            try {
                byte[] data = readAllBytes(new FileInputStream(file), 1024 * 1024);
                JSONObject root = new JSONObject(new String(data, StandardCharsets.UTF_8));
                JSONArray arr = root.optJSONArray("packs");
                List<PackRecord> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item != null) {
                            list.add(PackRecord.fromJson(item));
                        }
                    }
                }
                return list;
            } catch (Exception e) {
                return new ArrayList<>();
            }
        }
    }

    static PackRecord findPack(Context context, String packId) {
        if (!isSafeSegment(packId)) return null;
        for (PackRecord pr : loadPacks(context)) {
            if (packId.equals(pr.identifier)) return pr;
        }
        return null;
    }

    static PackRecord getActivePack(Context context) {
        List<PackRecord> packs = loadPacks(context);
        if (packs.isEmpty()) return null;
        return packs.get(0);
    }

    private static void savePacks(Context context, List<PackRecord> packs) throws Exception {
        JSONObject root = new JSONObject();
        JSONArray arr = new JSONArray();
        for (PackRecord pr : packs) {
            arr.put(pr.toJson());
        }
        root.put("packs", arr);
        byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);

        File target = new File(getRootDir(context), PACKS_FILE);
        File tmp = new File(getRootDir(context), PACKS_FILE + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(bytes);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    static List<StickerRecord> getEffectiveStickersForPack(PackRecord pack) {
        List<StickerRecord> result = new ArrayList<>();
        int maxUser = Math.min(pack.userStickers.size(), MAX_STICKERS_PER_PACK);
        for (int i = 0; i < maxUser; i++) {
            result.add(pack.userStickers.get(i));
        }
        // Pad to WhatsApp's required minimum of 3 animated stickers with tiny bundled stickers (no sound).
        // Automatically dropped once the user adds 3+ stickers of their own.
        if (result.size() < MIN_STICKERS_FOR_WHATSAPP) {
            result.add(new StickerRecord(BONUS_1, null, "\u2728,\uD83D\uDD0A", "Figurinha animada boa"));
        }
        if (result.size() < MIN_STICKERS_FOR_WHATSAPP) {
            result.add(new StickerRecord(BONUS_2, null, "\uD83D\uDD25,\uD83D\uDD0A", "Figurinha animada top"));
        }
        return Collections.unmodifiableList(result);
    }

    static File resolveAssetFile(Context context, String packId, String fileName) {
        if (!isSafeSegment(packId) || !isSafeSegment(fileName)) return null;
        File packDir = new File(getRootDir(context), packId);
        File target = new File(packDir, fileName);
        try {
            String dirCanon = packDir.getCanonicalPath() + File.separator;
            String fileCanon = target.getCanonicalPath();
            if (!fileCanon.startsWith(dirCanon)) return null;
        } catch (IOException e) {
            return null;
        }
        if (!target.exists() || !target.isFile()) return null;
        return target;
    }

    static AddResult addSticker(
            Context context,
            String requestedPackName,
            String rawTitle,
            String webpUrl,
            String opusUrl,
            String trayUrl,
            boolean createNewPack
    ) throws Exception {
        if (TextUtils.isEmpty(webpUrl)) {
            throw new IllegalArgumentException("URL da figurinha WebP ausente.");
        }

        // Download & validate binaries OUTSIDE lock first
        byte[] webpBytes = downloadBytes(webpUrl, MAX_WEBP_BYTES + 1024);
        validateWebp(webpBytes);

        byte[] opusBytes = null;
        if (!TextUtils.isEmpty(opusUrl)) {
            opusBytes = downloadBytes(opusUrl, MAX_OPUS_BYTES + 1024);
            validateOggOpus(opusBytes);
        }

        byte[] trayBytes = null;
        if (!TextUtils.isEmpty(trayUrl)) {
            try {
                byte[] candidate = downloadBytes(trayUrl, MAX_TRAY_BYTES);
                if (candidate.length > 0 && candidate.length <= MAX_TRAY_BYTES) {
                    trayBytes = candidate;
                }
            } catch (Exception ignored) {
                trayBytes = null;
            }
        }

        String safeTitle = sanitizeAccessibilityLabel(rawTitle);
        String cleanPackName = TextUtils.isEmpty(requestedPackName) ? "ZapSticker Som" : requestedPackName.trim();
        if (cleanPackName.length() > 80) cleanPackName = cleanPackName.substring(0, 80);

        synchronized (LOCK) {
            List<PackRecord> packs = loadPacks(context);
            PackRecord pack;
            boolean needNew = createNewPack || packs.isEmpty() || packs.get(0).userStickers.size() >= MAX_STICKERS_PER_PACK;

            if (needNew) {
                int nextNum = packs.size() + 1;
                String newId = "zapsticker_som_" + nextNum;
                // Avoid duplicate ID if packs grew/shrank
                while (idExists(packs, newId)) {
                    nextNum++;
                    newId = "zapsticker_som_" + nextNum;
                }
                if (packs.size() >= MAX_PACKS) {
                    // Reuse newest pack by trimming oldest entry if user hits WhatsApp's 10-pack cap
                    pack = packs.get(0);
                    if (pack.userStickers.size() >= MAX_STICKERS_PER_PACK) {
                        pack.userStickers.remove(pack.userStickers.size() - 1);
                    }
                } else {
                    String displayPackName = nextNum == 1 ? cleanPackName : cleanPackName + " #" + nextNum;
                    pack = new PackRecord(newId, displayPackName, "ZapSticker Som", DEFAULT_TRAY, "1");
                    packs.add(0, pack);
                }
            } else {
                pack = packs.get(0);
                if (!TextUtils.isEmpty(requestedPackName) && !requestedPackName.trim().equals(pack.name) && packs.size() == 1) {
                    pack.name = cleanPackName;
                }
            }

            File packDir = getPackDir(context, pack.identifier);
            ensureBundledDefaults(context, packDir);

            // Save tray icon if missing or update from latest sticker
            File trayFile = new File(packDir, DEFAULT_TRAY);
            if (trayBytes != null) {
                writeBytes(trayFile, trayBytes);
            } else if (!trayFile.exists()) {
                copyAsset(context.getAssets(), "defaults/default_tray.png", trayFile);
            }

            String stamp = String.valueOf(System.currentTimeMillis());
            String slug = sanitizeSlug(rawTitle);
            String webpName = "stk_" + stamp + "_" + slug + ".webp";
            writeBytes(new File(packDir, webpName), webpBytes);

            String opusName = null;
            if (opusBytes != null) {
                opusName = "snd_" + stamp + "_" + slug + ".opus";
                writeBytes(new File(packDir, opusName), opusBytes);
            }

            StickerRecord newSticker = new StickerRecord(
                    webpName,
                    opusName,
                    opusName != null ? "\uD83D\uDE02,\uD83D\uDD0A" : "\uD83D\uDE02,\u2728",
                    safeTitle
            );
            pack.userStickers.add(0, newSticker);

            // Keep pack within 30 stickers
            while (pack.userStickers.size() > MAX_STICKERS_PER_PACK) {
                StickerRecord removed = pack.userStickers.remove(pack.userStickers.size() - 1);
                //noinspection ResultOfMethodCallIgnored
                new File(packDir, removed.imageFileName).delete();
                if (removed.soundFileName != null) {
                    //noinspection ResultOfMethodCallIgnored
                    new File(packDir, removed.soundFileName).delete();
                }
            }

            int nextVer = 1;
            try {
                nextVer = Integer.parseInt(pack.imageDataVersion) + 1;
            } catch (Exception ignored) {
                nextVer = 2;
            }
            pack.imageDataVersion = String.valueOf(nextVer);
            savePacks(context, packs);

            int totalServed = getEffectiveStickersForPack(pack).size();
            return new AddResult(pack.identifier, pack.name, pack.userStickers.size(), totalServed, pack.imageDataVersion);
        }
    }

    private static boolean idExists(List<PackRecord> packs, String id) {
        for (PackRecord p : packs) {
            if (id.equals(p.identifier)) return true;
        }
        return false;
    }

    private static void ensureBundledDefaults(Context context, File packDir) throws IOException {
        AssetManager am = context.getAssets();
        File b1 = new File(packDir, BONUS_1);
        if (!b1.exists()) copyAsset(am, "defaults/" + BONUS_1, b1);
        File b2 = new File(packDir, BONUS_2);
        if (!b2.exists()) copyAsset(am, "defaults/" + BONUS_2, b2);
        File tr = new File(packDir, DEFAULT_TRAY);
        if (!tr.exists()) copyAsset(am, "defaults/default_tray.png", tr);
    }

    private static void copyAsset(AssetManager am, String assetPath, File dest) throws IOException {
        try (InputStream is = am.open(assetPath)) {
            writeBytes(dest, readAllBytes(is, MAX_WEBP_BYTES));
        }
    }

    private static void writeBytes(File dest, byte[] bytes) throws IOException {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.getFD().sync();
        }
        if (!tmp.renameTo(dest)) {
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                fos.write(bytes);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static byte[] downloadBytes(String urlStr, long maxBytes) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Falha ao baixar midia (HTTP " + code + ").");
            }
            try (InputStream is = conn.getInputStream()) {
                return readAllBytes(is, maxBytes);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAllBytes(InputStream is, long maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        long total = 0;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Arquivo excede o limite permitido pelo WhatsApp.");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static void validateWebp(byte[] bytes) {
        if (bytes == null || bytes.length < 20) {
            throw new IllegalArgumentException("Arquivo WebP vazio ou invalido.");
        }
        if (bytes.length > MAX_WEBP_BYTES) {
            throw new IllegalArgumentException("Figurinha excedeu 500 KB (" + (bytes.length / 1024) + " KB).");
        }
        if (!startsWith(bytes, 0, "RIFF") || !startsWith(bytes, 8, "WEBP")) {
            throw new IllegalArgumentException("Formato WebP invalido.");
        }
    }

    private static void validateOggOpus(byte[] bytes) {
        if (bytes == null || bytes.length < 47) {
            throw new IllegalArgumentException("Audio Opus invalido ou muito curto.");
        }
        if (bytes.length > MAX_OPUS_BYTES) {
            throw new IllegalArgumentException("Audio Opus excedeu 256 KB.");
        }
        if (!startsWith(bytes, 0, "OggS") || !startsWith(bytes, 28, "OpusHead")) {
            throw new IllegalArgumentException("Cabecalho Ogg Opus invalido.");
        }
        int preSkip = (bytes[38] & 0xFF) | ((bytes[39] & 0xFF) << 8);
        long durMs = -1;
        for (int i = bytes.length - 27; i >= 0; i--) {
            if (startsWith(bytes, i, "OggS")) {
                long granule = 0;
                for (int b = 7; b >= 0; b--) {
                    granule = (granule << 8) | (bytes[i + 6 + b] & 0xFFL);
                }
                if (granule > preSkip) {
                    durMs = (granule - preSkip) * 1000L / 48000L;
                }
                break;
            }
        }
        if (durMs <= 0 || durMs > MAX_SOUND_DURATION_MS) {
            throw new IllegalArgumentException("Duracao do som invalida (" + durMs + " ms). Maximo: 10s.");
        }
    }

    private static boolean startsWith(byte[] bytes, int offset, String ascii) {
        if (bytes.length < offset + ascii.length()) return false;
        for (int i = 0; i < ascii.length(); i++) {
            if (bytes[offset + i] != (byte) ascii.charAt(i)) return false;
        }
        return true;
    }

    private static String sanitizeSlug(String raw) {
        if (TextUtils.isEmpty(raw)) return "stk";
        String lower = raw.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_");
        lower = lower.replaceAll("^_+|_+$", "");
        if (lower.isEmpty()) return "stk";
        return lower.length() > 20 ? lower.substring(0, 20) : lower;
    }

    private static String sanitizeAccessibilityLabel(String raw) {
        if (TextUtils.isEmpty(raw)) return "Figurinha animada com som";
        // Strip non-basic symbols / emojis as recommended by Meta's accessibility_text guide
        String clean = raw.replaceAll("[^a-zA-Z0-9\\u00C0-\\u00FF ,.!?'-]", "").trim();
        if (clean.isEmpty()) return "Figurinha animada com som";
        return clean.length() > 120 ? clean.substring(0, 120) : clean;
    }
}
