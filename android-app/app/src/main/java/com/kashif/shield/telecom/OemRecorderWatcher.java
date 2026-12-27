package com.kashif.shield.telecom;

import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * OEM Native Call Recorder Directory Watcher:
 * Automatically locates dual-channel built-in recordings created by Samsung, Xiaomi/MIUI,
 * Oppo/Realme, Huawei, OnePlus, and Tecno/Infinix phones (very common in Egypt & MENA!)
 * so even when Android hardware restricts third-party voice-call capture, Kashif Shield still
 * gets a crystal-clear two-sided recording for the Local AI Summarizer!
 */
public class OemRecorderWatcher {

    private static final String[] KNOWN_RELATIVE_DIRS = {
        "Recordings/Call",                       // Samsung One UI (Egypt/MENA)
        "Call",                                  // Older Samsung
        "MIUI/sound_recorder/call_rec",          // Xiaomi / Redmi / Poco
        "Music/Recordings/Call Recordings",      // Oppo / Realme / ColorOS
        "Recordings/Call Recordings",            // Android 12+ OEMs
        "Sounds/CallRecord",                     // Huawei / Honor
        "Record/PhoneRecord",                    // OnePlus / Vivo
        "PhoneRecord",                           // Tecno / Infinix / Transsion
        "SoundRecorder/Call"
    };

    public static List<File> getAvailableOemRecorderDirs() {
        List<File> found = new ArrayList<>();
        File ext = Environment.getExternalStorageDirectory();
        if (ext == null) return found;
        for (String rel : KNOWN_RELATIVE_DIRS) {
            File dir = new File(ext, rel);
            if (dir.exists() && dir.isDirectory() && dir.canRead()) {
                found.add(dir);
            }
        }
        return found;
    }

    /**
     * Finds the newest OEM built-in call recording saved within the last `maxAgeMs` milliseconds.
     */
    public static File findLatestOemRecording(long maxAgeMs) {
        long cutoff = System.currentTimeMillis() - maxAgeMs;
        File newest = null;
        long newestTime = 0L;

        for (File dir : getAvailableOemRecorderDirs()) {
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile() || f.length() < 4096) continue;
                String name = f.getName().toLowerCase();
                if (name.endsWith(".m4a") || name.endsWith(".amr") || name.endsWith(".mp3")
                        || name.endsWith(".wav") || name.endsWith(".aac") || name.endsWith(".3gp")) {
                    if (f.lastModified() >= cutoff && f.lastModified() > newestTime) {
                        newest = f;
                        newestTime = f.lastModified();
                    }
                }
            }
        }
        return newest;
    }

    public static String describeDetectedOemDirs() {
        List<File> dirs = getAvailableOemRecorderDirs();
        if (dirs.isEmpty()) {
            return "لم يتم رصد مجلد تسجيل مدمج بعد (سيعمل المحرك المباشر بالـ AudioRecord + AGC تلقائياً).";
        }
        StringBuilder sb = new StringBuilder("✅ تم رصد مجلدات التسجيل المدمجة بالموبايل:\n");
        for (File d : dirs) sb.append("• ").append(d.getAbsolutePath()).append("\n");
        return sb.toString().trim();
    }
}
