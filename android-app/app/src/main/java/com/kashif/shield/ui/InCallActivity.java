package com.kashif.shield.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.kashif.shield.ai.LiveCallSpeechMonitor;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.telecom.KashifInCallService;

/**
 * v2.5 Full-Screen Custom Call Screen (InCallActivity):
 *  - Displays Caller Name, Verified/Scam Shield Badge, Carrier & Governorate
 *  - Shows Last AI Call Note 📝 right on the call screen before you speak
 *  - Live Streaming Scam Risk Gauge updated in real time by LiveCallSpeechMonitor
 *  - Big Answer / Hangup / Speaker / Mute / Hangup & Block controls
 */
public class InCallActivity extends Activity {

    private static volatile InCallActivity openInstance;
    private TextView liveRiskTv;
    private TextView liveSnippetTv;
    private boolean speakerOn = false;
    private boolean muted = false;

    public static void finishIfOpen() {
        InCallActivity act = openInstance;
        if (act != null) {
            try { act.runOnUiThread(act::finish); } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        openInstance = this;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            //noinspection deprecation
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }

        String rawPhone = getIntent().getStringExtra("phone");
        if (rawPhone == null || rawPhone.isEmpty()) rawPhone = "+201099887766";
        KashifDbHelper db = KashifDbHelper.getInstance(this);
        KashifDbHelper.CallerInfo info = db.lookupOffline(rawPhone);
        boolean isScam = info.spamScore >= 70;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(isScam ? Color.parseColor("#2B0A10") : UiFactory.COLOR_BG);
        int p = UiFactory.dp(this, 22);
        root.setPadding(p, UiFactory.dp(this, 44), p, UiFactory.dp(this, 32));

        root.addView(UiFactory.badge(this,
                isScam ? "🚨 تحذير احتيال " + info.spamScore + "%" : (info.verified ? "✔ رقم موثق رسمياً" : "🛡️ شاشة كاشف شيلد الذكية"),
                isScam ? UiFactory.COLOR_DANGER : UiFactory.COLOR_EMERALD,
                isScam ? Color.WHITE : Color.parseColor("#04120C")));

        TextView nameTv = new TextView(this);
        nameTv.setText((info.nameAr != null && !info.nameAr.isEmpty()) ? info.nameAr : info.phone);
        nameTv.setTextColor(Color.WHITE);
        nameTv.setTextSize(26f);
        nameTv.setGravity(Gravity.CENTER);
        nameTv.setPadding(0, UiFactory.dp(this, 18), 0, UiFactory.dp(this, 6));
        root.addView(nameTv);

        TextView metaTv = UiFactory.subtitle(this, info.phone + " • " + info.carrier + " • " + info.city);
        metaTv.setGravity(Gravity.CENTER);
        root.addView(metaTv);

        // Live Streaming AI Scam Risk Monitor Box
        LinearLayout riskBox = UiFactory.card(this);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = UiFactory.dp(this, 20);
        riskBox.setLayoutParams(rlp);
        liveRiskTv = UiFactory.title(this, "🧠 فحص الاحتيال الصوتي اللحظي: " + Math.max(info.spamScore, LiveCallSpeechMonitor.getCurrentRiskScore()) + "%");
        liveSnippetTv = UiFactory.subtitle(this, "الذكاء الاصطناعي المحلي يراقب المكالمة لحمايتك من طلب الـ OTP أو الاحتيال.");
        riskBox.addView(liveRiskTv);
        riskBox.addView(liveSnippetTv);
        root.addView(riskBox);

        // Last AI Call Note Preview right on the Call Screen!
        if (info.lastNotePreview != null && !info.lastNotePreview.isEmpty()) {
            LinearLayout noteBox = UiFactory.card(this);
            noteBox.setBackground(UiFactory.roundedBg(this, Color.parseColor("#112A44"), UiFactory.COLOR_BLUE, 14));
            noteBox.addView(UiFactory.title(this, "📝 آخر ملخص مكالمة مع هذا المتصل:"));
            TextView nt = new TextView(this);
            nt.setText(info.lastNotePreview);
            nt.setTextColor(Color.parseColor("#E0F2FE"));
            nt.setTextSize(13.5f);
            noteBox.addView(nt);
            root.addView(noteBox);
        }

        // Utility Row: Speaker + Mute
        LinearLayout utilRow = new LinearLayout(this);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = UiFactory.dp(this, 16);
        utilRow.setLayoutParams(ulp);

        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        Button spkBtn = UiFactory.button(this, "🔊 مكبر الصوت", UiFactory.COLOR_SURFACE_2, Color.WHITE);
        spkBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        spkBtn.setOnClickListener(v -> {
            speakerOn = !speakerOn;
            if (am != null) am.setSpeakerphoneOn(speakerOn);
            spkBtn.setText(speakerOn ? "🔊 مكبر الصوت (مفعّل)" : "🔊 مكبر الصوت");
        });

        Button muteBtn = UiFactory.button(this, "🔇 كتم المايك", UiFactory.COLOR_SURFACE_2, Color.WHITE);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        mlp.rightMargin = UiFactory.dp(this, 10);
        muteBtn.setLayoutParams(mlp);
        muteBtn.setOnClickListener(v -> {
            muted = !muted;
            if (am != null) am.setMicrophoneMute(muted);
            muteBtn.setText(muted ? "🔇 مكتوم" : "🔇 كتم المايك");
        });
        utilRow.addView(spkBtn);
        utilRow.addView(muteBtn);
        root.addView(utilRow);

        // Primary Call Controls Row: Answer + Hangup + Block
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = UiFactory.dp(this, 24);
        ctrlRow.setLayoutParams(clp);

        Button ansBtn = UiFactory.button(this, "📞 رد", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        ansBtn.setLayoutParams(new LinearLayout.LayoutParams(0, UiFactory.dp(this, 56), 1f));
        ansBtn.setOnClickListener(v -> {
            KashifInCallService.answerCurrentCall();
            Toast.makeText(this, "تم الرد — محرك التسجيل والذكاء الاصطناعي نشط", Toast.LENGTH_SHORT).show();
        });

        Button endBtn = UiFactory.button(this, "🛑 إنهاء", UiFactory.COLOR_DANGER, Color.WHITE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, UiFactory.dp(this, 56), 1f);
        elp.rightMargin = UiFactory.dp(this, 10);
        endBtn.setLayoutParams(elp);
        endBtn.setOnClickListener(v -> {
            KashifInCallService.hangupCurrentCall();
            finish();
        });

        final String finalPhone = info.phone;
        Button blockEndBtn = UiFactory.button(this, "🚫 قفل وحظر", Color.parseColor("#7F1D1D"), Color.WHITE);
        LinearLayout.LayoutParams belp = new LinearLayout.LayoutParams(0, UiFactory.dp(this, 56), 1f);
        belp.rightMargin = UiFactory.dp(this, 10);
        blockEndBtn.setLayoutParams(belp);
        blockEndBtn.setOnClickListener(v -> {
            db.blockNumber(finalPhone, "حظر فوري من شاشة الاتصال");
            KashifInCallService.hangupCurrentCall();
            Toast.makeText(this, "تم إنهاء المكالمة وحظر الرقم!", Toast.LENGTH_SHORT).show();
            finish();
        });

        ctrlRow.addView(ansBtn);
        ctrlRow.addView(endBtn);
        ctrlRow.addView(blockEndBtn);
        root.addView(ctrlRow);

        LiveCallSpeechMonitor.setLiveListener((risk, snippet, headline) -> {
            liveRiskTv.setText("🧠 خطر الاحتيال اللحظي: " + risk + "% — " + headline);
            if (risk >= 75) liveRiskTv.setTextColor(UiFactory.COLOR_DANGER);
            liveSnippetTv.setText("آخر ما قيل: «" + snippet + "»");
        });

        setContentView(root);
    }

    @Override
    protected void onDestroy() {
        LiveCallSpeechMonitor.setLiveListener(null);
        if (openInstance == this) openInstance = null;
        super.onDestroy();
    }
}
