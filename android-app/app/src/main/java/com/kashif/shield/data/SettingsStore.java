package com.kashif.shield.data;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Stores user preferences: Notes Retention Policy, Call Recording Mode, Ghost Mode,
 * Family Senior Auto-Protect, Opt-In Community Sync, and Cloudflare API Endpoint.
 */
public class SettingsStore {
    private static final String PREF = "kashif_shield_prefs";

    public static final String REC_ZERO_AUDIO = "ZERO_AUDIO_SUMMARY_ONLY";
    public static final String REC_AUDIO_AND_SUMMARY = "AUDIO_AND_SUMMARY";
    public static final String REC_OEM_SYNC = "OEM_SYNC_ONLY";
    public static final String REC_OFF = "OFF";

    private final SharedPreferences sp;
    private final SecureTokenStore secureVault;

    public SettingsStore(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        this.sp = appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        this.secureVault = new SecureTokenStore(appCtx);
        migrateLegacyPlaintextTokenIfPresent();
    }

    private void migrateLegacyPlaintextTokenIfPresent() {
        if (sp.contains("device_token")) {
            String legacy = sp.getString("device_token", "");
            if (legacy != null && !legacy.isEmpty() && secureVault.getSecret("device_token").isEmpty()) {
                secureVault.putSecret("device_token", legacy);
            }
            sp.edit().remove("device_token").apply();
        }
    }

    public String getApiBaseUrl() { return sp.getString("api_base_url", ""); }
    public void setApiBaseUrl(String url) { sp.edit().putString("api_base_url", url == null ? "" : url.trim().replaceAll("/+$", "")).apply(); }

    /** Last fully downloaded immutable public-directory snapshot; used to avoid repeat data usage. */
    public String getLastDirectorySnapshotId() { return sp.getString("last_directory_snapshot_id", ""); }
    public void setLastDirectorySnapshotId(String id) {
        sp.edit().putString("last_directory_snapshot_id", id == null ? "" : id.trim()).apply();
    }

    public String getUserPhone() { return sp.getString("user_phone", "+201000000001"); }
    public void setUserPhone(String phone) { sp.edit().putString("user_phone", phone).apply(); }

    public String getUserName() { return sp.getString("user_name", "مستخدم كاشف شيلد"); }
    public void setUserName(String name) { sp.edit().putString("user_name", name).apply(); }

    public boolean isGhostMode() { return sp.getBoolean("ghost_mode", false); }
    public void setGhostMode(boolean v) { sp.edit().putBoolean("ghost_mode", v).apply(); }

    public boolean isAutoBlockSpam() { return sp.getBoolean("auto_block_spam", true); }
    public void setAutoBlockSpam(boolean v) { sp.edit().putBoolean("auto_block_spam", v).apply(); }

    public boolean isSeniorAutoProtect() { return sp.getBoolean("senior_auto_protect", true); }
    public void setSeniorAutoProtect(boolean v) { sp.edit().putBoolean("senior_auto_protect", v).apply(); }

    public boolean isCommunitySyncConsent() { return sp.getBoolean("community_sync_consent", false); }
    public void setCommunitySyncConsent(boolean v) { sp.edit().putBoolean("community_sync_consent", v).apply(); }

    public String getRecordingMode() { return sp.getString("recording_mode", REC_ZERO_AUDIO); }
    public void setRecordingMode(String mode) { sp.edit().putString("recording_mode", mode).apply(); }

    /**
     * Notes Auto-Retention Period in days: 7, 30, 90, 365, or 0 (keep forever).
     */
    public int getNotesRetentionDays() { return sp.getInt("notes_retention_days", 30); }
    public void setNotesRetentionDays(int days) { sp.edit().putInt("notes_retention_days", days).apply(); }

    public String getGuardianName() { return sp.getString("guardian_name", ""); }
    public void setGuardianName(String name) { sp.edit().putString("guardian_name", name).apply(); }

    public boolean isProtectedDevice() { return sp.getBoolean("is_protected_device", false); }
    public void setProtectedDevice(boolean v) { sp.edit().putBoolean("is_protected_device", v).apply(); }

    public int getBestAudioSourceIndex() { return sp.getInt("best_audio_source_idx", 0); }
    public void setBestAudioSourceIndex(int idx) { sp.edit().putInt("best_audio_source_idx", idx).apply(); }

    public boolean isBiometricLockEnabled() { return sp.getBoolean("biometric_lock", false); }
    public void setBiometricLockEnabled(boolean v) { sp.edit().putBoolean("biometric_lock", v).apply(); }

    public String getDeviceToken() { return secureVault.getSecret("device_token"); }
    public void setDeviceToken(String t) { secureVault.putSecret("device_token", t); }

    public String getRefreshToken() { return secureVault.getSecret("refresh_token"); }
    public void setRefreshToken(String t) { secureVault.putSecret("refresh_token", t); }

    public String getSessionId() { return secureVault.getSecret("session_id"); }
    public void setSessionId(String id) { secureVault.putSecret("session_id", id); }

    public void clearAuthSession() { secureVault.clearAllSecrets(); }

    public boolean isDemoModeEnabled() { return sp.getBoolean("demo_mode_enabled", false); }
    public void setDemoModeEnabled(boolean v) { sp.edit().putBoolean("demo_mode_enabled", v).apply(); }

    public String getCustomAlarmUri(int role) { return sp.getString("custom_alarm_uri_" + role, ""); }
    public void setCustomAlarmUri(int role, String uri) { sp.edit().putString("custom_alarm_uri_" + role, uri == null ? "" : uri).apply(); }

    public boolean isAlarmOverrideSilent() { return sp.getBoolean("alarm_override_silent", true); }
    public void setAlarmOverrideSilent(boolean v) { sp.edit().putBoolean("alarm_override_silent", v).apply(); }

    public boolean isArabicVoiceAlertEnabled() { return sp.getBoolean("arabic_voice_alert", true); }
    public void setArabicVoiceAlertEnabled(boolean v) { sp.edit().putBoolean("arabic_voice_alert", v).apply(); }

    public String getFcmToken() { return sp.getString("fcm_token", ""); }
    public void setFcmToken(String t) { sp.edit().putString("fcm_token", t == null ? "" : t).apply(); }

    public boolean isSeniorLargeFont() { return sp.getBoolean("senior_large_font", false); }
    public void setSeniorLargeFont(boolean v) { sp.edit().putBoolean("senior_large_font", v).apply(); }

    public boolean isLightTheme() { return sp.getBoolean("light_theme", false); }
    public void setLightTheme(boolean v) { sp.edit().putBoolean("light_theme", v).apply(); }

    public boolean isPrivacyAccepted() { return sp.getBoolean("privacy_accepted", false); }
    public void setPrivacyAccepted(boolean v) { sp.edit().putBoolean("privacy_accepted", v).apply(); }

    public org.json.JSONObject exportSettingsJson() {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("api_base_url", getApiBaseUrl());
            o.put("user_phone", getUserPhone());
            o.put("user_name", getUserName());
            o.put("ghost_mode", isGhostMode());
            o.put("auto_block_spam", isAutoBlockSpam());
            o.put("senior_auto_protect", isSeniorAutoProtect());
            o.put("recording_mode", getRecordingMode());
            o.put("notes_retention_days", getNotesRetentionDays());
            o.put("biometric_lock", isBiometricLockEnabled());
            o.put("alarm_override_silent", isAlarmOverrideSilent());
            o.put("arabic_voice_alert", isArabicVoiceAlertEnabled());
            o.put("senior_large_font", isSeniorLargeFont());
            o.put("light_theme", isLightTheme());
        } catch (Exception ignored) {}
        return o;
    }

    public void importSettingsJson(org.json.JSONObject o) {
        if (o == null) return;
        if (o.has("api_base_url")) setApiBaseUrl(o.optString("api_base_url"));
        if (o.has("user_phone")) setUserPhone(o.optString("user_phone"));
        if (o.has("user_name")) setUserName(o.optString("user_name"));
        if (o.has("ghost_mode")) setGhostMode(o.optBoolean("ghost_mode"));
        if (o.has("auto_block_spam")) setAutoBlockSpam(o.optBoolean("auto_block_spam"));
        if (o.has("senior_auto_protect")) setSeniorAutoProtect(o.optBoolean("senior_auto_protect"));
        if (o.has("recording_mode")) setRecordingMode(o.optString("recording_mode"));
        if (o.has("notes_retention_days")) setNotesRetentionDays(o.optInt("notes_retention_days", 30));
        if (o.has("biometric_lock")) setBiometricLockEnabled(o.optBoolean("biometric_lock"));
        if (o.has("alarm_override_silent")) setAlarmOverrideSilent(o.optBoolean("alarm_override_silent", true));
        if (o.has("arabic_voice_alert")) setArabicVoiceAlertEnabled(o.optBoolean("arabic_voice_alert", true));
        if (o.has("senior_large_font")) setSeniorLargeFont(o.optBoolean("senior_large_font", false));
        if (o.has("light_theme")) setLightTheme(o.optBoolean("light_theme", false));
    }
}
