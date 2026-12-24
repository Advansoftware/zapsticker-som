package com.advansoftware.zapstickersom;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;

/**
 * Mirrors Meta's official WhatsApp WhitelistCheck helper to determine
 * whether a sticker pack is already added to WhatsApp Consumer or Business.
 */
final class WhitelistCheck {
    static final String CONSUMER_WHATSAPP_PACKAGE_NAME = "com.whatsapp";
    static final String SMB_WHATSAPP_PACKAGE_NAME = "com.whatsapp.w4b";
    private static final String AUTHORITY_QUERY_PARAM = "authority";
    private static final String IDENTIFIER_QUERY_PARAM = "identifier";
    private static final String CONTENT_PROVIDER_SUFFIX = ".provider.sticker_whitelist_check";
    private static final String QUERY_PATH = "is_whitelisted";
    private static final String QUERY_RESULT_COLUMN_NAME = "result";

    private WhitelistCheck() {}

    static boolean isWhatsAppConsumerAppInstalled(PackageManager pm) {
        return isPackageInstalled(CONSUMER_WHATSAPP_PACKAGE_NAME, pm);
    }

    static boolean isWhatsAppSmbAppInstalled(PackageManager pm) {
        return isPackageInstalled(SMB_WHATSAPP_PACKAGE_NAME, pm);
    }

    static boolean isAnyWhatsAppInstalled(PackageManager pm) {
        return isWhatsAppConsumerAppInstalled(pm) || isWhatsAppSmbAppInstalled(pm);
    }

    static boolean isStickerPackWhitelistedInConsumer(Context context, String identifier) {
        return isWhitelistedFromProvider(context, identifier, CONSUMER_WHATSAPP_PACKAGE_NAME);
    }

    static boolean isStickerPackWhitelistedInSmb(Context context, String identifier) {
        return isWhitelistedFromProvider(context, identifier, SMB_WHATSAPP_PACKAGE_NAME);
    }

    static boolean isWhitelistedInAnyInstalled(Context context, String identifier) {
        PackageManager pm = context.getPackageManager();
        boolean consumerInstalled = isWhatsAppConsumerAppInstalled(pm);
        boolean smbInstalled = isWhatsAppSmbAppInstalled(pm);
        if (!consumerInstalled && !smbInstalled) return false;
        boolean consumerAdded = !consumerInstalled || isStickerPackWhitelistedInConsumer(context, identifier);
        boolean smbAdded = !smbInstalled || isStickerPackWhitelistedInSmb(context, identifier);
        return consumerAdded && smbAdded;
    }

    private static boolean isWhitelistedFromProvider(Context context, String identifier, String whatsappPackageName) {
        PackageManager pm = context.getPackageManager();
        if (!isPackageInstalled(whatsappPackageName, pm)) {
            return true;
        }
        String providerAuthority = whatsappPackageName + CONTENT_PROVIDER_SUFFIX;
        ProviderInfo info = pm.resolveContentProvider(providerAuthority, PackageManager.GET_META_DATA);
        if (info == null) {
            return false;
        }
        Uri queryUri = new Uri.Builder()
                .scheme(ContentResolver.SCHEME_CONTENT)
                .authority(providerAuthority)
                .appendPath(QUERY_PATH)
                .appendQueryParameter(AUTHORITY_QUERY_PARAM, StickerContentProvider.AUTHORITY)
                .appendQueryParameter(IDENTIFIER_QUERY_PARAM, identifier)
                .build();
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(queryUri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(QUERY_RESULT_COLUMN_NAME);
                if (idx >= 0) {
                    return cursor.getInt(idx) == 1;
                }
            }
        } catch (Exception ignored) {
            return false;
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {}
            }
        }
        return false;
    }

    static boolean isPackageInstalled(String packageName, PackageManager pm) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
            return ai != null && ai.enabled;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
