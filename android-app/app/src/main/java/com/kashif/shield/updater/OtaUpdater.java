package com.kashif.shield.updater;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.SettingsStore;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Locale;

/**
 * Zero-Trust v2.9.0 In-App OTA Self-Updater:
 *  1. Enforces HTTPS download URLs (never HTTP).
 *  2. Blocks version downgrades (requires versionCode > CURRENT_VERSION_CODE).
 *  3. REJECTS any update with missing, empty, or malformed SHA-256 checksum (fail-closed!).
 *  4. Verifies optional ECDSA-SHA256 publisher manifest signature when configured.
 *  5. Verifies downloaded APK's signing certificate SHA-256 matches the installed app's
 *     signing certificate — immediately deletes any tampered or differently-signed APK!
 */
public class OtaUpdater {

    public static final int CURRENT_VERSION_CODE = 8;
    public static final String CURRENT_VERSION_NAME = "2.9.0";

    public static class UpdateInfo {
        public boolean updateAvailable;
        public String latestVersion;
        public int versionCode;
        public String downloadUrl;
        public String expectedSha256;
        public String manifestSignatureB64;
        public String publisherPubKeyB64;
        public String changelogAr;
    }

    public static UpdateInfo checkForUpdates(Context ctx) throws Exception {
        SettingsStore prefs = new SettingsStore(ctx);
        CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
        UpdateInfo info = new UpdateInfo();
        if (!api.isConfigured()) {
            info.updateAvailable = false;
            info.latestVersion = CURRENT_VERSION_NAME;
            info.versionCode = CURRENT_VERSION_CODE;
            info.changelogAr = "أنت تستخدم أحدث إصدار (" + CURRENT_VERSION_NAME + "). اربط رابط Cloudflare Storefront (HTTPS) للتحقق من التحديثات الموقّعة.";
            return info;
        }
        JSONObject res = api.fetchLatestAppVersion();
        info.latestVersion = res.optString("latest_version", CURRENT_VERSION_NAME);
        info.versionCode = res.optInt("version_code", CURRENT_VERSION_CODE);
        String rel = res.optString("apk_download_url", "");
        info.downloadUrl = rel.startsWith("https://") ? rel : (prefs.getApiBaseUrl() + rel);
        info.expectedSha256 = res.optString("apk_sha256", "").trim().toLowerCase(Locale.US);
        info.manifestSignatureB64 = res.optString("manifest_signature", "").trim();
        info.changelogAr = res.optString("changelog_ar", "");
        info.updateAvailable = info.versionCode > CURRENT_VERSION_CODE
                && isValidSha256Hex(info.expectedSha256)
                && info.downloadUrl.startsWith("https://");
        return info;
    }

    public static boolean isValidSha256Hex(String s) {
        return s != null && s.matches("^[0-9a-fA-F]{64}$");
    }

    /**
     * Pure fail-closed metadata validator (runs before any network download and in CI unit tests).
     */
    public static void validateUpdateMetadata(UpdateInfo info, int currentVersionCode) {
        if (info == null) {
            throw new SecurityException("مرفوض: بيانات التحديث فارغة.");
        }
        if (info.downloadUrl == null || !info.downloadUrl.startsWith("https://")) {
            throw new SecurityException("مرفوض: يجب أن يكون رابط التحديث مشفّراً عبر HTTPS فقط.");
        }
        if (info.versionCode <= currentVersionCode) {
            throw new SecurityException("مرفوض: تم حظر محاولة الرجوع لإصدار أقدم أو مطابق (Downgrade Protection).");
        }
        if (!isValidSha256Hex(info.expectedSha256)) {
            throw new SecurityException("مرفوض: يجب توفير بصمة SHA-256 كاملة (64 حرفاً) للتحديث — يُرفض أي تحديث ببصمة فارغة.");
        }
        if (info.publisherPubKeyB64 != null && !info.publisherPubKeyB64.isEmpty()) {
            if (!verifyManifestSignature(info, info.publisherPubKeyB64)) {
                throw new SecurityException("مرفوض: فشل التحقق من التوقيع الرقمي لبيان التحديث (ECDSA Publisher Signature).");
            }
        }
    }

    public static boolean verifyManifestSignature(UpdateInfo info, String publicKeyDerB64) {
        if (info == null || info.manifestSignatureB64 == null || info.manifestSignatureB64.isEmpty()
                || publicKeyDerB64 == null || publicKeyDerB64.isEmpty()) {
            return false;
        }
        try {
            String canonical = info.latestVersion + "|" + info.versionCode + "|"
                    + info.expectedSha256.toLowerCase(Locale.US) + "|" + info.downloadUrl;
            byte[] keyBytes = Base64.decode(publicKeyDerB64, Base64.DEFAULT);
            PublicKey pub = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(keyBytes));
            java.security.Signature verifier = java.security.Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(pub);
            verifier.update(canonical.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.decode(info.manifestSignatureB64, Base64.DEFAULT));
        } catch (Exception e) {
            return false;
        }
    }

    public static String computeSha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[16384];
        try (FileInputStream fis = new FileInputStream(file)) {
            int r;
            while ((r = fis.read(buf)) > 0) md.update(buf, 0, r);
        }
        return toHex(md.digest());
    }

    public static void verifyFileSha256OrDelete(File file, String expectedSha256) throws Exception {
        if (!isValidSha256Hex(expectedSha256)) {
            if (file != null && file.exists()) //noinspection ResultOfMethodCallIgnored
                file.delete();
            throw new SecurityException("مرفوض: بصمة SHA-256 فارغة أو غير صالحة.");
        }
        String actual = computeSha256Hex(file);
        if (!MessageDigest.isEqual(
                actual.toLowerCase(Locale.US).getBytes(StandardCharsets.UTF_8),
                expectedSha256.toLowerCase(Locale.US).getBytes(StandardCharsets.UTF_8))) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw new SecurityException("تم رفض وحذف التحديث! عدم تطابق بصمة SHA-256 (ملف تالف أو معدل).");
        }
    }

    /**
     * Verifies the downloaded APK is signed by the EXACT same certificate as the currently installed app.
     */
    public static void verifySigningCertificateMatchesInstalled(Context ctx, File apkFile) throws Exception {
        String installedDigest = getInstalledAppCertSha256(ctx);
        String archiveDigest = getArchiveApkCertSha256(ctx, apkFile);
        if (installedDigest == null || archiveDigest == null
                || !MessageDigest.isEqual(
                installedDigest.getBytes(StandardCharsets.UTF_8),
                archiveDigest.getBytes(StandardCharsets.UTF_8))) {
            //noinspection ResultOfMethodCallIgnored
            apkFile.delete();
            throw new SecurityException("تم رفض وحذف التحديث! شهادة توقيع الـ APK لا تطابق شهادة الناشر المثبتة.");
        }
    }

    @SuppressWarnings("deprecation")
    public static String getInstalledAppCertSha256(Context ctx) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(), flags);
        return extractFirstCertSha256(pi);
    }

    @SuppressWarnings("deprecation")
    public static String getArchiveApkCertSha256(Context ctx, File apkFile) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        PackageInfo pi = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
        return extractFirstCertSha256(pi);
    }

    @SuppressWarnings("deprecation")
    private static String extractFirstCertSha256(PackageInfo pi) throws Exception {
        if (pi == null) return null;
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && pi.signingInfo != null) {
            SigningInfo si = pi.signingInfo;
            sigs = si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
        } else {
            sigs = pi.signatures;
        }
        if (sigs == null || sigs.length == 0 || sigs[0] == null) return null;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return toHex(md.digest(sigs[0].toByteArray()));
    }

    private static String toHex(byte[] digest) {
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    /**
     * Full Zero-Trust OTA Download:
     * Metadata check -> HTTPS download -> Mandatory SHA-256 check -> Publisher Signing Cert match.
     */
    public static File downloadAndVerifyApk(Context ctx, UpdateInfo info) throws Exception {
        validateUpdateMetadata(info, CURRENT_VERSION_CODE);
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
        } catch (Exception e) {
            if (out.exists()) //noinspection ResultOfMethodCallIgnored
                out.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
        verifyFileSha256OrDelete(out, info.expectedSha256);
        verifySigningCertificateMatchesInstalled(ctx, out);
        return out;
    }

    public static void cleanupFailedUpdates(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "ota_updates");
        if (!dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    public static void openDownload(Context ctx, String url) {
        if (url == null || !url.startsWith("https://")) return;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }
}
