package com.kashif.shield.updater;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.SettingsStore;

import org.json.JSONObject;

/**
 * In-App OTA Self-Updater connected to your Cloudflare Storefront (outside Google Play).
 */
public class OtaUpdater {

    public static final int CURRENT_VERSION_CODE = 5;
    public static final String CURRENT_VERSION_NAME = "2.6.0";

    public static class UpdateInfo {
        public boolean updateAvailable;
        public String latestVersion;
        public int versionCode;
        public String downloadUrl;
        public String changelogAr;
    }

    public static UpdateInfo checkForUpdates(Context ctx) throws Exception {
        SettingsStore prefs = new SettingsStore(ctx);
        CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl());
        UpdateInfo info = new UpdateInfo();
        if (!api.isConfigured()) {
            info.updateAvailable = false;
            info.latestVersion = CURRENT_VERSION_NAME;
            info.versionCode = CURRENT_VERSION_CODE;
            info.changelogAr = "أنت تستخدم أحدث إصدار (" + CURRENT_VERSION_NAME + "). اربط رابط Cloudflare Storefront للتحقق من التحديثات التلقائية.";
            return info;
        }
        JSONObject res = api.fetchLatestAppVersion();
        info.latestVersion = res.optString("latest_version", CURRENT_VERSION_NAME);
        info.versionCode = res.optInt("version_code", CURRENT_VERSION_CODE);
        String rel = res.optString("apk_download_url", "");
        info.downloadUrl = rel.startsWith("http") ? rel : (prefs.getApiBaseUrl() + rel);
        info.changelogAr = res.optString("changelog_ar", "");
        info.updateAvailable = info.versionCode > CURRENT_VERSION_CODE;
        return info;
    }

    public static void openDownload(Context ctx, String url) {
        if (url == null || url.isEmpty()) return;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }
}
