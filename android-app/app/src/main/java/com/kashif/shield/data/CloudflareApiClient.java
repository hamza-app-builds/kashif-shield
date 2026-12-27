package com.kashif.shield.data;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Kashif Shield v2.8.0 Cloudflare Workers Edge HTTP Client.
 * Unified authenticated client: ALWAYS passes the Keystore-encrypted Device Bearer Token
 * via CloudflareApiClient.fromPrefs(prefs). Supports verified OTP auth, rotating Refresh
 * Tokens, Session Revocation, Family Shield BOLA-protected APIs, and Directory Search.
 */
public class CloudflareApiClient {

    private final String baseUrl;
    private final String bearerToken;

    public static CloudflareApiClient fromPrefs(SettingsStore prefs) {
        if (prefs == null) return new CloudflareApiClient("", "");
        return new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
    }

    public CloudflareApiClient(String baseUrl, String bearerToken) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.bearerToken = bearerToken == null ? "" : bearerToken.trim();
    }

    public boolean isConfigured() {
        return !baseUrl.isEmpty() && (baseUrl.startsWith("https://")
                || baseUrl.startsWith("http://127.0.0.1")
                || baseUrl.startsWith("http://10.0.2.2"));
    }

    public boolean hasAuthToken() {
        return !bearerToken.isEmpty();
    }

    public JSONObject requestOtp(String phone, String deviceId, String channel) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        body.put("device_id", deviceId);
        body.put("channel", channel == null ? "telegram" : channel);
        return post("/api/v1/auth/otp/request", body);
    }

    public JSONObject verifyOtp(String phone, String deviceId, String otpId, String otpCode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        body.put("device_id", deviceId);
        body.put("otp_id", otpId);
        body.put("otp_code", otpCode);
        return post("/api/v1/auth/otp/verify", body);
    }

    public JSONObject refreshSession(String refreshToken, String deviceId) throws Exception {
        JSONObject body = new JSONObject();
        body.put("refresh_token", refreshToken);
        body.put("device_id", deviceId);
        return post("/api/v1/auth/refresh", body);
    }

    public JSONObject revokeSession(String sessionId, boolean revokeAll) throws Exception {
        JSONObject body = new JSONObject();
        if (revokeAll) {
            body.put("revoke_all", true);
        } else if (sessionId != null && !sessionId.isEmpty()) {
            body.put("session_id", sessionId);
        }
        return post("/api/v1/auth/sessions/revoke", body);
    }

    public JSONObject listSessions() throws Exception {
        return get("/api/v1/auth/sessions");
    }

    public JSONObject get(String pathAndQuery) throws Exception {
        if (!isConfigured()) throw new IllegalStateException("رابط Cloudflare API غير مضبوط");
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + pathAndQuery).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(4500);
        conn.setReadTimeout(6500);
        if (!bearerToken.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        return readJson(conn);
    }

    public JSONObject post(String path, JSONObject body) throws Exception {
        if (!isConfigured()) throw new IllegalStateException("رابط Cloudflare API غير مضبوط");
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(8000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (!bearerToken.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        return readJson(conn);
    }

    public JSONObject lookupCaller(String phone, String viewer, boolean ghost) throws Exception {
        String q = "/api/v1/lookup?phone=" + enc(phone)
                + "&viewer=" + enc(viewer == null ? "" : viewer)
                + "&ghost=" + (ghost ? "1" : "0");
        return get(q);
    }

    public JSONObject searchDirectory(String query, String city, String category) throws Exception {
        String q = "/api/v1/search?q=" + enc(query)
                + "&city=" + enc(city)
                + "&category=" + enc(category);
        return get(q);
    }

    public JSONObject getMyTags(String myPhone) throws Exception {
        return get("/api/v1/my-tags?phone=" + enc(myPhone));
    }

    public JSONObject unlistMyNumber(String phone) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        return post("/api/v1/privacy/unlist", body);
    }

    public JSONObject updateMyProfile(String phone, String nameAr, String city, String category, String website, String email) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        body.put("name_ar", nameAr);
        body.put("city", city);
        body.put("category", category);
        body.put("website", website);
        body.put("email", email);
        return post("/api/v1/profile/update", body);
    }

    public JSONObject reportScamOrTag(String phone, String reasonOrName, boolean isSpam, String reporterPhone) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        body.put("name", reasonOrName);
        body.put("is_spam", isSpam);
        body.put("category", isSpam ? "scam" : "personal");
        body.put("reporter_phone", reporterPhone);
        return post("/api/v1/tags/report", body);
    }

    public JSONObject submitBusiness(String phone, String nameAr, String category, String city, String address, String website, String submittedBy) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        body.put("name_ar", nameAr);
        body.put("category", category);
        body.put("city", city);
        body.put("address", address);
        body.put("website", website);
        body.put("submitted_by", submittedBy);
        body.put("source_channel", "android");
        return post("/api/v1/submissions/business", body);
    }

    public JSONObject registerFamilyPushToken(String phone, String deviceId, String fcmToken) throws Exception {
        JSONObject body = new JSONObject();
        body.put("phone", phone);
        body.put("device_id", deviceId);
        body.put("fcm_token", fcmToken);
        return post("/api/v1/family/register-token", body);
    }

    public JSONObject fetchDeltaSyncPack() throws Exception {
        return get("/api/v1/sync/delta");
    }

    public JSONObject fetchDeltaSyncManifest() throws Exception {
        return get("/api/v1/sync/delta?manifest=1");
    }

    public JSONObject fetchDeltaSyncPage(String snapshotId, int pageIndex) throws Exception {
        if (snapshotId == null || snapshotId.trim().isEmpty() || pageIndex < 0) {
            throw new IllegalArgumentException("بيانات صفحة المزامنة غير صالحة");
        }
        return get("/api/v1/sync/delta?snapshot_id=" + enc(snapshotId)
                + "&page=" + pageIndex);
    }

    public JSONObject fetchLatestAppVersion() throws Exception {
        return get("/api/v1/store/latest?slug=kashif-shield");
    }

    private static String enc(String v) throws Exception {
        return URLEncoder.encode(v == null ? "" : v, "UTF-8");
    }

    private static JSONObject readJson(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        return new JSONObject(sb.length() > 0 ? sb.toString() : "{}");
    }
}
