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
 * Lightweight zero-dependency HTTP client communicating with Cloudflare Workers Edge API.
 */
public class CloudflareApiClient {

    private final String baseUrl;

    public CloudflareApiClient(String baseUrl) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
    }

    public boolean isConfigured() {
        return !baseUrl.isEmpty() && (baseUrl.startsWith("http://") || baseUrl.startsWith("https://"));
    }

    public JSONObject get(String pathAndQuery) throws Exception {
        if (!isConfigured()) throw new IllegalStateException("رابط Cloudflare API غير مضبوط");
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + pathAndQuery).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(4500);
        conn.setReadTimeout(6000);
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

    public JSONObject getMyTags(String myPhone) throws Exception {
        return get("/api/v1/my-tags?phone=" + enc(myPhone));
    }

    public JSONObject fetchDeltaSyncPack() throws Exception {
        return get("/api/v1/sync/delta");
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
