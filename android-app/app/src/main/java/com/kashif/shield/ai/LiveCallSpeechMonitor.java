package com.kashif.shield.ai;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import com.kashif.shield.telecom.ActiveCallState;
import com.kashif.shield.telecom.CallerOverlayService;
import com.kashif.shield.telecom.FamilyShieldController;
import com.kashif.shield.telecom.ScamAlarmSoundEngine;

import java.util.ArrayList;

/**
 * v2.2 Real-Time Streaming Arabic Speech & Scam Monitor:
 *  - Runs DURING active calls (using Native Whisper JNI chunks when installed OR Android Offline
 *    SpeechRecognizer ar-EG fallback)
 *  - Analyzes every ~3-second spoken phrase through ScamDetectorAi.analyzeLiveText()
 *  - Fires instant Red Alert + Custom Alarm Sound + Family Guardian Alert the moment a scammer
 *    asks for CVV / OTP / AnyDesk — even BEFORE an OTP SMS arrives!
 *  - Accumulates full call transcript so SmartCallRecorder writes a real AI summary into Notes!
 */
public class LiveCallSpeechMonitor {

    public interface LiveListener {
        void onLiveUpdate(int currentScamRisk, String latestSnippet, String alertHeadline);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static SpeechRecognizer recognizer;
    private static final StringBuilder transcriptBuffer = new StringBuilder();
    private static volatile int currentRiskScore = 0;
    private static volatile boolean alertFiredForThisCall = false;
    private static volatile boolean active = false;
    private static volatile LiveListener uiListener;

    public static void setLiveListener(LiveListener listener) {
        uiListener = listener;
    }

    public static int getCurrentRiskScore() {
        return currentRiskScore;
    }

    public static synchronized String consumeAccumulatedTranscript() {
        String out = transcriptBuffer.toString().trim();
        transcriptBuffer.setLength(0);
        return out;
    }

    /**
     * Feeds a recognized Arabic/English text chunk (from either Native Whisper JNI or Offline SpeechRecognizer)
     * into the real-time Scam Speech Detector!
     */
    public static void onSpokenChunkRecognized(Context ctx, String chunk) {
        if (chunk == null || chunk.trim().isEmpty()) return;
        synchronized (LiveCallSpeechMonitor.class) {
            if (transcriptBuffer.length() > 0) transcriptBuffer.append("، ");
            transcriptBuffer.append(chunk.trim());
        }

        String callerPhone = ActiveCallState.getActivePhone();
        boolean unknown = !ActiveCallState.isCallerInContacts();
        ScamDetectorAi.ScamAssessment eval = ScamDetectorAi.analyzeLiveText(
                transcriptBuffer.toString(), unknown, callerPhone);

        currentRiskScore = Math.max(currentRiskScore, eval.riskScore);
        LiveListener l = uiListener;
        if (l != null) {
            MAIN.post(() -> l.onLiveUpdate(currentRiskScore, chunk.trim(), eval.headlineAr));
        }

        if (eval.isCritical && !alertFiredForThisCall) {
            alertFiredForThisCall = true;
            String reason = "كشف صوتي لحظي أثناء المكالمة: " + String.join(" — ", eval.reasons);
            ScamAlarmSoundEngine.playScamAlarm(ctx, ScamAlarmSoundEngine.ROLE_CALLER,
                    "تحذير فوري! المتصل يطلب بيانات سرية أو يمارس أسلوب احتيال. أغلق المكالمة فوراً.");
            FamilyShieldController.dispatchScamAlertToFamily(ctx, callerPhone, eval.riskScore, reason);

            Intent overlay = new Intent(ctx, CallerOverlayService.class);
            overlay.putExtra("mode", "SCAM_ALERT");
            overlay.putExtra("phone", callerPhone);
            overlay.putExtra("name", eval.headlineAr);
            overlay.putExtra("spam_score", eval.riskScore);
            overlay.putExtra("alert_reason", reason);
            try { ctx.startService(overlay); } catch (Exception ignored) {}
        }
    }

    public static void startMonitoring(Context ctx) {
        stopMonitoring();
        synchronized (LiveCallSpeechMonitor.class) {
            transcriptBuffer.setLength(0);
        }
        currentRiskScore = 0;
        alertFiredForThisCall = false;
        active = true;

        // If native Whisper JNI is loaded, SmartCallRecorder feeds 16kHz PCM directly to onSpokenChunkRecognized!
        if (NativeAiBridge.isNativeEngineAvailable()) return;

        // Otherwise start lightweight Android Offline SpeechRecognizer (ar-EG) on main looper
        final Context appCtx = ctx.getApplicationContext();
        MAIN.post(() -> startOfflineRecognizerCycle(appCtx));
    }

    private static void startOfflineRecognizerCycle(Context ctx) {
        if (!active || !SpeechRecognizer.isRecognitionAvailable(ctx)) return;
        try {
            if (recognizer != null) {
                try { recognizer.destroy(); } catch (Exception ignored) {}
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) {
                        onSpokenChunkRecognized(ctx, list.get(0));
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) {
                        onSpokenChunkRecognized(ctx, list.get(0));
                    }
                    if (active) MAIN.postDelayed(() -> startOfflineRecognizerCycle(ctx), 600);
                }

                @Override
                public void onError(int error) {
                    if (active) MAIN.postDelayed(() -> startOfflineRecognizerCycle(ctx), 1500);
                }
            });

            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG");
            i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            recognizer.startListening(i);
        } catch (Exception ignored) {}
    }

    public static void stopMonitoring() {
        active = false;
        MAIN.post(() -> {
            if (recognizer != null) {
                try { recognizer.stopListening(); } catch (Exception ignored) {}
                try { recognizer.destroy(); } catch (Exception ignored) {}
                recognizer = null;
            }
        });
    }
}
