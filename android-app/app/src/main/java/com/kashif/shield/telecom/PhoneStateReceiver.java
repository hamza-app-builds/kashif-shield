package com.kashif.shield.telecom;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.TelephonyManager;

import com.kashif.shield.data.KashifDbHelper;

/**
 * Tracks call lifecycle (RINGING -> OFFHOOK -> IDLE) to drive SmartCallRecorder,
 * ActiveCallState (for OTP-in-Call Trap Guard), and FamilyShield remote command polling.
 */
public class PhoneStateReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(intent.getAction())) {
            return;
        }
        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        String incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);

        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
            if (incomingNumber != null && !incomingNumber.isEmpty()) {
                KashifDbHelper.CallerInfo info = KashifDbHelper.getInstance(context).lookupOffline(incomingNumber);
                ActiveCallState.onCallStarted(context, info.phone, info.nameAr);
            }
        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
            String phone = ActiveCallState.getActivePhone();
            if ((phone == null || phone.isEmpty()) && incomingNumber != null) {
                KashifDbHelper.CallerInfo info = KashifDbHelper.getInstance(context).lookupOffline(incomingNumber);
                ActiveCallState.onCallStarted(context, info.phone, info.nameAr);
                phone = info.phone;
            }
            SmartCallRecorder.startIfEnabled(context, phone, ActiveCallState.getActiveCallerName());
            FamilyShieldController.startCommandPollingDuringCall(context);
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
            FamilyShieldController.stopCommandPolling();
            SmartCallRecorder.stopAndSummarize(context, null);
            ActiveCallState.onCallEnded();
        }
    }
}
