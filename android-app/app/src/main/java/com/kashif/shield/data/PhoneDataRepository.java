package com.kashif.shield.data;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CallLog;

import com.kashif.shield.ai.LocalDatasetFilterAi;
import com.kashif.shield.ai.SmsFinanceAi;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the user's real Android Call Log (CallLog.Calls) and historical SMS inbox
 * (content://sms/inbox) completely offline to enrich real calls with Kashif Shield IDs + 📝 AI Notes
 * and backfill the Offline Personal Finance Dashboard in one tap!
 */
public class PhoneDataRepository {

    public static class RealCallEntry {
        public String phone;
        public String displayName;
        public int callType; // INCOMING, OUTGOING, MISSED
        public long timestamp;
        public long durationSec;
        public String carrier;
        public String city;
        public int spamScore;
        public boolean verified;
        public int notesCount;
        public String lastNotePreview;
    }

    public static List<RealCallEntry> readRealCallLogEnriched(Context ctx, int limit) {
        List<RealCallEntry> list = new ArrayList<>();
        KashifDbHelper db = KashifDbHelper.getInstance(ctx);
        try {
            String[] proj = {
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            };
            try (Cursor c = ctx.getContentResolver().query(
                    CallLog.Calls.CONTENT_URI,
                    proj,
                    null,
                    null,
                    CallLog.Calls.DATE + " DESC")) {
                int count = 0;
                while (c != null && c.moveToNext() && count < limit) {
                    String rawNum = c.getString(0);
                    if (rawNum == null || rawNum.trim().isEmpty()) continue;
                    String cachedName = c.getString(1);
                    int type = c.getInt(2);
                    long date = c.getLong(3);
                    long dur = c.getLong(4);

                    KashifDbHelper.CallerInfo info = db.lookupOffline(rawNum);
                    RealCallEntry entry = new RealCallEntry();
                    entry.phone = info.phone != null ? info.phone : rawNum;
                    if (cachedName != null && !cachedName.trim().isEmpty()) {
                        entry.displayName = cachedName;
                    } else if (info.nameAr != null && !info.nameAr.isEmpty()) {
                        entry.displayName = info.nameAr;
                    } else {
                        entry.displayName = entry.phone;
                    }
                    entry.callType = type;
                    entry.timestamp = date;
                    entry.durationSec = dur;
                    entry.carrier = info.carrier;
                    entry.city = info.city;
                    entry.spamScore = info.spamScore;
                    entry.verified = info.verified;
                    entry.notesCount = info.notesCount;
                    entry.lastNotePreview = info.lastNotePreview;
                    list.add(entry);
                    count++;
                }
            }
        } catch (SecurityException ignored) {
            // READ_CALL_LOG permission not granted yet — UI falls back cleanly to directory!
        } catch (Exception ignored) {}
        return list;
    }

    /**
     * Scans the user's real SMS inbox (last `daysBack` days) 100% offline to populate
     * the Financial Expense/Income Dashboard (Vodafone Cash, InstaPay, Banks) & Scam SMS shield!
     */
    public static int scanHistoricalSmsInbox(Context ctx, int daysBack, int maxMessages) {
        KashifDbHelper db = KashifDbHelper.getInstance(ctx);
        long cutoff = System.currentTimeMillis() - (daysBack * 86400_000L);
        int imported = 0;
        try {
            Uri uri = Uri.parse("content://sms/inbox");
            try (Cursor c = ctx.getContentResolver().query(
                    uri,
                    new String[]{"address", "body", "date"},
                    "date >= ?",
                    new String[]{String.valueOf(cutoff)},
                    "date DESC")) {
                while (c != null && c.moveToNext() && imported < maxMessages) {
                    String sender = c.getString(0);
                    String body = c.getString(1);
                    if (body == null || body.trim().isEmpty()) continue;
                    SmsFinanceAi.ParsedSms parsed = SmsFinanceAi.analyzeSms(sender, body);
                    if ("FINANCE".equals(parsed.category) || "SCAM".equals(parsed.category) || "OTP".equals(parsed.category)) {
                        db.saveSmsRecord(sender, body, parsed);
                        imported++;
                    }
                }
            }
        } catch (SecurityException ignored) {
            return -1; // READ_SMS permission required
        } catch (Exception ignored) {}
        return imported;
    }

    public static String callTypeBadge(int callType) {
        switch (callType) {
            case CallLog.Calls.INCOMING_TYPE: return "↙️ واردة";
            case CallLog.Calls.OUTGOING_TYPE: return "↗️ صادرة";
            case CallLog.Calls.MISSED_TYPE:   return "❌ فائتة";
            case CallLog.Calls.REJECTED_TYPE: return "🚫 مرفوضة";
            default:                          return "📞 مكالمة";
        }
    }
}
