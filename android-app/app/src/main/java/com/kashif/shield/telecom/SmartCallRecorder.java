package com.kashif.shield.telecom;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;

import com.kashif.shield.ai.CallSummarizerAi;
import com.kashif.shield.ai.OnDeviceAiModelManager;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Kashif Shield v2.0.0 Anti-Silence Dual-Side AI Call Recorder:
 *  - Captures raw 16kHz PCM via AudioRecord (Whisper/Sherpa-ONNX native format)
 *  - Disables AcousticEchoCanceler (AEC) so Android stops erasing the remote caller's voice!
 *  - Monitors live RMS dBFS energy every 200ms -> if audio is silent for 2.5s, AUTOMATICALLY
 *    hot-switches AudioSource (VOICE_RECOGNITION -> VOICE_COMMUNICATION -> UNPROCESSED -> MIC)
 *    and saves the best-working source for this exact phone model!
 *  - Applies real-time +18 dB Adaptive Remote-Voice AGC via AudioSignalDspEngine
 *  - Falls back to OemRecorderWatcher (Samsung/Xiaomi/Oppo built-in dual-channel recorder)
 *    whenever OEM system recordings exist!
 *  - Runs On-Device AI Summarization + honors Zero-Audio Mode (summarize then immediately delete WAV).
 */
public class SmartCallRecorder {

    private static final int[] SOURCE_CANDIDATES = {
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ? MediaRecorder.AudioSource.UNPROCESSED : MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.MIC
    };

    private static final String[] SOURCE_NAMES = {
        "VOICE_RECOGNITION",
        "VOICE_COMMUNICATION",
        "UNPROCESSED",
        "MIC"
    };

    private static final AtomicBoolean recording = new AtomicBoolean(false);
    private static Thread captureThread;
    private static File currentWavFile;
    private static String currentPhone = "";
    private static String currentName = "";
    private static AudioSignalDspEngine.AudioQualityReport lastReport = new AudioSignalDspEngine.AudioQualityReport();

    public static AudioSignalDspEngine.AudioQualityReport getLastQualityReport() {
        return lastReport;
    }

    public static synchronized void startIfEnabled(Context ctx, String phone, String callerName) {
        SettingsStore prefs = new SettingsStore(ctx);
        String mode = prefs.getRecordingMode();
        if (SettingsStore.REC_OFF.equals(mode) || SettingsStore.REC_OEM_SYNC.equals(mode) || recording.get()) {
            return;
        }

        File dir = new File(ctx.getFilesDir(), "call_records");
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();

        String safePhone = (phone == null ? "unknown" : phone).replaceAll("[^\\d+]", "");
        currentWavFile = new File(dir, "call_" + safePhone + "_" + System.currentTimeMillis() + ".wav");
        currentPhone = phone == null ? "" : phone;
        currentName = callerName == null ? "" : callerName;
        lastReport = new AudioSignalDspEngine.AudioQualityReport();
        recording.set(true);

        final int preferredStartIdx = prefs.getBestAudioSourceIndex();
        captureThread = new Thread(() -> runPcmCaptureLoop(ctx.getApplicationContext(), currentWavFile, preferredStartIdx), "KashifAudioCapture");
        captureThread.start();
    }

    @SuppressWarnings("MissingPermission")
    private static void runPcmCaptureLoop(Context ctx, File wavFile, int startIdx) {
        int minBuf = AudioRecord.getMinBufferSize(
                AudioSignalDspEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int frameSamples = AudioSignalDspEngine.SAMPLE_RATE / 5; // 200ms = 3200 samples
        int bufBytes = Math.max(minBuf * 2, frameSamples * 4);

        AudioSignalDspEngine dsp = new AudioSignalDspEngine();
        short[] pcm = new short[frameSamples];
        byte[] outBytes = new byte[frameSamples * 2];

        int candidateOffset = 0;
        long totalPcmBytes = 0L;
        long startMs = System.currentTimeMillis();

        try (RandomAccessFile raf = new RandomAccessFile(wavFile, "rw")) {
            AudioSignalDspEngine.writeWavHeader(raf, 0);

            while (recording.get() && candidateOffset < SOURCE_CANDIDATES.length) {
                int idx = (startIdx + candidateOffset) % SOURCE_CANDIDATES.length;
                int source = SOURCE_CANDIDATES[idx];
                String sourceName = SOURCE_NAMES[idx];

                AudioRecord ar = null;
                try {
                    ar = new AudioRecord(source, AudioSignalDspEngine.SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
                    if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                        ar.release();
                        candidateOffset++;
                        continue;
                    }

                    // CRITICAL FIX: Disable Acoustic Echo Canceler so remote caller isn't erased!
                    lastReport.aecDisabled = AudioSignalDspEngine.disableEchoCancelerAndConfigureFx(ar.getAudioSessionId());
                    lastReport.captureMethod = sourceName + (lastReport.aecDisabled ? "+NoAEC+AGC" : "+AGC");
                    ar.startRecording();

                    int consecutiveSilentFrames = 0;
                    boolean verifiedLiveAudio = false;
                    boolean needHotSwitch = false;

                    while (recording.get()) {
                        int read = ar.read(pcm, 0, frameSamples);
                        if (read <= 0) break;

                        double rawDb = dsp.processFrameInPlace(pcm, read, lastReport);

                        // Auto-detect dead/silent AudioSource within 2.5 seconds (12 frames * 200ms)
                        if (rawDb < AudioSignalDspEngine.SILENCE_THRESHOLD_DBFS) {
                            consecutiveSilentFrames++;
                            if (!verifiedLiveAudio && consecutiveSilentFrames >= 12 && candidateOffset + 1 < SOURCE_CANDIDATES.length) {
                                needHotSwitch = true;
                                lastReport.sourceHotSwitches++;
                                break;
                            }
                        } else {
                            consecutiveSilentFrames = 0;
                            if (!verifiedLiveAudio) {
                                verifiedLiveAudio = true;
                                // Persist winning AudioSource for this exact phone model!
                                new SettingsStore(ctx).setBestAudioSourceIndex(idx);
                            }
                        }

                        // Write Little-Endian PCM bytes
                        for (int i = 0; i < read; i++) {
                            outBytes[i * 2] = (byte) (pcm[i] & 0xff);
                            outBytes[i * 2 + 1] = (byte) ((pcm[i] >> 8) & 0xff);
                        }
                        raf.write(outBytes, 0, read * 2);
                        totalPcmBytes += read * 2L;
                    }

                    try { ar.stop(); } catch (Exception ignored) {}
                    ar.release();

                    if (needHotSwitch) {
                        candidateOffset++;
                    } else {
                        break; // Normal stop
                    }
                } catch (Exception e) {
                    if (ar != null) {
                        try { ar.release(); } catch (Exception ignored) {}
                    }
                    candidateOffset++;
                }
            }
        } catch (Exception ignored) {}

        lastReport.durationSeconds = (int) Math.max(1, (System.currentTimeMillis() - startMs) / 1000L);
        lastReport.likelySilent = (lastReport.localSpeechFrames + lastReport.remoteBandSpeechFrames) < 3;
        lastReport.likelyDualSide = lastReport.remoteBandSpeechFrames >= 3 && lastReport.localSpeechFrames >= 1;
        AudioSignalDspEngine.finalizeWavFile(wavFile, totalPcmBytes);
    }

    public static synchronized void stopAndSummarize(Context ctx, String optionalTranscript) {
        boolean wasRec = recording.getAndSet(false);
        if (captureThread != null) {
            try { captureThread.join(1500); } catch (Exception ignored) {}
            captureThread = null;
        }

        SettingsStore prefs = new SettingsStore(ctx);
        File finalAudio = currentWavFile;

        // If direct capture was silent OR user chose OEM_SYNC, automatically check OEM built-in recorder!
        if (SettingsStore.REC_OEM_SYNC.equals(prefs.getRecordingMode()) || lastReport.likelySilent) {
            File oemRec = OemRecorderWatcher.findLatestOemRecording(120_000L);
            if (oemRec != null && oemRec.exists()) {
                finalAudio = oemRec;
                lastReport.captureMethod = "OEM_NATIVE_DUAL_CHANNEL";
                lastReport.likelySilent = false;
                lastReport.likelyDualSide = true;
            }
        }

        if (!wasRec && (optionalTranscript == null || optionalTranscript.trim().isEmpty())
                && (finalAudio == null || !finalAudio.exists())) {
            return;
        }

        CallSummarizerAi.CallSummaryResult summary = OnDeviceAiModelManager.runLocalAudioToNotesPipeline(
                ctx, finalAudio, optionalTranscript, lastReport.toArabicBadge());

        boolean zeroAudio = SettingsStore.REC_ZERO_AUDIO.equals(prefs.getRecordingMode());
        String savedAudioPath = "";
        if (finalAudio != null && finalAudio.exists()) {
            if (zeroAudio && finalAudio.equals(currentWavFile)) {
                //noinspection ResultOfMethodCallIgnored
                finalAudio.delete(); // Zero-Audio mode: summary saved, raw audio erased immediately!
            } else {
                savedAudioPath = finalAudio.getAbsolutePath();
            }
        }

        if (currentPhone != null && !currentPhone.isEmpty()) {
            KashifDbHelper db = KashifDbHelper.getInstance(ctx);
            db.saveCallNote(currentPhone, currentName, summary, savedAudioPath, false);
            db.purgeExpiredNotes(prefs.getNotesRetentionDays());
        }
    }

    /**
     * Interactive 3-second On-Device Audio Self-Test & Calibration Wizard!
     * Probes the phone's AudioSources right now, checks AEC disabling, measures live dBFS,
     * and calibrates the best source for this phone model before the user ever takes a real call.
     */
    @SuppressWarnings("MissingPermission")
    public static AudioSignalDspEngine.AudioQualityReport runQuickAudioCalibration(Context ctx) {
        AudioSignalDspEngine.AudioQualityReport rep = new AudioSignalDspEngine.AudioQualityReport();
        int minBuf = AudioRecord.getMinBufferSize(
                AudioSignalDspEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        short[] buf = new short[AudioSignalDspEngine.SAMPLE_RATE / 5];
        AudioSignalDspEngine dsp = new AudioSignalDspEngine();

        for (int i = 0; i < SOURCE_CANDIDATES.length; i++) {
            AudioRecord ar = null;
            try {
                ar = new AudioRecord(SOURCE_CANDIDATES[i], AudioSignalDspEngine.SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf * 2, buf.length * 4));
                if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                    ar.release();
                    continue;
                }
                rep.aecDisabled = AudioSignalDspEngine.disableEchoCancelerAndConfigureFx(ar.getAudioSessionId());
                rep.captureMethod = SOURCE_NAMES[i] + (rep.aecDisabled ? "+NoAEC+AGC" : "+AGC");
                ar.startRecording();
                for (int f = 0; f < 5; f++) { // ~1 second sample
                    int r = ar.read(buf, 0, buf.length);
                    if (r > 0) dsp.processFrameInPlace(buf, r, rep);
                }
                ar.stop();
                ar.release();
                if (rep.peakDbfs > AudioSignalDspEngine.SILENCE_THRESHOLD_DBFS) {
                    new SettingsStore(ctx).setBestAudioSourceIndex(i);
                    rep.durationSeconds = 1;
                    rep.likelySilent = false;
                    rep.likelyDualSide = rep.aecDisabled;
                    return rep;
                }
                rep.sourceHotSwitches++;
            } catch (Exception e) {
                if (ar != null) try { ar.release(); } catch (Exception ignored) {}
            }
        }
        rep.likelySilent = true;
        return rep;
    }
}
