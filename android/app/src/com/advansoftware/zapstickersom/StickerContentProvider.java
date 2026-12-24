package com.advansoftware.zapstickersom;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Collections;
import java.util.List;

/**
 * Official WhatsApp StickerContentProvider (Dec 2026 spec) supporting animated WebP
 * packs with optional sticker_sound_file_name (.opus / .m4a) audio tracks.
 */
public class StickerContentProvider extends ContentProvider {
    private static final String TAG = "ZapStickerProvider";
    public static final String AUTHORITY = "com.advansoftware.zapstickersom.stickercontentprovider";

    public static final String STICKER_PACK_IDENTIFIER_IN_QUERY = "sticker_pack_identifier";
    public static final String STICKER_PACK_NAME_IN_QUERY = "sticker_pack_name";
    public static final String STICKER_PACK_PUBLISHER_IN_QUERY = "sticker_pack_publisher";
    public static final String STICKER_PACK_ICON_IN_QUERY = "sticker_pack_icon";
    public static final String ANDROID_APP_DOWNLOAD_LINK_IN_QUERY = "android_play_store_link";
    public static final String IOS_APP_DOWNLOAD_LINK_IN_QUERY = "ios_app_download_link";
    public static final String PUBLISHER_EMAIL = "sticker_pack_publisher_email";
    public static final String PUBLISHER_WEBSITE = "sticker_pack_publisher_website";
    public static final String PRIVACY_POLICY_WEBSITE = "sticker_pack_privacy_policy_website";
    public static final String LICENSE_AGREEMENT_WEBSITE = "sticker_pack_license_agreement_website";
    public static final String IMAGE_DATA_VERSION = "image_data_version";
    public static final String AVOID_CACHE = "whatsapp_will_not_cache_stickers";
    public static final String ANIMATED_STICKER_PACK = "animated_sticker_pack";

    public static final String STICKER_FILE_NAME_IN_QUERY = "sticker_file_name";
    public static final String STICKER_FILE_EMOJI_IN_QUERY = "sticker_emoji";
    public static final String STICKER_FILE_ACCESSIBILITY_TEXT_IN_QUERY = "sticker_accessibility_text";
    public static final String STICKER_SOUND_FILE_NAME_IN_QUERY = "sticker_sound_file_name";

    static final String METADATA = "metadata";
    static final String STICKERS = "stickers";
    static final String STICKERS_ASSET = "stickers_asset";

    private static final int METADATA_CODE = 1;
    private static final int METADATA_CODE_FOR_SINGLE_PACK = 2;
    private static final int STICKERS_CODE = 3;
    private static final int STICKERS_ASSET_CODE = 4;

    private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);

    static {
        MATCHER.addURI(AUTHORITY, METADATA, METADATA_CODE);
        MATCHER.addURI(AUTHORITY, METADATA + "/*", METADATA_CODE_FOR_SINGLE_PACK);
        MATCHER.addURI(AUTHORITY, STICKERS + "/*", STICKERS_CODE);
        MATCHER.addURI(AUTHORITY, STICKERS_ASSET + "/*/*", STICKERS_ASSET_CODE);
    }

    static Uri buildMetadataUri() {
        return new Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority(AUTHORITY)
                .appendPath(METADATA)
                .build();
    }

    static Uri buildSingleMetadataUri(String packId) {
        return new Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority(AUTHORITY)
                .appendPath(METADATA)
                .appendPath(packId)
                .build();
    }

    static Uri buildStickersUri(String packId) {
        return new Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority(AUTHORITY)
                .appendPath(STICKERS)
                .appendPath(packId)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context context = getContext();
        if (context == null) return null;

        int code = MATCHER.match(uri);
        if (code == METADATA_CODE) {
            return buildPackCursor(context, uri, StickerStore.loadPacks(context));
        } else if (code == METADATA_CODE_FOR_SINGLE_PACK) {
            String packId = uri.getLastPathSegment();
            StickerStore.PackRecord pack = StickerStore.findPackByIdentifier(context, packId);
            List<StickerStore.PackRecord> single = pack != null
                    ? Collections.singletonList(pack)
                    : Collections.emptyList();
            return buildPackCursor(context, uri, single);
        } else if (code == STICKERS_CODE) {
            return buildStickersCursor(context, uri);
        }
        throw new IllegalArgumentException("Unknown URI: " + uri);
    }

    private Cursor buildPackCursor(Context context, Uri uri, List<StickerStore.PackRecord> packs) {
        MatrixCursor cursor = new MatrixCursor(new String[]{
                STICKER_PACK_IDENTIFIER_IN_QUERY,
                STICKER_PACK_NAME_IN_QUERY,
                STICKER_PACK_PUBLISHER_IN_QUERY,
                STICKER_PACK_ICON_IN_QUERY,
                ANDROID_APP_DOWNLOAD_LINK_IN_QUERY,
                IOS_APP_DOWNLOAD_LINK_IN_QUERY,
                PUBLISHER_EMAIL,
                PUBLISHER_WEBSITE,
                PRIVACY_POLICY_WEBSITE,
                LICENSE_AGREEMENT_WEBSITE,
                IMAGE_DATA_VERSION,
                AVOID_CACHE,
                ANIMATED_STICKER_PACK
        });
        for (StickerStore.PackRecord pack : packs) {
            MatrixCursor.RowBuilder row = cursor.newRow();
            row.add(pack.identifier);
            row.add(pack.name);
            row.add(pack.publisher);
            row.add(pack.trayImageFile);
            row.add("");
            row.add("");
            row.add("");
            row.add("");
            row.add("");
            row.add("");
            row.add(pack.imageDataVersion);
            row.add(0); // avoid_cache deprecated
            row.add(1); // animated_sticker_pack = true
        }
        cursor.setNotificationUri(context.getContentResolver(), uri);
        return cursor;
    }

    private Cursor buildStickersCursor(Context context, Uri uri) {
        String packId = uri.getLastPathSegment();
        MatrixCursor cursor = new MatrixCursor(new String[]{
                STICKER_FILE_NAME_IN_QUERY,
                STICKER_FILE_EMOJI_IN_QUERY,
                STICKER_FILE_ACCESSIBILITY_TEXT_IN_QUERY,
                STICKER_SOUND_FILE_NAME_IN_QUERY
        });
        StickerStore.PackRecord pack = StickerStore.findPackByIdentifier(context, packId);
        if (pack != null) {
            List<StickerStore.StickerRecord> stickers = StickerStore.getEffectiveStickersForPack(pack);
            for (StickerStore.StickerRecord s : stickers) {
                cursor.addRow(new Object[]{
                        s.imageFileName,
                        s.emojis,
                        s.accessibilityText,
                        TextUtils.isEmpty(s.soundFileName) ? null : s.soundFileName
                });
            }
        }
        cursor.setNotificationUri(context.getContentResolver(), uri);
        return cursor;
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null || MATCHER.match(uri) != STICKERS_ASSET_CODE) {
            return null;
        }
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() != 3) {
            throw new IllegalArgumentException("Expected 3 path segments for URI: " + uri);
        }
        String packId = segs.get(1);
        String fileName = segs.get(2);
        File file = StickerStore.resolveAssetFile(context, packId, fileName);
        if (file == null) {
            Log.w(TAG, "Missing sticker asset: " + packId + "/" + fileName);
            throw new FileNotFoundException("Asset not found: " + fileName);
        }
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        return new AssetFileDescriptor(pfd, 0, file.length());
    }

    @Override
    public String getType(Uri uri) {
        int code = MATCHER.match(uri);
        switch (code) {
            case METADATA_CODE:
                return "vnd.android.cursor.dir/vnd." + AUTHORITY + "." + METADATA;
            case METADATA_CODE_FOR_SINGLE_PACK:
                return "vnd.android.cursor.item/vnd." + AUTHORITY + "." + METADATA;
            case STICKERS_CODE:
                return "vnd.android.cursor.dir/vnd." + AUTHORITY + "." + STICKERS;
            case STICKERS_ASSET_CODE:
                String name = uri.getLastPathSegment();
                if (name != null) {
                    if (name.endsWith(".png")) return "image/png";
                    if (name.endsWith(".opus")) return "audio/ogg";
                    if (name.endsWith(".m4a")) return "audio/mp4";
                }
                return "image/webp";
            default:
                throw new IllegalArgumentException("Unknown URI: " + uri);
        }
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Not supported");
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Not supported");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Not supported");
    }
}
