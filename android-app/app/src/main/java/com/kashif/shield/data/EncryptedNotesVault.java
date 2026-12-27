package com.kashif.shield.data;

import android.content.Context;
import android.util.Base64;

import com.kashif.shield.ai.CallSummarizerAi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * v2.5 AES-256-GCM Encrypted Notes Vault & Portable Backup Engine.
 * Uses PBKDF2WithHmacSHA256 (65,536 iterations) + AES-256-GCM authenticated encryption
 * to export & restore all AI Call Notes into a `.kashifvault` file ready for Google Drive
 * or offline device migration without exposing plaintext notes anywhere!
 */
public class EncryptedNotesVault {

    private static final int ITERATIONS = 65536;
    private static final int KEY_LEN_BITS = 256;
    private static final int GCM_TAG_BITS = 128;

    private static SecretKeySpec deriveKey(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_LEN_BITS);
        SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return new SecretKeySpec(skf.generateSecret(spec).getEncoded(), "AES");
    }

    public static String encryptJson(String plainJson, String password) throws Exception {
        SecureRandom rng = new SecureRandom();
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        rng.nextBytes(salt);
        rng.nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ct = cipher.doFinal(plainJson.getBytes(StandardCharsets.UTF_8));

        JSONObject env = new JSONObject();
        env.put("format", "kashif_vault_v1");
        env.put("alg", "AES-256-GCM-PBKDF2");
        env.put("salt", Base64.encodeToString(salt, Base64.NO_WRAP));
        env.put("iv", Base64.encodeToString(iv, Base64.NO_WRAP));
        env.put("ciphertext", Base64.encodeToString(ct, Base64.NO_WRAP));
        return env.toString(2);
    }

    public static String decryptJson(String vaultContent, String password) throws Exception {
        JSONObject env = new JSONObject(vaultContent);
        byte[] salt = Base64.decode(env.getString("salt"), Base64.NO_WRAP);
        byte[] iv = Base64.decode(env.getString("iv"), Base64.NO_WRAP);
        byte[] ct = Base64.decode(env.getString("ciphertext"), Base64.NO_WRAP);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }

    public static File exportEncryptedBackup(Context ctx, String password) throws Exception {
        KashifDbHelper db = KashifDbHelper.getInstance(ctx);
        List<KashifDbHelper.CallNote> notes = db.askMyCallsSearch("");
        JSONArray arr = new JSONArray();
        for (KashifDbHelper.CallNote n : notes) {
            JSONObject o = new JSONObject();
            o.put("phone", n.phone);
            o.put("caller_name", n.callerName);
            o.put("summary_text", n.summaryText);
            o.put("extracted_phones", n.extractedPhones);
            o.put("extracted_amounts", n.extractedAmounts);
            o.put("extracted_dates", n.extractedDates);
            o.put("is_manual", n.isManual);
            o.put("is_pinned", n.isPinned);
            o.put("created_at", n.createdAt);
            arr.put(o);
        }
        JSONObject payload = new JSONObject();
        payload.put("exported_at", System.currentTimeMillis());
        payload.put("count", notes.size());
        payload.put("notes", arr);
        payload.put("settings", new SettingsStore(ctx).exportSettingsJson());

        String encrypted = encryptJson(payload.toString(), password);
        File dir = new File(ctx.getFilesDir(), "vault_backups");
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        File out = new File(dir, "kashif_notes_backup.kashifvault");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(encrypted.getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    public static int restoreEncryptedBackup(Context ctx, File vaultFile, String password) throws Exception {
        byte[] bytes = new byte[(int) vaultFile.length()];
        try (FileInputStream fis = new FileInputStream(vaultFile)) {
            int r = fis.read(bytes);
            if (r <= 0) return 0;
        }
        String plain = decryptJson(new String(bytes, StandardCharsets.UTF_8), password);
        JSONObject payload = new JSONObject(plain);
        if (payload.has("settings")) {
            new SettingsStore(ctx).importSettingsJson(payload.optJSONObject("settings"));
        }
        JSONArray arr = payload.optJSONArray("notes");
        if (arr == null) return 0;

        KashifDbHelper db = KashifDbHelper.getInstance(ctx);
        int restored = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            CallSummarizerAi.CallSummaryResult sum = new CallSummarizerAi.CallSummaryResult();
            sum.summaryText = o.optString("summary_text", "");
            db.saveCallNote(o.optString("phone"), o.optString("caller_name"), sum, "", o.optBoolean("is_manual", true));
            restored++;
        }
        return restored;
    }
}
