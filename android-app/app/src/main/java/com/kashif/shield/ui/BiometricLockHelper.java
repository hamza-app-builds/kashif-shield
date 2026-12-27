package com.kashif.shield.ui;

import android.content.Context;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;

/**
 * Native Android BiometricPrompt Privacy Lock (API 28+) protecting sensitive AI Call Notes
 * and Offline Financial Dashboard with fingerprint/face verification.
 */
public class BiometricLockHelper {

    public interface Callback {
        void onUnlocked();
        void onFailed(String msg);
    }

    public static void authenticate(Context ctx, String titleAr, String subtitleAr, Callback cb) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            cb.onUnlocked();
            return;
        }
        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(ctx)
                    .setTitle(titleAr)
                    .setSubtitle(subtitleAr)
                    .setNegativeButton("إلغاء", ctx.getMainExecutor(), (d, w) -> cb.onFailed("تم الإلغاء"));
            BiometricPrompt prompt = builder.build();
            prompt.authenticate(new CancellationSignal(), ctx.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    cb.onUnlocked();
                }

                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    cb.onFailed(errString != null ? errString.toString() : "تعذر التحقق بالبصمة");
                }
            });
        } catch (Exception e) {
            // Device without enrolled biometrics -> gracefully unlock
            cb.onUnlocked();
        }
    }
}
