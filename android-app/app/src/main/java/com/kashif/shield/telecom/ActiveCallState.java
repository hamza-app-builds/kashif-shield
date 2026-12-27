package com.kashif.shield.telecom;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

/**
 * Thread-safe active call state shared between CallScreeningService, PhoneStateReceiver,
 * SmsAndOtpReceiver (for Live OTP-in-Call Trap Guard!), and FamilyShieldController.
 */
public class ActiveCallState {
    private static volatile boolean callActive = false;
    private static volatile String activePhone = "";
    private static volatile String activeCallerName = "";
    private static volatile boolean callerInContacts = false;
    private static volatile long callStartMs = 0L;

    public static void onCallStarted(Context ctx, String phone, String callerName) {
        callActive = true;
        activePhone = phone == null ? "" : phone;
        activeCallerName = callerName == null ? "" : callerName;
        callerInContacts = isPhoneInUserContacts(ctx, activePhone);
        callStartMs = System.currentTimeMillis();
    }

    public static void onCallEnded() {
        callActive = false;
        activePhone = "";
        activeCallerName = "";
        callerInContacts = false;
        callStartMs = 0L;
    }

    public static boolean isCallActive() { return callActive; }
    public static String getActivePhone() { return activePhone; }
    public static String getActiveCallerName() { return activeCallerName; }
    public static boolean isCallerInContacts() { return callerInContacts; }
    public static long getCallStartMs() { return callStartMs; }

    public static boolean isPhoneInUserContacts(Context ctx, String phone) {
        if (ctx == null || phone == null || phone.trim().isEmpty()) return false;
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone));
            try (Cursor c = ctx.getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup._ID}, null, null, null)) {
                return c != null && c.moveToFirst();
            }
        } catch (Exception e) {
            return false;
        }
    }
}
