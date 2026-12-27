package com.kashif.shield.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.kashif.shield.ai.CallSummarizerAi;
import com.kashif.shield.ai.LocalDatasetFilterAi;
import com.kashif.shield.ai.SmsFinanceAi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Local SQLite Storage for Kashif Shield:
 *  - Auto-imports the bundled Day-1 offline database (assets/kashif_seed.db)
 *  - Stores callers from external CSV/JSON databases & Cloudflare Delta Sync
 *  - Stores per-contact AI Call Notes Timeline (with Pinned Notes + Auto-Retention cleanup!)
 *  - Stores offline AI categorized SMS & Financial Transactions
 *  - Stores local Blocked Numbers & Family Shield Alerts
 */
public class KashifDbHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "kashif_shield_local.db";
    private static final int DB_VERSION = 2;
    private static volatile KashifDbHelper instance;
    private final Context appContext;

    public static class CallerInfo {
        public String phone;
        public String nameAr;
        public String nameEn;
        public String category;
        public String carrier;
        public String city;
        public String address;
        public String website;
        public String email;
        public boolean verified;
        public int spamScore;
        public String source;
        public int notesCount;
        public String lastNotePreview;
    }

    public static class CallNote {
        public long id;
        public String phone;
        public String callerName;
        public String summaryText;
        public String extractedPhones;
        public String extractedAmounts;
        public String extractedDates;
        public String audioPath;
        public boolean isManual;
        public boolean isPinned;
        public long createdAt;
    }

    public static class SmsRecord {
        public long id;
        public String sender;
        public String body;
        public String category;
        public String otpCode;
        public String txType;
        public double amount;
        public String currency;
        public int scamRisk;
        public long createdAt;
    }

    public static class FamilyAlertRecord {
        public String id;
        public String protectedLabel;
        public String protectedPhone;
        public String callerPhone;
        public int riskScore;
        public String reason;
        public String status;
        public long createdAt;
    }

    public static KashifDbHelper getInstance(Context ctx) {
        if (instance == null) {
            synchronized (KashifDbHelper.class) {
                if (instance == null) {
                    instance = new KashifDbHelper(ctx.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private KashifDbHelper(Context ctx) {
        super(ctx, DB_NAME, null, DB_VERSION);
        this.appContext = ctx;
        ensureSeedImported();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS callers_cache ("
                + "phone TEXT PRIMARY KEY,"
                + "country TEXT DEFAULT 'EG',"
                + "name_ar TEXT DEFAULT '',"
                + "name_en TEXT DEFAULT '',"
                + "category TEXT DEFAULT 'personal',"
                + "carrier TEXT DEFAULT '',"
                + "city TEXT DEFAULT '',"
                + "address TEXT DEFAULT '',"
                + "website TEXT DEFAULT '',"
                + "email TEXT DEFAULT '',"
                + "verified INTEGER DEFAULT 0,"
                + "trust_score REAL DEFAULT 0.7,"
                + "spam_score INTEGER DEFAULT 0,"
                + "source TEXT DEFAULT 'local',"
                + "updated_at INTEGER DEFAULT 0)");

        // Server-owned directory snapshots are staged separately so failed syncs never replace good offline data.
        String directoryTableSql = "CREATE TABLE IF NOT EXISTS cloud_directory_cache ("
                + "phone TEXT PRIMARY KEY,country TEXT DEFAULT 'EG',name_ar TEXT DEFAULT '',"
                + "name_en TEXT DEFAULT '',category TEXT DEFAULT 'personal',carrier TEXT DEFAULT '',"
                + "city TEXT DEFAULT '',address TEXT DEFAULT '',website TEXT DEFAULT '',email TEXT DEFAULT '',"
                + "verified INTEGER DEFAULT 0,trust_score REAL DEFAULT 0.7,spam_score INTEGER DEFAULT 0,"
                + "source TEXT DEFAULT 'cloudflare_delta',updated_at INTEGER DEFAULT 0)";
        db.execSQL(directoryTableSql);
        db.execSQL(directoryTableSql.replace("cloud_directory_cache", "cloud_directory_staging"));
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cloud_directory_name ON cloud_directory_cache(name_ar,name_en)");


        db.execSQL("CREATE TABLE IF NOT EXISTS call_notes ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "phone TEXT NOT NULL,"
                + "caller_name TEXT DEFAULT '',"
                + "summary_text TEXT NOT NULL,"
                + "extracted_phones TEXT DEFAULT '',"
                + "extracted_amounts TEXT DEFAULT '',"
                + "extracted_dates TEXT DEFAULT '',"
                + "audio_path TEXT DEFAULT '',"
                + "is_manual INTEGER DEFAULT 0,"
                + "is_pinned INTEGER DEFAULT 0,"
                + "created_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notes_phone ON call_notes(phone, created_at DESC)");

        db.execSQL("CREATE TABLE IF NOT EXISTS sms_records ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "sender TEXT NOT NULL,"
                + "body TEXT NOT NULL,"
                + "category TEXT NOT NULL,"
                + "otp_code TEXT DEFAULT '',"
                + "tx_type TEXT DEFAULT 'NONE',"
                + "amount REAL DEFAULT 0,"
                + "currency TEXT DEFAULT 'ج.م',"
                + "scam_risk INTEGER DEFAULT 0,"
                + "created_at INTEGER NOT NULL)");

        db.execSQL("CREATE TABLE IF NOT EXISTS blocked_numbers ("
                + "phone TEXT PRIMARY KEY,"
                + "reason TEXT DEFAULT '',"
                + "created_at INTEGER NOT NULL)");

        db.execSQL("CREATE TABLE IF NOT EXISTS family_alerts ("
                + "id TEXT PRIMARY KEY,"
                + "protected_label TEXT DEFAULT '',"
                + "protected_phone TEXT DEFAULT '',"
                + "caller_phone TEXT DEFAULT '',"
                + "risk_score INTEGER DEFAULT 0,"
                + "reason TEXT DEFAULT '',"
                + "status TEXT DEFAULT 'active',"
                + "created_at INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    /**
     * Imports Day-1 pre-bundled Egypt & Arab verified directory from assets/kashif_seed.db on first launch.
     */
    private void ensureSeedImported() {
        SQLiteDatabase db = getWritableDatabase();
        long count = 0;
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM callers_cache", null)) {
            if (c.moveToFirst()) count = c.getLong(0);
        }
        if (count > 0) return;

        File tmpSeed = new File(appContext.getCacheDir(), "kashif_seed_import.db");
        try (InputStream is = appContext.getAssets().open("kashif_seed.db");
             FileOutputStream fos = new FileOutputStream(tmpSeed)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = is.read(buf)) > 0) fos.write(buf, 0, len);
        } catch (Exception e) {
            return;
        }

        SQLiteDatabase seedDb = null;
        try {
            seedDb = SQLiteDatabase.openDatabase(tmpSeed.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            db.beginTransaction();
            try (Cursor sc = seedDb.rawQuery("SELECT phone,country,name_ar,name_en,category,carrier,city,address,website,email,verified,trust_score,spam_score,source,updated_at FROM seed_callers", null)) {
                while (sc.moveToNext()) {
                    ContentValues cv = new ContentValues();
                    cv.put("phone", sc.getString(0));
                    cv.put("country", sc.getString(1));
                    cv.put("name_ar", sc.getString(2));
                    cv.put("name_en", sc.getString(3));
                    cv.put("category", sc.getString(4));
                    cv.put("carrier", sc.getString(5));
                    cv.put("city", sc.getString(6));
                    cv.put("address", sc.getString(7));
                    cv.put("website", sc.getString(8));
                    cv.put("email", sc.getString(9));
                    cv.put("verified", sc.getInt(10));
                    cv.put("trust_score", sc.getDouble(11));
                    cv.put("spam_score", sc.getInt(12));
                    cv.put("source", sc.getString(13));
                    cv.put("updated_at", sc.getLong(14));
                    db.insertWithOnConflict("callers_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            db.setTransactionSuccessful();
        } catch (Exception ignored) {
        } finally {
            if (db.inTransaction()) db.endTransaction();
            if (seedDb != null) seedDb.close();
            //noinspection ResultOfMethodCallIgnored
            tmpSeed.delete();
        }
    }

    public int upsertFilteredRecords(List<LocalDatasetFilterAi.CleanCallerRecord> records) {
        SQLiteDatabase db = getWritableDatabase();
        int saved = 0;
        db.beginTransaction();
        try {
            for (LocalDatasetFilterAi.CleanCallerRecord r : records) {
                ContentValues cv = new ContentValues();
                cv.put("phone", r.phone);
                cv.put("country", r.country);
                cv.put("name_ar", r.nameAr);
                cv.put("name_en", r.nameEn);
                cv.put("category", r.category);
                cv.put("carrier", r.carrier);
                cv.put("city", r.city);
                cv.put("address", r.address);
                cv.put("website", r.website);
                cv.put("email", r.email);
                cv.put("verified", r.verified ? 1 : 0);
                cv.put("trust_score", r.trustScore);
                cv.put("spam_score", r.spamScore);
                cv.put("source", r.source);
                cv.put("updated_at", r.updatedAt);
                db.insertWithOnConflict("callers_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                saved++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return saved;
    }

    /** Clears only the staging table; the last complete offline directory remains usable. */
    public void beginCloudDirectorySync() {
        getWritableDatabase().delete("cloud_directory_staging", null, null);
    }

    /** Writes one downloaded page into a private staging table. */
    public int upsertCloudDirectoryStagingPage(List<LocalDatasetFilterAi.CleanCallerRecord> records) {
        SQLiteDatabase db = getWritableDatabase();
        int saved = 0;
        db.beginTransaction();
        try {
            for (LocalDatasetFilterAi.CleanCallerRecord r : records) {
                ContentValues cv = new ContentValues();
                cv.put("phone", r.phone);
                cv.put("country", r.country);
                cv.put("name_ar", r.nameAr);
                cv.put("name_en", r.nameEn);
                cv.put("category", r.category);
                cv.put("carrier", r.carrier);
                cv.put("city", r.city);
                cv.put("address", r.address);
                cv.put("website", r.website);
                cv.put("email", r.email);
                cv.put("verified", r.verified ? 1 : 0);
                cv.put("trust_score", r.trustScore);
                cv.put("spam_score", r.spamScore);
                cv.put("source", "cloudflare_delta");
                cv.put("updated_at", r.updatedAt);
                db.insertWithOnConflict("cloud_directory_staging", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                saved++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return saved;
    }

    /** Atomically swaps the completed server snapshot into the live offline directory. */
    public void commitCloudDirectorySnapshot() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("cloud_directory_cache", null, null);
            db.execSQL("INSERT INTO cloud_directory_cache SELECT * FROM cloud_directory_staging");
            db.delete("cloud_directory_staging", null, null);
            // Remove remote records cached by app versions before the staging/live split was introduced.
            db.delete("callers_cache", "source LIKE ?", new String[]{"cloudflare_delta%"});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public int getTotalCachedCallersCount() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM (SELECT phone FROM callers_cache UNION SELECT phone FROM cloud_directory_cache)", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private boolean fillCallerInfoFromTable(SQLiteDatabase db, String table, String norm, CallerInfo info) {
        try (Cursor c = db.rawQuery(
                "SELECT name_ar,name_en,category,carrier,city,address,website,email,verified,spam_score,source FROM "
                        + table + " WHERE phone = ?",
                new String[]{norm})) {
            if (!c.moveToFirst()) return false;
            info.nameAr = c.getString(0);
            info.nameEn = c.getString(1);
            info.category = c.getString(2);
            if (c.getString(3) != null && !c.getString(3).isEmpty()) info.carrier = c.getString(3);
            if (c.getString(4) != null && !c.getString(4).isEmpty()) info.city = c.getString(4);
            info.address = c.getString(5);
            info.website = c.getString(6);
            info.email = c.getString(7);
            info.verified = c.getInt(8) == 1;
            info.spamScore = c.getInt(9);
            info.source = c.getString(10);
            return true;
        }
    }

    public CallerInfo lookupOffline(String rawPhone) {
        String norm = LocalDatasetFilterAi.normalizePhone(rawPhone, "EG");
        if (norm == null) norm = rawPhone;
        CallerInfo info = new CallerInfo();
        info.phone = norm;
        info.carrier = LocalDatasetFilterAi.inferCarrier(norm);
        info.city = LocalDatasetFilterAi.inferCity(norm, "");
        info.category = "personal";

        SQLiteDatabase db = getReadableDatabase();
        // The last fully published server directory takes precedence over the bundled/local cache.
        if (!fillCallerInfoFromTable(db, "cloud_directory_cache", norm, info)) {
            fillCallerInfoFromTable(db, "callers_cache", norm, info);
        }

        // Attach notes count + latest AI summary preview for the incoming call overlay!
        try (Cursor nc = db.rawQuery(
                "SELECT summary_text FROM call_notes WHERE phone = ? ORDER BY created_at DESC",
                new String[]{norm})) {
            info.notesCount = nc.getCount();
            if (nc.moveToFirst()) {
                info.lastNotePreview = nc.getString(0);
            }
        }
        return info;
    }

    public List<CallerInfo> searchCallers(String query, int limit) {
        List<CallerInfo> out = new ArrayList<>();
        String like = "%" + (query == null ? "" : query.trim()) + "%";
        String sql = "SELECT phone,name_ar,name_en,category,carrier,city,verified,spam_score,source FROM cloud_directory_cache "
                + "WHERE phone LIKE ? OR name_ar LIKE ? OR name_en LIKE ? "
                + "UNION ALL "
                + "SELECT phone,name_ar,name_en,category,carrier,city,verified,spam_score,source FROM callers_cache "
                + "WHERE (phone LIKE ? OR name_ar LIKE ? OR name_en LIKE ?) "
                + "AND phone NOT IN (SELECT phone FROM cloud_directory_cache) "
                + "ORDER BY verified DESC, spam_score DESC LIMIT " + Math.max(1, Math.min(limit, 500));
        try (Cursor c = getReadableDatabase().rawQuery(
                sql, new String[]{like, like, like, like, like, like})) {
            while (c.moveToNext()) {
                CallerInfo ci = new CallerInfo();
                ci.phone = c.getString(0);
                ci.nameAr = c.getString(1);
                ci.nameEn = c.getString(2);
                ci.category = c.getString(3);
                ci.carrier = c.getString(4);
                ci.city = c.getString(5);
                ci.verified = c.getInt(6) == 1;
                ci.spamScore = c.getInt(7);
                ci.source = c.getString(8);
                try (Cursor nc = getReadableDatabase().rawQuery(
                        "SELECT summary_text FROM call_notes WHERE phone = ? ORDER BY created_at DESC LIMIT 1",
                        new String[]{ci.phone})) {
                    ci.notesCount = nc.getCount();
                    if (nc.moveToFirst()) ci.lastNotePreview = nc.getString(0);
                }
                out.add(ci);
            }
        }
        return out;
    }

    public long saveCallNote(String rawPhone, String callerName, CallSummarizerAi.CallSummaryResult summary, String audioPath, boolean isManual) {
        String norm = LocalDatasetFilterAi.normalizePhone(rawPhone, "EG");
        if (norm == null) norm = rawPhone;
        ContentValues cv = new ContentValues();
        cv.put("phone", norm);
        cv.put("caller_name", callerName == null ? "" : callerName);
        cv.put("summary_text", summary.summaryText);
        cv.put("extracted_phones", String.join(",", summary.extractedPhones));
        cv.put("extracted_amounts", String.join(",", summary.extractedAmounts));
        cv.put("extracted_dates", String.join(",", summary.extractedDates));
        cv.put("audio_path", audioPath == null ? "" : audioPath);
        cv.put("is_manual", isManual ? 1 : 0);
        cv.put("is_pinned", 0);
        cv.put("created_at", System.currentTimeMillis());
        return getWritableDatabase().insert("call_notes", null, cv);
    }

    public List<CallNote> getNotesForPhone(String rawPhone) {
        String norm = LocalDatasetFilterAi.normalizePhone(rawPhone, "EG");
        if (norm == null) norm = rawPhone;
        List<CallNote> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,phone,caller_name,summary_text,extracted_phones,extracted_amounts,extracted_dates,audio_path,is_manual,is_pinned,created_at "
                        + "FROM call_notes WHERE phone = ? ORDER BY is_pinned DESC, created_at DESC",
                new String[]{norm})) {
            while (c.moveToNext()) list.add(readNote(c));
        }
        return list;
    }

    public List<CallNote> askMyCallsSearch(String naturalQuery) {
        List<CallNote> matches = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,phone,caller_name,summary_text,extracted_phones,extracted_amounts,extracted_dates,audio_path,is_manual,is_pinned,created_at "
                        + "FROM call_notes ORDER BY created_at DESC LIMIT 200", null)) {
            while (c.moveToNext()) {
                CallNote n = readNote(c);
                String blob = n.callerName + " " + n.phone + " " + n.summaryText + " " + n.extractedPhones + " " + n.extractedAmounts;
                if (naturalQuery == null || naturalQuery.trim().isEmpty()
                        || CallSummarizerAi.computeSearchRelevance(naturalQuery, blob) >= 35) {
                    matches.add(n);
                }
            }
        }
        return matches;
    }

    public void togglePinNote(long noteId, boolean pinned) {
        ContentValues cv = new ContentValues();
        cv.put("is_pinned", pinned ? 1 : 0);
        getWritableDatabase().update("call_notes", cv, "id = ?", new String[]{String.valueOf(noteId)});
    }

    /**
     * Enforces user-configured Auto-Retention Policy (e.g. 7d / 30d / 90d / 365d) while NEVER deleting Pinned notes!
     */
    public int purgeExpiredNotes(int retentionDays) {
        if (retentionDays <= 0) return 0; // Keep forever
        long cutoff = System.currentTimeMillis() - (retentionDays * 86400_000L);
        return getWritableDatabase().delete("call_notes", "is_pinned = 0 AND created_at < ?", new String[]{String.valueOf(cutoff)});
    }

    private CallNote readNote(Cursor c) {
        CallNote n = new CallNote();
        n.id = c.getLong(0);
        n.phone = c.getString(1);
        n.callerName = c.getString(2);
        n.summaryText = c.getString(3);
        n.extractedPhones = c.getString(4);
        n.extractedAmounts = c.getString(5);
        n.extractedDates = c.getString(6);
        n.audioPath = c.getString(7);
        n.isManual = c.getInt(8) == 1;
        n.isPinned = c.getInt(9) == 1;
        n.createdAt = c.getLong(10);
        return n;
    }

    public void saveSmsRecord(String sender, String body, SmsFinanceAi.ParsedSms parsed) {
        ContentValues cv = new ContentValues();
        cv.put("sender", sender == null ? "" : sender);
        cv.put("body", body == null ? "" : body);
        cv.put("category", parsed.category);
        cv.put("otp_code", parsed.otpCode == null ? "" : parsed.otpCode);
        cv.put("tx_type", parsed.txType);
        cv.put("amount", parsed.amount);
        cv.put("currency", parsed.currency);
        cv.put("scam_risk", parsed.scamRisk);
        cv.put("created_at", System.currentTimeMillis());
        getWritableDatabase().insert("sms_records", null, cv);
    }

    public List<SmsRecord> getRecentSms(int limit) {
        List<SmsRecord> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,sender,body,category,otp_code,tx_type,amount,currency,scam_risk,created_at FROM sms_records ORDER BY created_at DESC LIMIT " + limit,
                null)) {
            while (c.moveToNext()) {
                SmsRecord s = new SmsRecord();
                s.id = c.getLong(0);
                s.sender = c.getString(1);
                s.body = c.getString(2);
                s.category = c.getString(3);
                s.otpCode = c.getString(4);
                s.txType = c.getString(5);
                s.amount = c.getDouble(6);
                s.currency = c.getString(7);
                s.scamRisk = c.getInt(8);
                s.createdAt = c.getLong(9);
                out.add(s);
            }
        }
        return out;
    }

    public void blockNumber(String rawPhone, String reason) {
        String norm = LocalDatasetFilterAi.normalizePhone(rawPhone, "EG");
        if (norm == null) norm = rawPhone;
        ContentValues cv = new ContentValues();
        cv.put("phone", norm);
        cv.put("reason", reason == null ? "" : reason);
        cv.put("created_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("blocked_numbers", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public boolean isBlocked(String rawPhone) {
        String norm = LocalDatasetFilterAi.normalizePhone(rawPhone, "EG");
        if (norm == null) norm = rawPhone;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM blocked_numbers WHERE phone = ?", new String[]{norm})) {
            return c.moveToFirst();
        }
    }

    public void saveFamilyAlert(FamilyAlertRecord a) {
        ContentValues cv = new ContentValues();
        cv.put("id", a.id);
        cv.put("protected_label", a.protectedLabel);
        cv.put("protected_phone", a.protectedPhone);
        cv.put("caller_phone", a.callerPhone);
        cv.put("risk_score", a.riskScore);
        cv.put("reason", a.reason);
        cv.put("status", a.status);
        cv.put("created_at", a.createdAt);
        getWritableDatabase().insertWithOnConflict("family_alerts", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public List<FamilyAlertRecord> getFamilyAlerts() {
        List<FamilyAlertRecord> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,protected_label,protected_phone,caller_phone,risk_score,reason,status,created_at FROM family_alerts ORDER BY created_at DESC LIMIT 30",
                null)) {
            while (c.moveToNext()) {
                FamilyAlertRecord a = new FamilyAlertRecord();
                a.id = c.getString(0);
                a.protectedLabel = c.getString(1);
                a.protectedPhone = c.getString(2);
                a.callerPhone = c.getString(3);
                a.riskScore = c.getInt(4);
                a.reason = c.getString(5);
                a.status = c.getString(6);
                a.createdAt = c.getLong(7);
                list.add(a);
            }
        }
        return list;
    }
}
