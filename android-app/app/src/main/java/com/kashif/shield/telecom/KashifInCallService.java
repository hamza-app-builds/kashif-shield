package com.kashif.shield.telecom;

import android.content.Intent;
import android.telecom.Call;
import android.telecom.InCallService;

import com.kashif.shield.ui.InCallActivity;

/**
 * v2.5 Custom Full-Screen InCallService Dialer Handler.
 * When Kashif Shield is set as the Default Phone App, renders our sleek full-screen
 * InCallActivity with live AI Scam Risk Meter, Last AI Call Note preview, and 1-tap Block!
 */
public class KashifInCallService extends InCallService {

    private static volatile Call currentCall;
    private static volatile KashifInCallService instance;

    public static Call getCurrentCall() { return currentCall; }
    public static KashifInCallService getInstance() { return instance; }

    @Override
    public void onCallAdded(Call call) {
        super.onCallAdded(call);
        instance = this;
        currentCall = call;

        Intent ui = new Intent(this, InCallActivity.class);
        ui.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        String phone = (call.getDetails() != null && call.getDetails().getHandle() != null)
                ? call.getDetails().getHandle().getSchemeSpecificPart() : "";
        ui.putExtra("phone", phone);
        try {
            startActivity(ui);
        } catch (Exception ignored) {}
    }

    @Override
    public void onCallRemoved(Call call) {
        super.onCallRemoved(call);
        if (currentCall == call) currentCall = null;
        InCallActivity.finishIfOpen();
    }

    public static void answerCurrentCall() {
        Call c = currentCall;
        if (c != null) {
            try { c.answer(0); } catch (Exception ignored) {}
        }
    }

    public static void hangupCurrentCall() {
        Call c = currentCall;
        if (c != null) {
            try {
                if (c.getState() == Call.STATE_RINGING) c.reject(false, null);
                else c.disconnect();
            } catch (Exception ignored) {}
        }
    }
}
