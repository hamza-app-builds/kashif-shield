package com.kashif.shield.telecom;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.telecom.TelecomManager;

import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Family AI Shield Controller:
 *  - Dispatches instant high-risk scam / OTP-in-Call alerts to paired Family Guardians via Cloudflare
 *  - Polls remote guardian commands during active calls (works even without FCM!)
 *  - Executes real TelecomManager.endCall() + Auto-Block + Reassuring Family Banner on remote command!
 */
public class FamilyShieldController {

    private static final ScheduledExecutorService POLL_EXEC = Executors.newSingleThreadScheduledExecutor();
    private static ScheduledFuture<?> activePollTask;
    private static final java.util.Set<String> EXECUTED_COMMAND_KEYS =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    @SuppressWarnings("MissingPermission")
    public static boolean endActiveCallNow(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) {
                    return tm.endCall();
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static void dispatchScamAlertToFamily(Context ctx, String callerPhone, int riskScore, String reason) {
        SettingsStore prefs = new SettingsStore(ctx);
        KashifDbHelper db = KashifDbHelper.getInstance(ctx);

        // Save locally for immediate history
        KashifDbHelper.FamilyAlertRecord rec = new KashifDbHelper.FamilyAlertRecord();
        rec.id = "local_" + System.currentTimeMillis();
        rec.protectedLabel = prefs.getUserName();
        rec.protectedPhone = prefs.getUserPhone();
        rec.callerPhone = callerPhone;
        rec.riskScore = riskScore;
        rec.reason = reason;
        rec.status = "active";
        rec.createdAt = System.currentTimeMillis();
        db.saveFamilyAlert(rec);

        // Relay to Cloudflare Workers -> Guardians using unified authenticated Bearer client!
        CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
        if (!api.isConfigured()) return;

        POLL_EXEC.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("protected_phone", prefs.getUserPhone());
                body.put("caller_phone", callerPhone);
                body.put("risk_score", riskScore);
                body.put("reason", reason);
                api.post("/api/v1/family/alert", body);
            } catch (Exception ignored) {}
        });
    }

    public static void startCommandPollingDuringCall(Context ctx) {
        stopCommandPolling();
        SettingsStore prefs = new SettingsStore(ctx);
        if (!prefs.isProtectedDevice()) return;
        CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
        if (!api.isConfigured()) return;

        activePollTask = POLL_EXEC.scheduleAtFixedRate(() -> {
            if (!ActiveCallState.isCallActive()) {
                stopCommandPolling();
                return;
            }
            try {
                JSONObject res = api.get("/api/v1/family/commands/poll?protected_phone="
                        + java.net.URLEncoder.encode(prefs.getUserPhone(), "UTF-8"));
                JSONArray cmds = res.optJSONArray("commands");
                if (cmds == null || cmds.length() == 0) return;

                for (int i = 0; i < cmds.length(); i++) {
                    JSONObject c = cmds.optJSONObject(i);
                    if (c == null) continue;
                    String alertId = c.optString("id", "");
                    String cmd = c.optString("remote_command", "");
                    String scammer = c.optString("caller_phone", ActiveCallState.getActivePhone());
                    executeRemoteCommandOnce(ctx, alertId + ":" + cmd, cmd, scammer, prefs.getGuardianName());
                }
            } catch (Exception ignored) {}
        }, 1, 2, TimeUnit.SECONDS);
    }

    public static void stopCommandPolling() {
        if (activePollTask != null) {
            activePollTask.cancel(false);
            activePollTask = null;
        }
    }

    /**
     * Idempotent remote command executor: guarantees that a duplicate HANGUP_AND_BLOCK
     * command (whether delivered via FCM + polling simultaneously or retried) executes ONCE.
     */
    public static boolean executeRemoteCommandOnce(Context ctx, String commandKey, String command, String callerPhone, String guardianName) {
        if (commandKey != null && !commandKey.isEmpty()) {
            if (!EXECUTED_COMMAND_KEYS.add(commandKey)) {
                return false;
            }
            if (EXECUTED_COMMAND_KEYS.size() > 256) {
                EXECUTED_COMMAND_KEYS.clear();
                EXECUTED_COMMAND_KEYS.add(commandKey);
            }
        }
        executeRemoteCommand(ctx, command, callerPhone, guardianName);
        return true;
    }

    public static void executeRemoteCommand(Context ctx, String command, String callerPhone, String guardianName) {
        String gName = (guardianName == null || guardianName.isEmpty()) ? "درع العائلة" : guardianName;
        if ("HANGUP_AND_BLOCK".equals(command)) {
            endActiveCallNow(ctx);
            if (callerPhone != null && !callerPhone.isEmpty()) {
                KashifDbHelper.getInstance(ctx).blockNumber(callerPhone, "تم الحظر عن بُعد عبر درع العائلة (" + gName + ")");
            }
            Intent overlay = new Intent(ctx, CallerOverlayService.class);
            overlay.putExtra("mode", "FAMILY_TERMINATED");
            overlay.putExtra("phone", callerPhone);
            overlay.putExtra("name", "تم حمايتك بنجاح وإغلاق المكالمة");
            overlay.putExtra("alert_reason", "قام (" + gName + ") بقطع المكالمة وحظر الرقم للاشتباه في محاولة احتيال — لا تشارك أي أكواد سرية أبداً.");
            try { ctx.startService(overlay); } catch (Exception ignored) {}
        } else if ("WARN_ONLY".equals(command)) {
            Intent overlay = new Intent(ctx, CallerOverlayService.class);
            overlay.putExtra("mode", "SCAM_ALERT");
            overlay.putExtra("phone", callerPhone);
            overlay.putExtra("name", "تنبيه عاجل من (" + gName + ")");
            overlay.putExtra("spam_score", 90);
            overlay.putExtra("alert_reason", "احذر! قد تكون هذه المكالمة محاولة نصب. لا تُملي أي كود OTP أو بيانات بنكية!");
            try { ctx.startService(overlay); } catch (Exception ignored) {}
        }
    }
}
