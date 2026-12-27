package com.kashif.shield.telecom;

import android.content.Intent;
import android.telecom.Call;
import android.telecom.CallScreeningService;

import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;

/**
 * Instant <50ms Offline-First Call Screening Service.
 * Identifies callers from the Day-1 seed DB & cached Cloudflare records, blocks known scammers
 * automatically, and triggers the Floating Caller Overlay with the Last AI Call Note preview!
 */
public class KashifCallScreeningService extends CallScreeningService {

    @Override
    public void onScreenCall(Call.Details callDetails) {
        String rawPhone = (callDetails.getHandle() != null) ? callDetails.getHandle().getSchemeSpecificPart() : "";
        KashifDbHelper db = KashifDbHelper.getInstance(this);
        SettingsStore prefs = new SettingsStore(this);

        KashifDbHelper.CallerInfo info = db.lookupOffline(rawPhone);
        boolean isBlocked = db.isBlocked(rawPhone) || (prefs.isAutoBlockSpam() && info.spamScore >= 85);

        ActiveCallState.onCallStarted(this, info.phone, info.nameAr);

        CallResponse.Builder resp = new CallResponse.Builder();
        if (isBlocked) {
            resp.setDisallowCall(true)
                .setRejectCall(true)
                .setSkipCallLog(false)
                .setSkipNotification(true);
        } else {
            resp.setDisallowCall(false).setRejectCall(false);
            // Show floating Caller ID + Last AI Call Note overlay
            Intent overlay = new Intent(this, CallerOverlayService.class);
            overlay.putExtra("mode", info.spamScore >= 70 ? "SCAM_ALERT" : "CALLER_ID");
            overlay.putExtra("phone", info.phone);
            overlay.putExtra("name", (info.nameAr != null && !info.nameAr.isEmpty()) ? info.nameAr : "متصل غير محفوظ");
            overlay.putExtra("meta", info.carrier + (info.city.isEmpty() ? "" : " • " + info.city));
            overlay.putExtra("spam_score", info.spamScore);
            overlay.putExtra("last_note", info.lastNotePreview == null ? "" : info.lastNotePreview);
            overlay.putExtra("notes_count", info.notesCount);
            try {
                startService(overlay);
            } catch (Exception ignored) {}
        }

        respondToCall(callDetails, resp.build());
    }
}
