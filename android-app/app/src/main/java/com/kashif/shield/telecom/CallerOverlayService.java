package com.kashif.shield.telecom;

import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.kashif.shield.data.KashifDbHelper;

/**
 * Floating Caller ID Overlay, Real-Time Red Scam Alert Banner, and Family Shield Termination Banner.
 */
public class CallerOverlayService extends Service {

    private WindowManager windowManager;
    private View overlayView;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        removeExistingOverlay();

        String mode = intent.getStringExtra("mode");
        String phone = intent.getStringExtra("phone");
        String name = intent.getStringExtra("name");
        String meta = intent.getStringExtra("meta");
        String lastNote = intent.getStringExtra("last_note");
        String alertReason = intent.getStringExtra("alert_reason");
        int spamScore = intent.getIntExtra("spam_score", 0);

        boolean isAlert = "SCAM_ALERT".equals(mode) || "FAMILY_TERMINATED".equals(mode);
        if ("FAMILY_TERMINATED".equals(mode)) {
            ScamAlarmSoundEngine.playScamAlarm(this, ScamAlarmSoundEngine.ROLE_FAMILY_MEMBER,
                    "تحذير من درع العائلة. تم إغلاق المكالمة للاشتباه في محاولة احتيال. لا تشارك أي أكواد سرية أبداً.");
        } else if ("SCAM_ALERT".equals(mode)) {
            ScamAlarmSoundEngine.playScamAlarm(this, ScamAlarmSoundEngine.ROLE_CALLER,
                    "تحذير! هذه المكالمة قد تكون محاولة احتيال. لا تعطي أي كود بنكي أو بيانات سرية.");
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 32, 36, 32);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(36f);
        bg.setColor(isAlert ? Color.parseColor("#EE7F1D1D") : Color.parseColor("#EE0F172A"));
        bg.setStroke(3, isAlert ? Color.parseColor("#F87171") : Color.parseColor("#10B981"));
        root.setBackground(bg);

        TextView badge = new TextView(this);
        badge.setText("FAMILY_TERMINATED".equals(mode)
                ? "🛡️ تم إنهاء المكالمة بواسطة درع العائلة"
                : (isAlert ? "🚨 تحذير ذكاء اصطناعي: احتمال احتيال " + spamScore + "%" : "🛡️ كاشف شيلد — هوية المتصل"));
        badge.setTextColor(isAlert ? Color.parseColor("#FECACA") : Color.parseColor("#34D399"));
        badge.setTextSize(13f);
        root.addView(badge);

        TextView title = new TextView(this);
        title.setText(name != null ? name : phone);
        title.setTextColor(Color.WHITE);
        title.setTextSize(19f);
        title.setPadding(0, 8, 0, 4);
        root.addView(title);

        if (meta != null && !meta.isEmpty()) {
            TextView sub = new TextView(this);
            sub.setText(phone + " • " + meta);
            sub.setTextColor(Color.parseColor("#CBD5E1"));
            sub.setTextSize(13f);
            root.addView(sub);
        }

        if (alertReason != null && !alertReason.isEmpty()) {
            TextView reasonTv = new TextView(this);
            reasonTv.setText(alertReason);
            reasonTv.setTextColor(Color.parseColor("#FEF08A"));
            reasonTv.setTextSize(14f);
            reasonTv.setPadding(0, 10, 0, 8);
            root.addView(reasonTv);
        }

        if (lastNote != null && !lastNote.isEmpty()) {
            TextView noteTv = new TextView(this);
            noteTv.setText("📝 آخر ملخص مكالمة:\n" + lastNote);
            noteTv.setTextColor(Color.parseColor("#E0F2FE"));
            noteTv.setTextSize(13f);
            noteTv.setPadding(16, 12, 16, 12);
            GradientDrawable noteBg = new GradientDrawable();
            noteBg.setCornerRadius(18f);
            noteBg.setColor(Color.parseColor("#660284C7"));
            noteTv.setBackground(noteBg);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = 14;
            root.addView(noteTv, nlp);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = 18;

        if (phone != null && !phone.isEmpty() && !isAlert) {
            Button waBtn = new Button(this);
            waBtn.setText("واتساب");
            waBtn.setOnClickListener(v -> {
                String clean = phone.replace("+", "").replaceAll("\\s+", "");
                Intent wa = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + clean));
                wa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { startActivity(wa); } catch (Exception ignored) {}
                removeExistingOverlay();
                stopSelf();
            });
            actions.addView(waBtn);
        }

        if (phone != null && !phone.isEmpty()) {
            Button blockBtn = new Button(this);
            blockBtn.setText("حظر الرقم");
            blockBtn.setOnClickListener(v -> {
                KashifDbHelper.getInstance(this).blockNumber(phone, "حظر فوري من شاشة الاتصال");
                FamilyShieldController.endActiveCallNow(this);
                Toast.makeText(this, "تم حظر الرقم بنجاح", Toast.LENGTH_SHORT).show();
                removeExistingOverlay();
                stopSelf();
            });
            actions.addView(blockBtn);
        }

        Button closeBtn = new Button(this);
        closeBtn.setText("إغلاق");
        closeBtn.setOnClickListener(v -> {
            removeExistingOverlay();
            stopSelf();
        });
        actions.addView(closeBtn);

        root.addView(actions, alp);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.y = 140;

        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        overlayView = root;
        try {
            windowManager.addView(overlayView, params);
        } catch (Exception ignored) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void removeExistingOverlay() {
        if (windowManager != null && overlayView != null) {
            try { windowManager.removeView(overlayView); } catch (Exception ignored) {}
            overlayView = null;
        }
    }

    @Override
    public void onDestroy() {
        removeExistingOverlay();
        super.onDestroy();
    }
}
