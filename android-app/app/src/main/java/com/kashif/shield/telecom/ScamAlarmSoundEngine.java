package com.kashif.shield.telecom;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;

import com.kashif.shield.R;
import com.kashif.shield.data.SettingsStore;

import java.util.Locale;

/**
 * Custom Anti-Scam Alarm Ringtone & Offline Arabic Voice Warning Engine for all 3 roles:
 *   1) ROLE_CALLER        (تليفون العميل)       -> R.raw.scam_alert_caller (or custom user URI)
 *   2) ROLE_GUARDIAN      (تليفون الحامي)       -> R.raw.family_guardian_siren (or custom user URI)
 *   3) ROLE_FAMILY_MEMBER (تليفون فرد العائلة)  -> R.raw.family_shield_saved + Arabic offline TTS voice alert!
 */
public class ScamAlarmSoundEngine {

    public static final int ROLE_CALLER = 1;
    public static final int ROLE_GUARDIAN = 2;
    public static final int ROLE_FAMILY_MEMBER = 3;

    private static MediaPlayer activePlayer;
    private static TextToSpeech tts;

    public static Uri getAlarmUriForRole(Context ctx, int role) {
        SettingsStore prefs = new SettingsStore(ctx);
        String customUri = prefs.getCustomAlarmUri(role);
        if (customUri != null && !customUri.trim().isEmpty()) {
            return Uri.parse(customUri);
        }
        int resId;
        switch (role) {
            case ROLE_GUARDIAN:
                resId = R.raw.family_guardian_siren;
                break;
            case ROLE_FAMILY_MEMBER:
                resId = R.raw.family_shield_saved;
                break;
            case ROLE_CALLER:
            default:
                resId = R.raw.scam_alert_caller;
                break;
        }
        return Uri.parse("android.resource://" + ctx.getPackageName() + "/" + resId);
    }

    public static synchronized void playScamAlarm(Context ctx, int role, String optionalArabicVoiceWarning) {
        stopActiveAlarm();
        SettingsStore prefs = new SettingsStore(ctx);
        Uri uri = getAlarmUriForRole(ctx, role);
        boolean overrideSilent = prefs.isAlarmOverrideSilent();

        triggerVibration(ctx, role);

        try {
            MediaPlayer mp = new MediaPlayer();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(overrideSilent ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            mp.setAudioAttributes(attrs);
            mp.setDataSource(ctx, uri);
            mp.setOnCompletionListener(player -> {
                try { player.release(); } catch (Exception ignored) {}
                if (activePlayer == player) activePlayer = null;
                if (optionalArabicVoiceWarning != null && !optionalArabicVoiceWarning.isEmpty()
                        && prefs.isArabicVoiceAlertEnabled()) {
                    speakArabicWarningOffline(ctx, optionalArabicVoiceWarning);
                }
            });
            mp.prepare();
            mp.start();
            activePlayer = mp;
        } catch (Exception e) {
            if (optionalArabicVoiceWarning != null && !optionalArabicVoiceWarning.isEmpty()
                    && prefs.isArabicVoiceAlertEnabled()) {
                speakArabicWarningOffline(ctx, optionalArabicVoiceWarning);
            }
        }
    }

    public static synchronized void stopActiveAlarm() {
        if (activePlayer != null) {
            try { activePlayer.stop(); } catch (Exception ignored) {}
            try { activePlayer.release(); } catch (Exception ignored) {}
            activePlayer = null;
        }
    }

    private static void triggerVibration(Context ctx, int role) {
        try {
            Vibrator vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vib == null || !vib.hasVibrator()) return;
            long[] pattern = (role == ROLE_GUARDIAN)
                    ? new long[]{0, 450, 150, 450, 150, 600}
                    : new long[]{0, 300, 150, 300};
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(pattern, -1));
            } else {
                //noinspection deprecation
                vib.vibrate(pattern, -1);
            }
        } catch (Exception ignored) {}
    }

    public static void speakArabicWarningOffline(Context ctx, String messageAr) {
        try {
            if (tts != null) {
                tts.speak(messageAr, TextToSpeech.QUEUE_FLUSH, null, "kashif_scam_tts");
                return;
            }
            tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    int res = tts.setLanguage(new Locale("ar", "EG"));
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts.setLanguage(new Locale("ar"));
                    }
                    tts.speak(messageAr, TextToSpeech.QUEUE_FLUSH, null, "kashif_scam_tts");
                }
            });
        } catch (Exception ignored) {}
    }
}
