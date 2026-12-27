package com.kashif.shield.telecom;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * Optional opt-in AccessibilityService used outside Google Play to allow clearer call audio
 * capture on Android 10–15+ devices for the 100% On-Device AI Call Summarizer & Scam Shield.
 */
public class CallAccessibilityService extends AccessibilityService {

    private static volatile boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Passive audio-capture eligibility only; never reads or scrapes screen content.
    }

    @Override
    public void onInterrupt() {
        running = false;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
