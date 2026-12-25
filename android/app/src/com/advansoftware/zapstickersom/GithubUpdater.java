package com.advansoftware.zapstickersom;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Self-updater that discovers, downloads, and verifies ZapSticker Som APK releases
 * exclusively from allowlisted HTTPS GitHub hosts (Advansoftware/zapsticker-som).
 * Sticker/video processing remains 100% offline on-device.
 */
public final class GithubUpdater {
    public static final String REPO_OWNER = "Advansoftware";
    public static final String REPO_NAME = "zapsticker-som";
    public static final String REPO_RELEASES_URL = "https://github.com/Advansoftware/zapsticker-som/releases";

    private static final String API_LATEST_URL = "https://api.github.com/repos/Advansoftware/zapsticker-som/releases/latest";
    private static final String WEB_LATEST_URL = "https://github.com/Advansoftware/zapsticker-som/releases/latest";
    private static final String RAW_BASE_URL = "https://raw.githubusercontent.com/Advansoftware/zapsticker-som/";

    private static final String PREFS_NAME = "zapsticker_updater_prefs";
    private static final String KEY_AUTO_CHECK = "auto_check_enabled";
    private static final String KEY_LAST_CHECK_MS = "last_check_ms";

    private static final long AUTO_CHECK_INTERVAL_MS = 2L * 60L * 60L * 1000L; // 2 hours
    private static final long MIN_APK_BYTES = 100L * 1024L;
    private static final long MAX_APK_BYTES = 150L * 1024L * 1024L;
    private static final int MAX_JSON_BYTES = 512 * 1024;
    private static final int MAX_NOTES_COUNT = 6;

    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
            "api.github.com",
            "github.com",
            "raw.githubusercontent.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com"
    ));

    private static final Pattern APK_BODY_PATTERN = Pattern.compile(
            "https://(?:github\\.com/Advansoftware/zapsticker-som/raw/|raw\\.githubusercontent\\.com/Advansoftware/zapsticker-som/)[^\\s)\"'<>]+\\.apk",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TAG_REDIRECT_PATTERN = Pattern.compile(
            "/releases/tag/([^/?#]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MARKDOWN_LINK_PATTERN = Pattern.compile(
            "\\[([^\\]]+)]\\([^)]+\\)"
    );

    private GithubUpdater() {}

    public interface ProgressCallback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("Download cancelado.");
        }
    }

    public static final class ReleaseInfo {
        public final String tagName;
        public final String versionName;
        public final long versionCode;
        public final String title;
        public final List<String> notes;
        public final String apkUrl;
        public final String apkSha256;
        public final long apkSizeBytes;
        public final String releaseUrl;
        public final String publishedAt;

        public ReleaseInfo(
                String tagName,
                String versionName,
                long versionCode,
                String title,
                List<String> notes,
                String apkUrl,
                String apkSha256,
                long apkSizeBytes,
                String releaseUrl,
                String publishedAt
        ) {
            this.tagName = tagName != null ? tagName.trim() : "";
            this.versionName = versionName != null ? versionName.trim() : normalizeVersion(this.tagName);
            this.versionCode = Math.max(0L, versionCode);
            this.title = (title != null && !title.trim().isEmpty()) ? title.trim() : ("ZapSticker Som " + this.tagName);
            this.notes = notes != null ? notes : new ArrayList<>();
            this.apkUrl = apkUrl != null ? apkUrl.trim() : "";
            this.apkSha256 = apkSha256 != null ? apkSha256.trim().toLowerCase(Locale.US) : "";
            this.apkSizeBytes = Math.max(0L, apkSizeBytes);
            this.releaseUrl = (releaseUrl != null && !releaseUrl.trim().isEmpty()) ? releaseUrl.trim() : REPO_RELEASES_URL;
            this.publishedAt = publishedAt != null ? publishedAt.trim() : "";
        }

        public JSONObject toJson(String installedVersion, long installedCode) {
            JSONObject o = new JSONObject();
            try {
                o.put("tagName", tagName);
                o.put("versionName", versionName);
                o.put("versionCode", versionCode);
                o.put("title", title);
                JSONArray arr = new JSONArray();
                for (String n : notes) {
                    arr.put(n);
                }
                o.put("notes", arr);
                o.put("apkUrl", apkUrl);
                o.put("apkSha256", apkSha256);
                o.put("apkSizeBytes", apkSizeBytes);
                o.put("releaseUrl", releaseUrl);
                o.put("publishedAt", publishedAt);
                o.put("installedVersion", installedVersion);
                o.put("installedCode", installedCode);
            } catch (Exception ignored) {}
            return o;
        }
    }

    public static boolean isAllowedGithubHost(String host) {
        if (host == null) return false;
        return ALLOWED_HOSTS.contains(host.trim().toLowerCase(Locale.US));
    }

    public static boolean isAllowedGithubUrl(String urlStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) return false;
        try {
            URL url = new URL(urlStr.trim());
            return "https".equalsIgnoreCase(url.getProtocol()) && isAllowedGithubHost(url.getHost());
        } catch (Exception e) {
            return false;
        }
    }

    public static String getInstalledVersionName(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (info != null && info.versionName != null && !info.versionName.trim().isEmpty()) {
                return info.versionName.trim();
            }
        } catch (Exception ignored) {}
        return "3.2.0";
    }

    public static long getInstalledVersionCode(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (info != null) {
                return readVersionCode(info);
            }
        } catch (Exception ignored) {}
        return 6L;
    }

    @SuppressWarnings("deprecation")
    private static long readVersionCode(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) {
            return info.getLongVersionCode();
        }
        return info.versionCode;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isAutoCheckEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_CHECK, true);
    }

    public static void setAutoCheckEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_CHECK, enabled).apply();
    }

    public static long getLastCheckMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_CHECK_MS, 0L);
    }

    private static void saveLastCheckNow(Context ctx) {
        prefs(ctx).edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply();
    }

    public static boolean shouldRunAutoCheck(Context ctx) {
        if (!isAutoCheckEnabled(ctx)) return false;
        long elapsed = System.currentTimeMillis() - getLastCheckMs(ctx);
        return elapsed < 0L || elapsed >= AUTO_CHECK_INTERVAL_MS;
    }

    private static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        return s.trim();
    }

    private static String ensureVTag(String tagName) {
        String t = tagName != null ? tagName.trim() : "";
        if (t.isEmpty()) return "";
        return (t.startsWith("v") || t.startsWith("V")) ? t : ("v" + t);
    }

    public static int compareVersions(String a, String b) {
        String na = normalizeVersion(a);
        String nb = normalizeVersion(b);
        String[] pa = na.isEmpty() ? new String[0] : na.split("\\.");
        String[] pb = nb.isEmpty() ? new String[0] : nb.split("\\.");
        int max = Math.max(pa.length, pb.length);
        for (int i = 0; i < max; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parseIntSafe(String part) {
        if (part == null) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < part.length(); i++) {
            char ch = part.charAt(i);
            if (ch >= '0' && ch <= '9') {
                digits.append(ch);
            } else {
                break;
            }
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static boolean isNewer(ReleaseInfo remote, String currentName, long currentCode) {
        if (remote == null) return false;
        int cmp = compareVersions(remote.versionName, currentName);
        if (cmp > 0) return true;
        if (cmp == 0 && remote.versionCode > 0L && currentCode > 0L && remote.versionCode > currentCode) {
            return true;
        }
        return false;
    }

    private static String userAgentFor(Context ctx) {
        return "ZapStickerSom-Android/" + getInstalledVersionName(ctx);
    }

    private static HttpURLConnection openAllowedHttps(
            String urlStr,
            int maxRedirects,
            String accept,
            String userAgent,
            int connectTimeoutMs,
            int readTimeoutMs,
            boolean apiHeaders
    ) throws IOException {
        URL current = new URL(urlStr);
        for (int hop = 0; hop <= maxRedirects; hop++) {
            if (!"https".equalsIgnoreCase(current.getProtocol()) || !isAllowedGithubHost(current.getHost())) {
                throw new IOException("Host não permitido para atualização: " + current.getHost());
            }
            HttpURLConnection conn = (HttpURLConnection) current.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", userAgent);
            if (accept != null && !accept.isEmpty()) {
                conn.setRequestProperty("Accept", accept);
            }
            if (apiHeaders && "api.github.com".equalsIgnoreCase(current.getHost())) {
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }

            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("Redirecionamento inválido do GitHub.");
                }
                current = new URL(current, location.trim());
                continue;
            }
            return conn;
        }
        throw new IOException("Muitos redirecionamentos ao acessar o GitHub.");
    }

    private static String readStreamUtf8(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Resposta do GitHub excedeu o tamanho esperado.");
            }
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static List<String> extractNotesFromMarkdown(String body) {
        List<String> out = new ArrayList<>();
        if (body == null || body.trim().isEmpty()) return out;
        String[] lines = body.replace("\r\n", "\n").split("\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("---")) continue;
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ")) {
                line = line.substring(2).trim();
            } else {
                continue;
            }
            String lower = line.toLowerCase(Locale.US);
            if (lower.contains(".apk") || lower.contains("download direto") || lower.contains("baixar zapstickersom")) {
                continue;
            }
            line = MARKDOWN_LINK_PATTERN.matcher(line).replaceAll("$1");
            line = line.replace("**", "").replace("__", "").replace("`", "").trim();
            if (!line.isEmpty()) {
                if (line.length() > 140) {
                    line = line.substring(0, 137).trim() + "...";
                }
                out.add(line);
                if (out.size() >= MAX_NOTES_COUNT) break;
            }
        }
        return out;
    }

    private static List<String> parseNotesArray(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length() && out.size() < MAX_NOTES_COUNT; i++) {
            String item = arr.optString(i, "").trim();
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
        return out;
    }

    private static ReleaseInfo fetchManifestAt(String urlStr, String userAgent, int connectMs, int readMs) {
        if (!isAllowedGithubUrl(urlStr)) return null;
        HttpURLConnection conn = null;
        try {
            conn = openAllowedHttps(urlStr, 3, "application/json", userAgent, connectMs, readMs, false);
            int code = conn.getResponseCode();
            if (code != 200) return null;
            try (InputStream is = conn.getInputStream()) {
                String jsonStr = readStreamUtf8(is, MAX_JSON_BYTES);
                JSONObject o = new JSONObject(jsonStr);
                String tagName = o.optString("tagName", "").trim();
                String versionName = o.optString("versionName", normalizeVersion(tagName)).trim();
                if (tagName.isEmpty() && !versionName.isEmpty()) {
                    tagName = "v" + versionName;
                }
                if (tagName.isEmpty() || versionName.isEmpty()) return null;

                long versionCode = o.optLong("versionCode", 0L);
                String title = o.optString("title", "ZapSticker Som " + tagName);
                List<String> notes = parseNotesArray(o.optJSONArray("notes"));
                String apkUrl = o.optString("apkUrl", "").trim();
                if (!isAllowedGithubUrl(apkUrl)) {
                    apkUrl = RAW_BASE_URL + tagName + "/releases/ZapStickerSom-" + ensureVTag(tagName) + ".apk";
                }
                String sha256 = o.optString("apkSha256", "").trim().toLowerCase(Locale.US);
                long apkSize = o.optLong("apkSizeBytes", 0L);
                String releaseUrl = o.optString("releaseUrl", REPO_RELEASES_URL + "/tag/" + tagName).trim();
                if (!isAllowedGithubUrl(releaseUrl)) {
                    releaseUrl = REPO_RELEASES_URL + "/tag/" + tagName;
                }
                String publishedAt = o.optString("publishedAt", "").trim();
                return new ReleaseInfo(tagName, versionName, versionCode, title, notes, apkUrl, sha256, apkSize, releaseUrl, publishedAt);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static ReleaseInfo fetchFromApi(Context ctx, String currentName, long currentCode, String userAgent) {
        HttpURLConnection conn = null;
        try {
            conn = openAllowedHttps(API_LATEST_URL, 3, "application/vnd.github+json", userAgent, 7000, 10000, true);
            int code = conn.getResponseCode();
            if (code != 200) {
                return null;
            }
            String bodyJson;
            try (InputStream is = conn.getInputStream()) {
                bodyJson = readStreamUtf8(is, MAX_JSON_BYTES);
            }
            JSONObject obj = new JSONObject(bodyJson);
            if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) {
                return null;
            }
            String tagName = obj.optString("tag_name", "").trim();
            if (tagName.isEmpty()) return null;

            String versionName = normalizeVersion(tagName);
            String title = obj.optString("name", "ZapSticker Som " + tagName).trim();
            String mdBody = obj.optString("body", "");
            List<String> notes = extractNotesFromMarkdown(mdBody);
            String releaseUrl = obj.optString("html_url", REPO_RELEASES_URL + "/tag/" + tagName).trim();
            if (!isAllowedGithubUrl(releaseUrl)) {
                releaseUrl = REPO_RELEASES_URL + "/tag/" + tagName;
            }
            String publishedAt = obj.optString("published_at", "").trim();

            String apkUrl = "";
            long apkSizeBytes = 0L;
            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String name = asset.optString("name", "");
                    String dl = asset.optString("browser_download_url", "");
                    if (name.toLowerCase(Locale.US).endsWith(".apk") && isAllowedGithubUrl(dl)) {
                        apkUrl = dl.trim();
                        apkSizeBytes = asset.optLong("size", 0L);
                        break;
                    }
                }
            }

            if (apkUrl.isEmpty() && !mdBody.isEmpty()) {
                Matcher m = APK_BODY_PATTERN.matcher(mdBody);
                if (m.find()) {
                    String found = m.group(0);
                    if (isAllowedGithubUrl(found)) {
                        apkUrl = found;
                    }
                }
            }

            if (apkUrl.isEmpty()) {
                apkUrl = RAW_BASE_URL + tagName + "/releases/ZapStickerSom-" + ensureVTag(tagName) + ".apk";
            }

            ReleaseInfo rel = new ReleaseInfo(tagName, versionName, 0L, title, notes, apkUrl, "", apkSizeBytes, releaseUrl, publishedAt);

            // Enrich with SHA-256 / versionCode / size / clean notes from releases/latest.json when newer
            if (isNewer(rel, currentName, currentCode)) {
                ReleaseInfo manifest = fetchManifestAt(RAW_BASE_URL + tagName + "/releases/latest.json", userAgent, 4000, 4000);
                if (manifest != null && normalizeVersion(manifest.versionName).equals(normalizeVersion(versionName))) {
                    String finalApkUrl = !manifest.apkUrl.isEmpty() ? manifest.apkUrl : apkUrl;
                    String finalSha = manifest.apkSha256;
                    long finalSize = manifest.apkSizeBytes > 0L ? manifest.apkSizeBytes : apkSizeBytes;
                    long finalCode = manifest.versionCode;
                    List<String> finalNotes = !manifest.notes.isEmpty() ? manifest.notes : notes;
                    String finalTitle = !manifest.title.isEmpty() ? manifest.title : title;
                    String finalReleaseUrl = !manifest.releaseUrl.isEmpty() ? manifest.releaseUrl : releaseUrl;
                    String finalPublished = !publishedAt.isEmpty() ? publishedAt : manifest.publishedAt;
                    rel = new ReleaseInfo(tagName, versionName, finalCode, finalTitle, finalNotes, finalApkUrl, finalSha, finalSize, finalReleaseUrl, finalPublished);
                }
            }
            return rel;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static ReleaseInfo fetchFromWebRedirectFallback(String userAgent) {
        HttpURLConnection conn = null;
        String tagName = null;
        try {
            URL url = new URL(WEB_LATEST_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(8000);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", userAgent);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                if (location != null) {
                    Matcher m = TAG_REDIRECT_PATTERN.matcher(location);
                    if (m.find()) {
                        tagName = m.group(1).trim();
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }

        if (tagName != null && !tagName.isEmpty()) {
            ReleaseInfo manifest = fetchManifestAt(RAW_BASE_URL + tagName + "/releases/latest.json", userAgent, 6000, 8000);
            if (manifest != null) {
                return manifest;
            }
            String vTag = ensureVTag(tagName);
            String apkUrl = RAW_BASE_URL + tagName + "/releases/ZapStickerSom-" + vTag + ".apk";
            String releaseUrl = REPO_RELEASES_URL + "/tag/" + tagName;
            return new ReleaseInfo(
                    tagName,
                    normalizeVersion(tagName),
                    0L,
                    "ZapSticker Som " + vTag,
                    new ArrayList<>(),
                    apkUrl,
                    "",
                    0L,
                    releaseUrl,
                    ""
            );
        }

        return fetchManifestAt(RAW_BASE_URL + "main/releases/latest.json", userAgent, 6000, 8000);
    }

    public static ReleaseInfo fetchLatestRelease(Context ctx) throws IOException {
        String currentName = getInstalledVersionName(ctx);
        long currentCode = getInstalledVersionCode(ctx);
        String userAgent = userAgentFor(ctx);

        ReleaseInfo rel = fetchFromApi(ctx, currentName, currentCode, userAgent);
        if (rel == null) {
            rel = fetchFromWebRedirectFallback(userAgent);
        }
        if (rel == null) {
            throw new IOException("Não foi possível consultar o GitHub agora.");
        }

        saveLastCheckNow(ctx);

        if (!isNewer(rel, currentName, currentCode)) {
            File stale = ApkUpdateProvider.getUpdateApkFile(ctx);
            if (stale.exists()) {
                //noinspection ResultOfMethodCallIgnored
                stale.delete();
            }
        }
        return rel;
    }

    private static boolean hasZipMagic(File file) {
        if (file == null || !file.exists() || file.length() < 4) return false;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] h = new byte[4];
            if (fis.read(h) != 4) return false;
            return h[0] == 0x50 && h[1] == 0x4B && h[2] == 0x03 && h[3] == 0x04;
        } catch (Exception e) {
            return false;
        }
    }

    private static String computeSha256Hex(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) != -1) {
                digest.update(buf, 0, n);
            }
        }
        return bytesToHex(digest.digest());
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static boolean verifyApkPackageInfo(Context ctx, File apkFile, ReleaseInfo expectedRel, boolean requireExactMatch) throws IOException {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo info = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
        if (info == null || info.packageName == null) {
            return false;
        }
        if (!ctx.getPackageName().equals(info.packageName)) {
            throw new IOException("O APK baixado pertence a outro aplicativo.");
        }
        String installedName = getInstalledVersionName(ctx);
        long installedCode = getInstalledVersionCode(ctx);
        long apkCode = readVersionCode(info);
        String apkName = info.versionName != null ? info.versionName.trim() : "";

        boolean newerThanInstalled = apkCode > installedCode || compareVersions(apkName, installedName) > 0;
        if (!newerThanInstalled) {
            return false;
        }
        if (requireExactMatch && expectedRel != null) {
            if (!expectedRel.versionName.isEmpty() && !apkName.isEmpty()) {
                if (compareVersions(apkName, expectedRel.versionName) != 0) {
                    return false;
                }
            }
            if (expectedRel.versionCode > 0L && apkCode > 0L && apkCode != expectedRel.versionCode) {
                return false;
            }
        }
        return true;
    }

    public static boolean isCachedApkValidForRelease(Context ctx, ReleaseInfo rel) {
        if (rel == null) return false;
        File apkFile = ApkUpdateProvider.getUpdateApkFile(ctx);
        if (!apkFile.exists() || !apkFile.isFile()) return false;
        long len = apkFile.length();
        if (len < MIN_APK_BYTES || len > MAX_APK_BYTES) return false;
        if (!hasZipMagic(apkFile)) return false;
        try {
            if (!rel.apkSha256.isEmpty()) {
                String actual = computeSha256Hex(apkFile);
                if (!rel.apkSha256.equalsIgnoreCase(actual)) {
                    return false;
                }
            }
            return verifyApkPackageInfo(ctx, apkFile, rel, true);
        } catch (Exception e) {
            return false;
        }
    }

    public static File downloadAndVerifyApk(
            Context ctx,
            ReleaseInfo rel,
            AtomicBoolean cancelled,
            ProgressCallback cb
    ) throws IOException {
        if (rel == null || !isAllowedGithubUrl(rel.apkUrl)) {
            throw new IOException("Link de download inválido para esta versão.");
        }

        File updateDir = ApkUpdateProvider.getUpdateDir(ctx);
        File finalFile = ApkUpdateProvider.getUpdateApkFile(ctx);

        if (isCachedApkValidForRelease(ctx, rel)) {
            if (cb != null) {
                long sz = finalFile.length();
                cb.onProgress(100, sz, sz);
            }
            return finalFile;
        }

        File partFile = new File(updateDir, "update.apk.part");
        if (partFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
        }

        HttpURLConnection conn = null;
        try {
            conn = openAllowedHttps(rel.apkUrl, 5, "application/octet-stream", userAgentFor(ctx), 10000, 25000, false);
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("Não foi possível baixar o APK (HTTP " + code + ").");
            }

            long contentLen = conn.getContentLengthLong();
            long totalBytes = contentLen > 0L ? contentLen : rel.apkSizeBytes;
            if (totalBytes > MAX_APK_BYTES) {
                throw new IOException("Arquivo APK excede o limite de segurança.");
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long downloaded = 0L;
            long lastEmitMs = 0L;
            int lastEmitPct = -1;

            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partFile)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        throw new CancelledException();
                    }
                    downloaded += n;
                    if (downloaded > MAX_APK_BYTES) {
                        throw new IOException("Arquivo APK excede o limite de segurança.");
                    }
                    out.write(buf, 0, n);
                    digest.update(buf, 0, n);

                    if (cb != null) {
                        long now = System.currentTimeMillis();
                        int pct = totalBytes > 0L
                                ? (int) Math.min(99L, (downloaded * 100L) / totalBytes)
                                : -1;
                        boolean pctJump = pct >= 0 && lastEmitPct >= 0 && (pct - lastEmitPct >= 2);
                        if (now - lastEmitMs >= 120L || pctJump || lastEmitMs == 0L) {
                            cb.onProgress(pct, downloaded, totalBytes);
                            lastEmitMs = now;
                            lastEmitPct = pct;
                        }
                    }
                }
                out.getFD().sync();
            }

            if (cancelled != null && cancelled.get()) {
                throw new CancelledException();
            }

            if (downloaded < MIN_APK_BYTES) {
                throw new IOException("O arquivo baixado parece incompleto. Tente novamente.");
            }
            if (!hasZipMagic(partFile)) {
                throw new IOException("O arquivo baixado não é um pacote APK válido.");
            }

            if (!rel.apkSha256.isEmpty()) {
                String actualSha = bytesToHex(digest.digest());
                if (!rel.apkSha256.equalsIgnoreCase(actualSha)) {
                    throw new IOException("Falha na verificação de segurança (SHA-256). Baixe novamente.");
                }
            }

            if (!verifyApkPackageInfo(ctx, partFile, rel, false)) {
                throw new IOException("O APK baixado não é mais novo que a versão instalada.");
            }

            if (finalFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                finalFile.delete();
            }
            if (!partFile.renameTo(finalFile)) {
                try (FileInputStream fis = new FileInputStream(partFile);
                     FileOutputStream fos = new FileOutputStream(finalFile)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = fis.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                    }
                    fos.getFD().sync();
                }
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
            }

            if (cb != null) {
                cb.onProgress(100, downloaded, downloaded);
            }
            return finalFile;
        } catch (CancelledException ce) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
            throw ce;
        } catch (IOException ioe) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
            throw ioe;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
            throw new IOException(e.getMessage() != null ? e.getMessage() : "Falha ao verificar o APK baixado.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
