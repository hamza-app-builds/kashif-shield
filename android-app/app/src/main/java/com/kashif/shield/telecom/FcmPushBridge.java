package com.kashif.shield.telecom;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;

import java.util.Map;

/**
 * v2.5 Firebase Cloud Messaging (FCM) Push Payload Adapter.
 * Handles incoming high-priority FCM data messages (FAMILY_SCAM_ALERT / FAMILY_REMOTE_COMMAND)
 * with sub-second Doze wakeup, sharing the exact same alarm & remote-hangup pipeline as our
 * Cloudflare polling fallback!
 */
public class FcmPushBridge {

    public static void onNewFcmToken(Context ctx, String token) {
        if (token == null || token.trim().isEmpty()) return;
        SettingsStore prefs = new SettingsStore(ctx);
        prefs.setFcmToken(token.trim());
        com.kashif.shield.data.CloudflareApiClient api =
                new com.kashif.shield.data.CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
        if (api.isConfigured()) {
            java.util.concurrent.Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    api.registerFamilyPushToken(prefs.getUserPhone(), android.os.Build.MODEL, token.trim());
                } catch (Exception ignored) {}
            });
        }
    }

    public static void handleIncomingDataMessage(Context ctx, Map<String, String> data) {
        if (data == null || data.isEmpty()) return;
        String type = data.get("type");

        if ("FAMILY_REMOTE_COMMAND".equals(type)) {
            String cmd = data.get("command");
            String caller = data.get("caller_phone");
            String guardian = data.get("guardian_name");
            FamilyShieldController.executeRemoteCommand(ctx, cmd, caller, guardian);
        } else if ("FAMILY_SCAM_ALERT".equals(type)) {
            KashifDbHelper.FamilyAlertRecord rec = new KashifDbHelper.FamilyAlertRecord();
            rec.id = data.get("alert_id") != null ? data.get("alert_id") : ("fcm_" + System.currentTimeMillis());
            rec.protectedLabel = data.get("protected_label") != null ? data.get("protected_label") : "العائلة";
            rec.protectedPhone = data.get("protected_phone") != null ? data.get("protected_phone") : "";
            rec.callerPhone = data.get("caller_phone") != null ? data.get("caller_phone") : "رقم مجهول";
            try { rec.riskScore = Integer.parseInt(data.get("risk_score")); } catch (Exception e) { rec.riskScore = 92; }
            rec.reason = data.get("reason") != null ? data.get("reason") : "اشتباه احتيال بنكي";
            rec.status = "active";
            rec.createdAt = System.currentTimeMillis();
            KashifDbHelper.getInstance(ctx).saveFamilyAlert(rec);

            ScamAlarmSoundEngine.playScamAlarm(ctx, ScamAlarmSoundEngine.ROLE_GUARDIAN,
                    "إنذار طوارئ فوري من درع العائلة! هاتف " + rec.protectedLabel + " في مكالمة احتيالية محتملة.");

            Intent svc = new Intent(ctx, FamilyGuardianForegroundService.class);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(svc);
                else ctx.startService(svc);
            } catch (Exception ignored) {}
        }
    }
}
