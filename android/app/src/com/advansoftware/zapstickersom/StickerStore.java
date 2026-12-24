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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Thread-safe persistent local store for dynamic animated WhatsApp Sound Sticker packs.
 * Zero network code: stores WebP stickers, Opus/M4A sound files, tray icons, and packs.json
 * atomically under filesDir/sticker_packs/<dirName>/.
 *
 * Uses automatic WhatsApp-facing `identifier` rotation (`<dirName>_r<revision>`) whenever
 * modifying or re-pushing a pack that is already cached by WhatsApp, bypassing WhatsApp
 * 2.25.9.78+'s permanent cache so new stickers ALWAYS appear immediately!
 */
final class StickerStore {
    static final int MAX_PACKS = 10;
    static final int MAX_STICKERS_PER_PACK = 30;
    static final int MIN_STICKERS_FOR_WHATSAPP = 3;
    static final long MAX_WEBP_BYTES = 500L * 1024L;
    static final long MAX_SOUND_BYTES = 256L * 1024L;
    static final long MAX_TRAY_BYTES = 50L * 1024L;
    static final long MAX_SOUND_DURATION_MS = 10000L;

    static final String BONUS_1 = "bonus_1.webp";
    static final String BONUS_2 = "bonus_2.webp";
    static final String DEFAULT_TRAY = "tray.png";
    private static final String PACKS_FILE = "packs.json";
    private static final Object LOCK = new Object();

    static final class StickerRecord {
        final String imageFileName;
        final String soundFileName; // .m4a or .opus, or null when sticker has no sound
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
        String identifier; // WhatsApp-facing ID (rotates when already cached by WhatsApp)
        final String dirName; // Stable on-disk folder name under filesDir/sticker_packs/
        int revision;
        String name;
        String publisher;
        String trayImageFile;
        String imageDataVersion;
        final List<StickerRecord> userStickers = new ArrayList<>();

        PackRecord(String identifier, String dirName, int revision, String name, String publisher, String trayImageFile, String imageDataVersion) {
            this.identifier = identifier;
            this.dirName = TextUtils.isEmpty(dirName) ? identifier : dirName;
            this.revision = Math.max(1, revision);
            this.name = name;
            this.publisher = publisher;
            this.trayImageFile = trayImageFile;
            this.imageDataVersion = imageDataVersion;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("identifier", identifier);
            o.put("dirName", dirName);
            o.put("revision", revision);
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
            String id = o.optString("identifier", "zapsticker_som_1");
            String dir = o.optString("dirName", id); // Backward compatible with v2.0.0 packs.json!
            int rev = o.optInt("revision", 1);
            PackRecord pr = new PackRecord(
                    id,
                    dir,
                    rev,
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
        final boolean rotatedId;

        AddResult(String packId, String packName, int userCount, int totalServedCount, String imageDataVersion, boolean rotatedId) {
            this.packId = packId;
            this.packName = packName;
            this.userCount = userCount;
            this.totalServedCount = totalServedCount;
            this.imageDataVersion = imageDataVersion;
            this.rotatedId = rotatedId;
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

    private static File getPackDir(Context context, String dirName) {
        File dir = new File(getRootDir(context), dirName);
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
            if (packId.equals(pr.identifier) || packId.equals(pr.dirName)) return pr;
        }
        return null;
    }

    static PackRecord getActivePack(Context context) {
        List<PackRecord> packs = loadPacks(context);
        if (packs.isEmpty()) return null;
        return packs.get(0);
    }

    static String getPacksSummaryJson(Context context, String localOrigin) {
        List<PackRecord> packs = loadPacks(context);
        JSONArray result = new JSONArray();
        try {
            for (PackRecord pr : packs) {
                JSONObject o = new JSONObject();
                o.put("identifier", pr.identifier);
                o.put("dirName", pr.dirName);
                o.put("revision", pr.revision);
                o.put("name", pr.name);
                o.put("publisher", pr.publisher);
                o.put("imageDataVersion", pr.imageDataVersion);
                o.put("userCount", pr.userStickers.size());
                o.put("maxCount", MAX_STICKERS_PER_PACK);
                o.put("trayUrl", localOrigin + "/local-packs/" + pr.identifier + "/" + pr.trayImageFile + "?v=" + pr.imageDataVersion);
                o.put("whitelisted", WhitelistCheck.isWhitelistedInAnyInstalled(context, pr.identifier));

                JSONArray stickersArr = new JSONArray();
                for (StickerRecord sr : pr.userStickers) {
                    JSONObject s = new JSONObject();
                    s.put("imageFileName", sr.imageFileName);
                    s.put("imageUrl", localOrigin + "/local-packs/" + pr.identifier + "/" + sr.imageFileName);
                    s.put("hasAudio", !TextUtils.isEmpty(sr.soundFileName));
                    if (!TextUtils.isEmpty(sr.soundFileName)) {
                        s.put("soundFileName", sr.soundFileName);
                        s.put("soundUrl", localOrigin + "/local-packs/" + pr.identifier + "/" + sr.soundFileName);
                    } else {
                        s.put("soundFileName", JSONObject.NULL);
                        s.put("soundUrl", JSONObject.NULL);
                    }
                    s.put("title", sr.accessibilityText);
                    s.put("emojis", sr.emojis);
                    stickersArr.put(s);
                }
                o.put("stickers", stickersArr);
                result.put(o);
            }
        } catch (Exception ignored) {}
        return result.toString();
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
        PackRecord pr = findPack(context, packId);
        String folder = pr != null ? pr.dirName : packId;
        if (!isSafeSegment(folder)) return null;

        File packDir = new File(getRootDir(context), folder);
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

    /**
     * Rotates a pack's WhatsApp-facing identifier if WhatsApp already cached the previous ID.
     * Leaves all sticker files intact in `dirName` with zero file copying.
     */
    private static boolean rotateIdIfWhitelisted(Context context, PackRecord pack) {
        if (WhitelistCheck.isWhitelistedInAnyInstalled(context, pack.identifier)) {
            pack.revision = Math.max(1, pack.revision) + 1;
            pack.identifier = pack.dirName + "_r" + pack.revision;
            return true;
        }
        return false;
    }

    static AddResult addStickerFromLocalFiles(
            Context context,
            String targetPackId,
            String requestedPackName,
            String rawTitle,
            File webpFile,
            File soundFile,
            File trayFileSrc,
            boolean createNewPack
    ) throws Exception {
        if (webpFile == null || !webpFile.exists()) {
            throw new IllegalArgumentException("Arquivo WebP da figurinha não encontrado.");
        }

        byte[] webpBytes = readAllBytes(new FileInputStream(webpFile), MAX_WEBP_BYTES + 1024);
        validateWebp(webpBytes);

        byte[] soundBytes = null;
        String soundExt = null;
        if (soundFile != null && soundFile.exists() && soundFile.length() > 0) {
            soundBytes = readAllBytes(new FileInputStream(soundFile), MAX_SOUND_BYTES + 1024);
            String lower = soundFile.getName().toLowerCase(Locale.US);
            if (lower.endsWith(".opus")) {
                validateOggOpus(soundBytes);
                soundExt = ".opus";
            } else {
                validateM4a(soundBytes, -1);
                soundExt = ".m4a";
            }
        }

        byte[] trayBytes = null;
        if (trayFileSrc != null && trayFileSrc.exists()) {
            byte[] candidate = readAllBytes(new FileInputStream(trayFileSrc), MAX_TRAY_BYTES);
            if (isValidPng(candidate)) {
                trayBytes = candidate;
            }
        }

        String safeTitle = sanitizeAccessibilityLabel(rawTitle);
        String cleanPackName = TextUtils.isEmpty(requestedPackName) ? "ZapSticker Som" : requestedPackName.trim();
        if (cleanPackName.length() > 80) cleanPackName = cleanPackName.substring(0, 80);

        synchronized (LOCK) {
            List<PackRecord> packs = loadPacks(context);
            PackRecord pack = null;

            if (!createNewPack && !TextUtils.isEmpty(targetPackId)) {
                for (PackRecord p : packs) {
                    if ((targetPackId.equals(p.identifier) || targetPackId.equals(p.dirName))
                            && p.userStickers.size() < MAX_STICKERS_PER_PACK) {
                        pack = p;
                        break;
                    }
                }
            }

            if (pack == null && !createNewPack && !packs.isEmpty() && packs.get(0).userStickers.size() < MAX_STICKERS_PER_PACK) {
                pack = packs.get(0);
            }

            boolean rotated = false;
            if (pack == null) {
                int nextNum = packs.size() + 1;
                String baseDir = "zapsticker_som_" + nextNum;
                while (dirOrIdExists(packs, baseDir)) {
                    nextNum++;
                    baseDir = "zapsticker_som_" + nextNum;
                }
                if (packs.size() >= MAX_PACKS) {
                    pack = packs.get(0);
                    if (pack.userStickers.size() >= MAX_STICKERS_PER_PACK) {
                        StickerRecord removed = pack.userStickers.remove(pack.userStickers.size() - 1);
                        deleteStickerFiles(getPackDir(context, pack.dirName), removed);
                    }
                    rotated = rotateIdIfWhitelisted(context, pack);
                } else {
                    String displayPackName = cleanPackName;
                    if (displayPackName.equals("ZapSticker Som") && nextNum > 1) {
                        displayPackName = cleanPackName + " #" + nextNum;
                    }
                    pack = new PackRecord(baseDir, baseDir, 1, displayPackName, "ZapSticker Som", DEFAULT_TRAY, "1");
                    packs.add(0, pack);
                }
            } else {
                packs.remove(pack);
                packs.add(0, pack);
                rotated = rotateIdIfWhitelisted(context, pack);
            }

            File packDir = getPackDir(context, pack.dirName);
            ensureBundledDefaults(context, packDir);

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

            String soundName = null;
            if (soundBytes != null && soundExt != null) {
                soundName = "snd_" + stamp + "_" + slug + soundExt;
                writeBytes(new File(packDir, soundName), soundBytes);
            }

            StickerRecord newSticker = new StickerRecord(
                    webpName,
                    soundName,
                    soundName != null ? "\uD83D\uDE02,\uD83D\uDD0A" : "\uD83D\uDE02,\u2728",
                    safeTitle
            );
            pack.userStickers.add(0, newSticker);

            while (pack.userStickers.size() > MAX_STICKERS_PER_PACK) {
                StickerRecord removed = pack.userStickers.remove(pack.userStickers.size() - 1);
                deleteStickerFiles(packDir, removed);
            }

            pack.imageDataVersion = bumpVersion(pack.imageDataVersion);
            savePacks(context, packs);

            int totalServed = getEffectiveStickersForPack(pack).size();
            return new AddResult(pack.identifier, pack.name, pack.userStickers.size(), totalServed, pack.imageDataVersion, rotated);
        }
    }

    /**
     * Prepares an existing pack for immediate WhatsApp import/refresh.
     * Rotates its WhatsApp-facing ID if the previous ID is already cached in WhatsApp.
     */
    static AddResult preparePackForWhatsAppPush(Context context, String packId) throws Exception {
        synchronized (LOCK) {
            List<PackRecord> packs = loadPacks(context);
            for (PackRecord pack : packs) {
                if (!packId.equals(pack.identifier) && !packId.equals(pack.dirName)) continue;

                File packDir = getPackDir(context, pack.dirName);
                ensureBundledDefaults(context, packDir);

                boolean rotated = rotateIdIfWhitelisted(context, pack);
                if (rotated) {
                    pack.imageDataVersion = bumpVersion(pack.imageDataVersion);
                    savePacks(context, packs);
                }
                int totalServed = getEffectiveStickersForPack(pack).size();
                return new AddResult(pack.identifier, pack.name, pack.userStickers.size(), totalServed, pack.imageDataVersion, rotated);
            }
            return null;
        }
    }

    static boolean renamePack(Context context, String packId, String newName) {
        if (!isSafeSegment(packId) || TextUtils.isEmpty(newName)) return false;
        String clean = newName.trim();
        if (clean.isEmpty()) return false;
        if (clean.length() > 80) clean = clean.substring(0, 80);

        synchronized (LOCK) {
            List<PackRecord> packs = loadPacks(context);
            for (PackRecord p : packs) {
                if (packId.equals(p.identifier) || packId.equals(p.dirName)) {
                    p.name = clean;
                    p.imageDataVersion = bumpVersion(p.imageDataVersion);
                    try {
                        savePacks(context, packs);
                        return true;
                    } catch (Exception e) {
                        return false;
                    }
                }
            }
            return false;
        }
    }

    static boolean deleteSticker(Context context, String packId, String imageFileName) {
        if (!isSafeSegment(packId) || !isSafeSegment(imageFileName)) return false;
        synchronized (LOCK) {
            List<PackRecord> packs = loadPacks(context);
            Iterator<PackRecord> pIt = packs.iterator();
            while (pIt.hasNext()) {
                PackRecord p = pIt.next();
                if (!packId.equals(p.identifier) && !packId.equals(p.dirName)) continue;

                File packDir = new File(getRootDir(context), p.dirName);
                boolean found = false;
                Iterator<StickerRecord> sIt = p.userStickers.iterator();
                while (sIt.hasNext()) {
                    StickerRecord sr = sIt.next();
                    if (imageFileName.equals(sr.imageFileName)) {
                        deleteStickerFiles(packDir, sr);
                        sIt.remove();
                        found = true;
                        break;
                    }
                }
                if (!found) return false;

                if (p.userStickers.isEmpty()) {
                    deleteRecursive(packDir);
                    pIt.remove();
                } else {
                    rotateIdIfWhitelisted(context, p);
                    p.imageDataVersion = bumpVersion(p.imageDataVersion);
                }

                try {
                    savePacks(context, packs);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
            return false;
        }
    }

    static boolean deletePack(Context context, String packId) {
        if (!isSafeSegment(packId)) return false;
        synchronized (LOCK) {
            List<PackRecord> packs = loadPacks(context);
            Iterator<PackRecord> it = packs.iterator();
            boolean removed = false;
            while (it.hasNext()) {
                PackRecord p = it.next();
                if (packId.equals(p.identifier) || packId.equals(p.dirName)) {
                    deleteRecursive(new File(getRootDir(context), p.dirName));
                    it.remove();
                    removed = true;
                    break;
                }
            }
            if (!removed) return false;
            try {
                savePacks(context, packs);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    private static String bumpVersion(String current) {
        try {
            return String.valueOf(Integer.parseInt(current) + 1);
        } catch (Exception ignored) {
            return String.valueOf(System.currentTimeMillis() / 1000L);
        }
    }

    private static void deleteStickerFiles(File packDir, StickerRecord sr) {
        //noinspection ResultOfMethodCallIgnored
        new File(packDir, sr.imageFileName).delete();
        if (sr.soundFileName != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(packDir, sr.soundFileName).delete();
        }
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        File[] children = target.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursive(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();
    }

    private static boolean dirOrIdExists(List<PackRecord> packs, String candidate) {
        for (PackRecord p : packs) {
            if (candidate.equals(p.dirName) || candidate.equals(p.identifier)) return true;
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

    private static byte[] readAllBytes(InputStream is, long maxBytes) throws IOException {
        try (InputStream in = is) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Arquivo excede o limite permitido pelo WhatsApp.");
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static boolean isValidPng(byte[] bytes) {
        if (bytes == null || bytes.length < 24 || bytes.length > MAX_TRAY_BYTES) return false;
        return (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
    }

    static void validateWebp(byte[] bytes) {
        if (bytes == null || bytes.length < 20) {
            throw new IllegalArgumentException("Arquivo WebP vazio ou inválido.");
        }
        if (bytes.length > MAX_WEBP_BYTES) {
            throw new IllegalArgumentException("Figurinha excedeu 500 KB (" + (bytes.length / 1024) + " KB).");
        }
        if (!startsWith(bytes, 0, "RIFF") || !startsWith(bytes, 8, "WEBP")) {
            throw new IllegalArgumentException("Formato WebP inválido.");
        }
        int anmfCount = 0;
        int offset = 12;
        while (offset + 8 <= bytes.length) {
            int chunkSize = (bytes[offset + 4] & 0xFF)
                    | ((bytes[offset + 5] & 0xFF) << 8)
                    | ((bytes[offset + 6] & 0xFF) << 16)
                    | ((bytes[offset + 7] & 0xFF) << 24);
            if (startsWith(bytes, offset, "ANMF")) {
                anmfCount++;
                if (anmfCount >= 2) break;
            }
            if (chunkSize < 0) break;
            long next = (long) offset + 8L + (long) chunkSize + (chunkSize & 1);
            if (next <= offset || next > bytes.length) break;
            offset = (int) next;
        }
        if (anmfCount < 2) {
            throw new IllegalArgumentException("A figurinha precisa ser animada (mais de 1 quadro).");
        }
    }

    static void validateM4a(byte[] bytes, long knownDurationMs) {
        if (bytes == null || bytes.length < 32) {
            throw new IllegalArgumentException("Áudio M4A inválido ou vazio.");
        }
        if (bytes.length > MAX_SOUND_BYTES) {
            throw new IllegalArgumentException("Áudio M4A excedeu 256 KB.");
        }
        if (!startsWith(bytes, 4, "ftyp")) {
            throw new IllegalArgumentException("Cabeçalho M4A (ftyp) inválido.");
        }
        int[] moov = findBox(bytes, 0, bytes.length, "moov");
        if (moov == null) {
            throw new IllegalArgumentException("Áudio M4A sem atom moov.");
        }
        int offset = moov[0];
        while (offset < moov[1]) {
            int[] trak = findBox(bytes, offset, moov[1], "trak");
            if (trak == null) break;
            if (findBox(bytes, trak[0], trak[1], "edts") != null) {
                throw new IllegalArgumentException("Áudio M4A contém edit list (edts), recusado pelo WhatsApp.");
            }
            offset = trak[1];
        }
        if (knownDurationMs > 0 && knownDurationMs > MAX_SOUND_DURATION_MS) {
            throw new IllegalArgumentException("Duração do som excedeu 10 segundos.");
        }
    }

    private static int[] findBox(byte[] bytes, int start, int end, String type) {
        int offset = start;
        while (offset + 8 <= end) {
            long size = readUInt32BE(bytes, offset);
            int headerSize = 8;
            if (size == 1) {
                if (offset + 16 > end) return null;
                size = (readUInt32BE(bytes, offset + 8) << 32) | readUInt32BE(bytes, offset + 12);
                headerSize = 16;
            } else if (size == 0) {
                size = end - offset;
            }
            if (size < headerSize || offset + size > end) return null;
            if (startsWith(bytes, offset + 4, type)) {
                return new int[]{offset + headerSize, (int) (offset + size)};
            }
            offset += (int) size;
        }
        return null;
    }

    private static long readUInt32BE(byte[] b, int o) {
        return ((b[o] & 0xFFL) << 24)
                | ((b[o + 1] & 0xFFL) << 16)
                | ((b[o + 2] & 0xFFL) << 8)
                | (b[o + 3] & 0xFFL);
    }

    static void validateOggOpus(byte[] bytes) {
        if (bytes == null || bytes.length < 47) {
            throw new IllegalArgumentException("Áudio Opus inválido ou muito curto.");
        }
        if (bytes.length > MAX_SOUND_BYTES) {
            throw new IllegalArgumentException("Áudio Opus excedeu 256 KB.");
        }
        if (!startsWith(bytes, 0, "OggS") || !startsWith(bytes, 28, "OpusHead")) {
            throw new IllegalArgumentException("Cabeçalho Ogg Opus inválido.");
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
            throw new IllegalArgumentException("Duração do som inválida (" + durMs + " ms). Máximo: 10s.");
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
        String clean = raw.replaceAll("[^a-zA-Z0-9\\u00C0-\\u00FF ,.!?'-]", "").trim();
        if (clean.isEmpty()) return "Figurinha animada com som";
        return clean.length() > 120 ? clean.substring(0, 120) : clean;
    }
}
