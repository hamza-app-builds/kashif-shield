package com.kashif.shield.telecom;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;
import com.kashif.shield.ui.MainActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Low-Battery Background Guardian Service:
 * Monitors paired family devices on Cloudflare Workers even when the Guardian's phone screen
 * is locked, and fires a High-Priority Emergency Alarm Notification with a direct
 * [🛑 قفل المكالمة وحظر النصاب] Remote Hangup action!
 */
public class FamilyGuardianForegroundService extends Service {

    public static final String CHANNEL_GUARD = "kashif_family_guard";
    public static final String CHANNEL_EMERGENCY = "kashif_family_emergency_v2";
    public static final String ACTION_REMOTE_HANGUP = "com.kashif.shield.ACTION_REMOTE_HANGUP";

    private ScheduledExecutorService exec;
    private final Set<String> notifiedAlertIds = new HashSet<>();

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_REMOTE_HANGUP.equals(intent.getAction())) {
            String alertId = intent.getStringExtra("alert_id");
            String callerPhone = intent.getStringExtra("caller_phone");
            sendRemoteHangupCommandAsync(alertId, callerPhone);
            return START_STICKY;
        }

        Notification ongoing = buildOngoingNotification();
        startForeground(1001, ongoing);

        if (exec == null) {
            exec = Executors.newSingleThreadScheduledExecutor();
            exec.scheduleAtFixedRate(this::pollFamilyAlerts, 3, 12, TimeUnit.SECONDS);
        }
        return START_STICKY;
    }

    private void pollFamilyAlerts() {
        SettingsStore prefs = new SettingsStore(this);
        CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
        if (!api.isConfigured()) return;

        try {
            JSONObject res = api.get("/api/v1/family/alerts?guardian="
                    + java.net.URLEncoder.encode(prefs.getUserPhone(), "UTF-8"));
            JSONArray alerts = res.optJSONArray("alerts");
            if (alerts == null) return;
            for (int i = 0; i < alerts.length(); i++) {
                JSONObject a = alerts.optJSONObject(i);
                if (a == null) continue;
                String id = a.optString("id", "");
                String status = a.optString("status", "");
                if (!id.isEmpty() && "active".equals(status) && !notifiedAlertIds.contains(id)) {
                    notifiedAlertIds.add(id);
                    KashifDbHelper.FamilyAlertRecord rec = new KashifDbHelper.FamilyAlertRecord();
                    rec.id = id;
                    rec.protectedLabel = a.optString("protected_label", "العائلة");
                    rec.protectedPhone = a.optString("protected_phone", "");
                    rec.callerPhone = a.optString("caller_phone", "");
                    rec.riskScore = a.optInt("risk_score", 90);
                    rec.reason = a.optString("reason", "");
                    rec.status = status;
                    rec.createdAt = System.currentTimeMillis();
                    KashifDbHelper.getInstance(this).saveFamilyAlert(rec);
                    fireEmergencyNotification(rec);
                }
            }
        } catch (Exception ignored) {}
    }

    private void sendRemoteHangupCommandAsync(String alertId, String callerPhone) {
        SettingsStore prefs = new SettingsStore(this);
        CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
        if (!api.isConfigured() || alertId == null) return;
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                JSONObject b = new JSONObject();
                b.put("alert_id", alertId);
                b.put("command", "HANGUP_AND_BLOCK");
                b.put("command_id", alertId + ":HANGUP_AND_BLOCK");
                api.post("/api/v1/family/command", b);
                if (callerPhone != null && !callerPhone.isEmpty()) {
                    KashifDbHelper.getInstance(this).blockNumber(callerPhone, "تم الحظر عن بُعد عبر إشعار درع العائلة");
                }
            } catch (Exception ignored) {}
        });
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel guard = new NotificationChannel(CHANNEL_GUARD, "درع العائلة (مراقبة خلفية)", NotificationManager.IMPORTANCE_LOW);
            NotificationChannel emerg = new NotificationChannel(CHANNEL_EMERGENCY, "إنذارات الاحتيال العائلية الطارئة (نغمة مخصصة)", NotificationManager.IMPORTANCE_HIGH);
            emerg.enableVibration(true);
            android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            emerg.setSound(ScamAlarmSoundEngine.getAlarmUriForRole(this, ScamAlarmSoundEngine.ROLE_GUARDIAN), attrs);
            nm.createNotificationChannel(guard);
            nm.createNotificationChannel(emerg);
        }
    }

    private Notification buildOngoingNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_GUARD)
                : new Notification.Builder(this);
        return b.setContentTitle("🛡️ درع الحماية العائلية نشط")
                .setContentText("يراقب مكالمات العائلة ضد محاولات الاحتيال وفخ الـ OTP")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pi)
                .build();
    }

    private void fireEmergencyNotification(KashifDbHelper.FamilyAlertRecord rec) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;

        // Play urgent Guardian siren + offline Arabic voice alert immediately
        ScamAlarmSoundEngine.playScamAlarm(this, ScamAlarmSoundEngine.ROLE_GUARDIAN,
                "إنذار طوارئ من درع العائلة! هاتف " + rec.protectedLabel + " في مكالمة احتيالية محتملة. افتح التطبيق لقطع المكالمة فوراً.");

        Intent hangup = new Intent(this, FamilyGuardianForegroundService.class);
        hangup.setAction(ACTION_REMOTE_HANGUP);
        hangup.putExtra("alert_id", rec.id);
        hangup.putExtra("caller_phone", rec.callerPhone);
        PendingIntent hangupPi = PendingIntent.getService(this, rec.id.hashCode(), hangup, PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_EMERGENCY)
                : new Notification.Builder(this);

        Notification notif = b.setContentTitle("🚨 إنذار نصب (" + rec.riskScore + "%) على هاتف: " + rec.protectedLabel)
                .setContentText("المتصل: " + rec.callerPhone + " — " + rec.reason)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "🛑 قطع المكالمة وحظر النصاب فوراً", hangupPi)
                .setAutoCancel(true)
                .build();
        nm.notify(rec.id.hashCode(), notif);
    }

    @Override
    public void onDestroy() {
        if (exec != null) exec.shutdownNow();
        super.onDestroy();
    }
}
