package com.kashif.shield.telecom;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.telephony.SmsMessage;
import android.widget.Toast;

import com.kashif.shield.ai.ScamDetectorAi;
import com.kashif.shield.ai.SmsFinanceAi;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;

/**
 * Offline AI SMS & OTP Receiver:
 *  1) Categorizes SMS & tracks Vodafone Cash / InstaPay / Bank expenses 100% locally.
 *  2) Auto-copies safe OTP codes for one-tap paste.
 *  3) LIVE OTP-in-Call Trap Guard: if an OTP arrives while an unknown call is active ->
 *     fires 96% CRITICAL SCAM ALERT, notifies Family Shield guardians, and auto-hangs up
 *     if Senior Auto-Protect is enabled!
 */
public class SmsAndOtpReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !"android.provider.Telephony.SMS_RECEIVED".equals(intent.getAction())) {
            return;
        }
        Bundle bundle = intent.getExtras();
        if (bundle == null) return;

        Object[] pdus = (Object[]) bundle.get("pdus");
        if (pdus == null || pdus.length == 0) return;
        String format = bundle.getString("format");

        StringBuilder fullBody = new StringBuilder();
        String sender = "";
        for (Object pdu : pdus) {
            SmsMessage msg = SmsMessage.createFromPdu((byte[]) pdu, format);
            if (msg != null) {
                if (sender.isEmpty() && msg.getOriginatingAddress() != null) {
                    sender = msg.getOriginatingAddress();
                }
                if (msg.getMessageBody() != null) fullBody.append(msg.getMessageBody());
            }
        }

        String body = fullBody.toString();
        if (body.isEmpty()) return;

        processIncomingSms(context, sender, body);
    }

    public static void processIncomingSms(Context context, String sender, String body) {
        KashifDbHelper db = KashifDbHelper.getInstance(context);
        SettingsStore prefs = new SettingsStore(context);

        // 1) Offline SMS Finance & Category classification
        SmsFinanceAi.ParsedSms parsed = SmsFinanceAi.analyzeSms(sender, body);
        db.saveSmsRecord(sender, body, parsed);

        // 2) Layer 2: LIVE OTP-in-Call Trap Guard!
        boolean callActive = ActiveCallState.isCallActive();
        boolean callerKnown = ActiveCallState.isCallerInContacts();
        String activePhone = ActiveCallState.getActivePhone();

        ScamDetectorAi.ScamAssessment scam = ScamDetectorAi.evaluateOtpDuringCall(
                sender, body, callActive, callerKnown, activePhone);

        if (scam.isCritical) {
            String reason = String.join(" — ", scam.reasons);
            // Notify paired Family Shield guardians immediately!
            FamilyShieldController.dispatchScamAlertToFamily(
                    context,
                    callActive ? activePhone : sender,
                    scam.riskScore,
                    reason);

            if (callActive && !callerKnown && prefs.isSeniorAutoProtect()) {
                // Senior Auto-Protect: automatically hang up the scam call to protect elderly family members!
                FamilyShieldController.executeRemoteCommand(
                        context, "HANGUP_AND_BLOCK", activePhone, "الدرع التلقائي الذكي (فخ OTP)");
            } else {
                Intent overlay = new Intent(context, CallerOverlayService.class);
                overlay.putExtra("mode", "SCAM_ALERT");
                overlay.putExtra("phone", callActive ? activePhone : sender);
                overlay.putExtra("name", scam.headlineAr);
                overlay.putExtra("spam_score", scam.riskScore);
                overlay.putExtra("alert_reason", reason);
                try { context.startService(overlay); } catch (Exception ignored) {}
            }
            return;
        }

        // 3) Safe OTP Auto-Copy (only when NOT in a suspicious unknown call!)
        if (parsed.otpCode != null && !parsed.otpCode.isEmpty()) {
            try {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("KashifOTP", parsed.otpCode));
                    Toast.makeText(context, "📋 تم نسخ كود التحقق تلقائياً: " + parsed.otpCode, Toast.LENGTH_LONG).show();
                }
            } catch (Exception ignored) {}
        }
    }
}
