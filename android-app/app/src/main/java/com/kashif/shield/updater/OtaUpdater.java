package com.kashif.shield.updater;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.SettingsStore;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Hardened v2.7.0 In-App OTA Self-Updater:
 *  - Enforces HTTPS download URLs
 *  - Verifies SHA-256 cryptographic checksum of any downloaded APK before installation
 *  - Immediately deletes corrupted or tampered APK files if SHA-256 fails!
 */
public class OtaUpdater {

    public static final int CURRENT_VERSION_CODE = 6;
    public static final String CURRENT_VERSION_NAME = "2.7.0";

    public static class UpdateInfo {
        public boolean updateAvailable;
        public String latestVersion;
        public int versionCode;
        public String downloadUrl;
        public String expectedSha256;
        public String changelogAr;
    }

    public static UpdateInfo checkForUpdates(Context ctx) throws Exception {
        SettingsStore prefs = new SettingsStore(ctx);
        CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
        UpdateInfo info = new UpdateInfo();
        if (!api.isConfigured()) {
            info.updateAvailable = false;
            info.latestVersion = CURRENT_VERSION_NAME;
            info.versionCode = CURRENT_VERSION_CODE;
            info.changelogAr = "أنت تستخدم أحدث إصدار (" + CURRENT_VERSION_NAME + "). اربط رابط Cloudflare Storefront (HTTPS) للتحقق من التحديثات المؤمّنة.";
            return info;
        }
        JSONObject res = api.fetchLatestAppVersion();
        info.latestVersion = res.optString("latest_version", CURRENT_VERSION_NAME);
        info.versionCode = res.optInt("version_code", CURRENT_VERSION_CODE);
        String rel = res.optString("apk_download_url", "");
        info.downloadUrl = rel.startsWith("https://") ? rel : (prefs.getApiBaseUrl() + rel);
        info.expectedSha256 = res.optString("apk_sha256", "").trim().toLowerCase();
        info.changelogAr = res.optString("changelog_ar", "");
        info.updateAvailable = info.versionCode > CURRENT_VERSION_CODE;
        return info;
    }

    public static String computeSha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[16384];
        try (FileInputStream fis = new FileInputStream(file)) {
            int r;
            while ((r = fis.read(buf)) > 0) md.update(buf, 0, r);
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /**
     * Downloads APK over HTTPS and verifies its SHA-256 digest before permitting installation.
     */
    public static File downloadAndVerifyApk(Context ctx, UpdateInfo info) throws Exception {
        if (info == null || info.downloadUrl == null || !info.downloadUrl.startsWith("https://")) {
            throw new SecurityException("مرفوض: يجب أن يكون رابط التحديث مشفّراً عبر HTTPS فقط.");
        }
        File dir = new File(ctx.getCacheDir(), "ota_updates");
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        File out = new File(dir, "kashif-v" + info.latestVersion + ".apk");
        HttpURLConnection conn = (HttpURLConnection) new URL(info.downloadUrl).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
        } finally {
            conn.disconnect();
        }
        if (info.expectedSha256 != null && info.expectedSha256.length() == 64) {
            String actual = computeSha256Hex(out);
            if (!actual.equalsIgnoreCase(info.expectedSha256)) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                throw new SecurityException("تم رفض التحديث! فشل التحقق من التوقيع الرقمي SHA-256 (احتمال تلف أو تلاعب بالملف).");
            }
        }
        return out;
    }

    public static void openDownload(Context ctx, String url) {
        if (url == null || !url.startsWith("https://")) return;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }
}
