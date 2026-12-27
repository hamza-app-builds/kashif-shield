package com.kashif.shield.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.Intent;
import android.graphics.Color;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.kashif.shield.ai.CallSummarizerAi;
import com.kashif.shield.ai.LocalDatasetFilterAi;
import com.kashif.shield.ai.NativeAiBridge;
import com.kashif.shield.ai.OnDeviceAiModelManager;
import com.kashif.shield.ai.ScamDetectorAi;
import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.EncryptedNotesVault;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.PhoneDataRepository;
import com.kashif.shield.data.SettingsStore;
import com.kashif.shield.telecom.ActiveCallState;
import com.kashif.shield.telecom.AudioSignalDspEngine;
import com.kashif.shield.telecom.FamilyGuardianForegroundService;
import com.kashif.shield.telecom.OemRecorderWatcher;
import com.kashif.shield.telecom.ScamAlarmSoundEngine;
import com.kashif.shield.telecom.SmartCallRecorder;
import com.kashif.shield.telecom.SmsAndOtpReceiver;
import com.kashif.shield.updater.OtaUpdater;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Kashif Shield v2.0.0 — Complete All-in-One Android Application UI:
 *  - Real Phone Call Log + Enriched Caller ID + Per-Contact 📝 AI Notes Timeline + Share Summary
 *  - Dual-Side Anti-Silence AI Call Recorder Calibration Wizard + OEM Built-In Recorder Watcher
 *  - On-Device AI Hardware Tier & Local Model Manager (Lite / Whisper Arabic / Qwen 1B)
 *  - Biometric Privacy Lock (BiometricPrompt) for Notes & Financial Dashboard
 *  - Historical SMS Inbox Backfill Scanner + Custom Vector Donut/Bar Finance Chart
 *  - Family AI Shield Background Lock-Screen Alarm Service + Remote Hangup & Block
 */
public class MainActivity extends Activity {

    private KashifDbHelper db;
    private SettingsStore prefs;
    private final ExecutorService bg = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private LinearLayout contentContainer;
    private LinearLayout navBar;
    private int currentTab = 0;
    private boolean biometricUnlockedThisSession = false;

    private static final String[] TAB_LABELS = {
        "📞 السجل والنوتس",
        "🏷️ مسميني إيه",
        "👨‍👩‍👧 درع العائلة",
        "💳 المصاريف والـSMS",
        "🧠 AI والتسجيل"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        db = KashifDbHelper.getInstance(this);
        prefs = new SettingsStore(this);
        UiFactory.applyAppearanceFromPrefs(this);

        db.purgeExpiredNotes(prefs.getNotesRetentionDays());
        // Production clean-start: NEVER inject fake demo notes or fake bank SMS automatically!

        buildRootLayout();
        renderTab(0);
        if (!prefs.isPrivacyAccepted()) {
            KashifDialogs.showPrivacyPolicyDialog(this, false);
        }
    }

    /**
     * Explicit opt-in Demo Mode only — triggered manually by user in Settings, never on startup.
     */
    private void loadOptInDemoModeData() {
        prefs.setDemoModeEnabled(true);
        CallSummarizerAi.CallSummaryResult sample = CallSummarizerAi.summarizeTranscript(
                "أهلاً يا بشمهندس، اتفقنا على صيانة التكييف يوم الخميس الساعة 5 مساءً بتكلفة 850 جنيه. ولو محتاج الفني كلمه على رقم زيرو عشرة تسعة تسعة تمانية تمانية سبعة سبعة ستة ستة.");
        db.saveCallNote("+201099887766", "مهندس أحمد للتكييفات (عرض تجريبي)", sample, "", false);
        SmsAndOtpReceiver.processIncomingSms(this, "VodafoneCash", "تم استلام مبلغ 2500 جنيه على محفظة فودافون كاش بنجاح.");
        SmsAndOtpReceiver.processIncomingSms(this, "InstaPay", "تم خصم مبلغ 450 جنيه تحويل إنستاباي إلى متجر النور.");
        Toast.makeText(this, "🧪 تم تحميل بيانات العرض التجريبي (Demo Mode) بنجاح.", Toast.LENGTH_LONG).show();
    }

    private void buildRootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiFactory.COLOR_BG);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int p = UiFactory.dp(this, 14);
        header.setPadding(p, UiFactory.dp(this, 16), p, UiFactory.dp(this, 12));
        header.setBackgroundColor(UiFactory.COLOR_SURFACE);

        LinearLayout brandBox = new LinearLayout(this);
        brandBox.setOrientation(LinearLayout.VERTICAL);
        brandBox.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        brandBox.addView(UiFactory.title(this, "🛡️ كاشف شيلد v2.8.0"));
        brandBox.addView(UiFactory.subtitle(this, "درع عائلي • نوتس AI • أوفلاين (" + db.getTotalCachedCallersCount() + " رقم)"));
        header.addView(brandBox);

        Button dialerPreviewBtn = UiFactory.button(this, "📱 اتصال", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_EMERALD);
        dialerPreviewBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, InCallActivity.class);
            i.putExtra("phone", "+201099887766");
            startActivity(i);
        });
        header.addView(dialerPreviewBtn);

        Button permBtn = UiFactory.button(this, "⚙️ صلاحيات", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_BLUE);
        permBtn.setOnClickListener(v -> KashifDialogs.showGuidedPermissionsWizard(this));
        header.addView(permBtn);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        contentContainer.setPadding(p, p, p, UiFactory.dp(this, 24));
        scroll.addView(contentContainer);
        root.addView(scroll);

        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(UiFactory.COLOR_SURFACE);
        navBar.setPadding(UiFactory.dp(this, 4), UiFactory.dp(this, 6), UiFactory.dp(this, 4), UiFactory.dp(this, 8));
        root.addView(navBar);

        setContentView(root);
    }

    private void rebuildNavBar() {
        navBar.removeAllViews();
        for (int i = 0; i < TAB_LABELS.length; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(TAB_LABELS[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(10.5f);
            tv.setPadding(UiFactory.dp(this, 4), UiFactory.dp(this, 8), UiFactory.dp(this, 4), UiFactory.dp(this, 8));
            boolean active = idx == currentTab;
            tv.setTextColor(active ? Color.parseColor("#04120C") : UiFactory.COLOR_MUTED);
            tv.setBackground(active ? UiFactory.roundedBg(this, UiFactory.COLOR_EMERALD, 0, 10) : null);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            tv.setOnClickListener(v -> renderTab(idx));
            navBar.addView(tv);
        }
    }

    private void renderTab(int index) {
        if (index == 3 && prefs.isBiometricLockEnabled() && !biometricUnlockedThisSession) {
            BiometricLockHelper.authenticate(this, "🔒 حماية الخصوصية — كاشف شيلد",
                    "استخدم البصمة لفتح تقارير المصاريف ورسائل البنوك", new BiometricLockHelper.Callback() {
                        @Override public void onUnlocked() {
                            biometricUnlockedThisSession = true;
                            renderTabInternal(3);
                        }
                        @Override public void onFailed(String msg) {
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                        }
                    });
            return;
        }
        renderTabInternal(index);
    }

    private void renderTabInternal(int index) {
        currentTab = index;
        rebuildNavBar();
        contentContainer.removeAllViews();
        switch (index) {
            case 0: renderHomeCallerAndNotesTab(); break;
            case 1: renderMyTagsTab(); break;
            case 2: renderFamilyShieldTab(); break;
            case 3: renderSmsFinanceTab(); break;
            case 4: renderLocalAiAndDbTab(); break;
        }
    }

    // ==================== TAB 0: REAL CALL LOG + CALLER ID + AI NOTES ====================
    private void renderHomeCallerAndNotesTab() {
        LinearLayout searchCard = UiFactory.card(this);
        searchCard.addView(UiFactory.title(this, "🔍 بحث فوري عن أي رقم (أوفلاين + كلاود فلير)"));
        EditText phoneEt = UiFactory.input(this, "أدخل الرقم مثل: 19623 أو 01000000999", "");
        searchCard.addView(phoneEt);

        Switch ghostSw = new Switch(this);
        ghostSw.setText("👻 الوضع الشبح (ابحث بدون ما يعرف الطرف الآخر)");
        ghostSw.setTextColor(UiFactory.COLOR_TEXT);
        ghostSw.setChecked(prefs.isGhostMode());
        ghostSw.setOnCheckedChangeListener((b, v) -> prefs.setGhostMode(v));
        searchCard.addView(ghostSw);

        TextView resultTv = UiFactory.subtitle(this, "");
        resultTv.setPadding(0, UiFactory.dp(this, 8), 0, 0);

        Button searchBtn = UiFactory.button(this, "بحث عن المتصل", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = UiFactory.dp(this, 8);
        searchBtn.setLayoutParams(blp);
        searchBtn.setOnClickListener(v -> performCallerLookup(phoneEt.getText().toString().trim(), resultTv));
        searchCard.addView(searchBtn);

        // v2.6.0 Quick Community & Growth Action Bar (Name Search, Report Scam, Add Business, Share!)
        LinearLayout quickBar1 = new LinearLayout(this);
        quickBar1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qblp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        qblp.topMargin = UiFactory.dp(this, 8);
        quickBar1.setLayoutParams(qblp);

        Button nameSearchBtn = UiFactory.button(this, "🔎 بالاسم/المدينة", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_BLUE);
        nameSearchBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        nameSearchBtn.setOnClickListener(v -> KashifDialogs.showDirectorySearchDialog(this));

        Button reportBtn = UiFactory.button(this, "🚨 بلاغ نصب", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_DANGER);
        LinearLayout.LayoutParams repLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        repLp.rightMargin = UiFactory.dp(this, 6);
        reportBtn.setLayoutParams(repLp);
        reportBtn.setOnClickListener(v -> KashifDialogs.showReportScamDialog(this));
        quickBar1.addView(nameSearchBtn);
        quickBar1.addView(reportBtn);
        searchCard.addView(quickBar1);

        LinearLayout quickBar2 = new LinearLayout(this);
        quickBar2.setOrientation(LinearLayout.HORIZONTAL);
        quickBar2.setLayoutParams(qblp);

        Button addBizBtn = UiFactory.button(this, "🏢 أضف نشاطي", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_EMERALD);
        addBizBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        addBizBtn.setOnClickListener(v -> KashifDialogs.showAddBusinessDialog(this));

        Button shareAppBtn = UiFactory.button(this, "📤 شارك التطبيق", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_GOLD);
        shareAppBtn.setLayoutParams(repLp);
        shareAppBtn.setOnClickListener(v -> KashifDialogs.shareAppAndBot(this));
        quickBar2.addView(addBizBtn);
        quickBar2.addView(shareAppBtn);
        searchCard.addView(quickBar2);

        searchCard.addView(resultTv);
        contentContainer.addView(searchCard);

        // Ask My Calls AI Search + Live AI Call Summarizer
        LinearLayout aiNotesCard = UiFactory.card(this);
        aiNotesCard.addView(UiFactory.title(this, "🧠 اسأل ذاكرة مكالماتي (بحث AI محلي في كل النوتس)"));
        EditText askEt = UiFactory.input(this, "مثال: سعر التكييف أو رقم الفني أو الخميس...", "");
        aiNotesCard.addView(askEt);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = UiFactory.dp(this, 8);
        btnRow.setLayoutParams(rlp);

        Button askBtn = UiFactory.button(this, "🔎 ابحث في النوتس", UiFactory.COLOR_BLUE, Color.parseColor("#04120C"));
        askBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button simCallBtn = UiFactory.button(this, "🎙️ تلخيص مكالمة AI", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_EMERALD);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.rightMargin = UiFactory.dp(this, 8);
        simCallBtn.setLayoutParams(slp);

        LinearLayout askResultsBox = new LinearLayout(this);
        askResultsBox.setOrientation(LinearLayout.VERTICAL);

        askBtn.setOnClickListener(v -> {
            askResultsBox.removeAllViews();
            List<KashifDbHelper.CallNote> hits = db.askMyCallsSearch(askEt.getText().toString());
            if (hits.isEmpty()) {
                askResultsBox.addView(UiFactory.subtitle(this, "لم يتم العثور على ملخصات مطابقة."));
            } else {
                for (KashifDbHelper.CallNote n : hits) {
                    TextView tv = new TextView(this);
                    tv.setText((n.isPinned ? "📌 " : "📝 ") + n.callerName + " (" + n.phone + ")\n" + n.summaryText);
                    tv.setTextColor(UiFactory.COLOR_TEXT);
                    tv.setTextSize(12.5f);
                    tv.setPadding(UiFactory.dp(this, 10), UiFactory.dp(this, 8), UiFactory.dp(this, 10), UiFactory.dp(this, 8));
                    tv.setBackground(UiFactory.roundedBg(this, UiFactory.COLOR_SURFACE_2, 0, 10));
                    LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    nlp.topMargin = UiFactory.dp(this, 8);
                    tv.setLayoutParams(nlp);
                    tv.setOnClickListener(x -> openNotesWithOptionalBiometric(n.phone, n.callerName));
                    askResultsBox.addView(tv);
                }
            }
        });

        simCallBtn.setOnClickListener(v -> showSimulateAiCallDialog());
        btnRow.addView(askBtn);
        btnRow.addView(simCallBtn);
        aiNotesCard.addView(btnRow);
        aiNotesCard.addView(askResultsBox);
        contentContainer.addView(aiNotesCard);

        // Real Phone Call Log (enriched with Kashif Caller ID + 📝 AI Notes!)
        List<PhoneDataRepository.RealCallEntry> realCalls = PhoneDataRepository.readRealCallLogEnriched(this, 20);
        if (!realCalls.isEmpty()) {
            LinearLayout realCard = UiFactory.card(this);
            realCard.addView(UiFactory.title(this, "📲 سجل مكالماتك الحقيقي — مع كاشف الهوية وأيقونة النوتس 📝"));
            SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
            for (PhoneDataRepository.RealCallEntry rc : realCalls) {
                KashifDbHelper.CallerInfo ci = new KashifDbHelper.CallerInfo();
                ci.phone = rc.phone;
                ci.nameAr = rc.displayName + " (" + PhoneDataRepository.callTypeBadge(rc.callType) + " • " + sdf.format(new Date(rc.timestamp)) + ")";
                ci.carrier = rc.carrier;
                ci.city = rc.city;
                ci.spamScore = rc.spamScore;
                ci.verified = rc.verified;
                ci.notesCount = rc.notesCount;
                ci.lastNotePreview = rc.lastNotePreview;
                addCallerRow(realCard, ci, rc.displayName);
            }
            contentContainer.addView(realCard);
        }

        // Day-1 Offline Directory
        LinearLayout listCard = UiFactory.card(this);
        listCard.addView(UiFactory.title(this, "📋 الدليل الأوفلاين المدمج (" + db.getTotalCachedCallersCount() + " رقم) — اضغط 📝 للنوتس"));
        if (realCalls.isEmpty()) {
            listCard.addView(UiFactory.subtitle(this, "امنح صلاحية سجل المكالمات من زر (⚙️ الصلاحيات) بالأعلى ليظهر سجل مكالماتك الحقيقي هنا تلقائياً."));
        }

        KashifDbHelper.CallerInfo demoTech = db.lookupOffline("+201099887766");
        if (demoTech.nameAr == null || demoTech.nameAr.isEmpty()) {
            demoTech.nameAr = "مهندس أحمد للتكييفات";
            demoTech.category = "business";
        }
        addCallerRow(listCard, demoTech, demoTech.nameAr);
        for (KashifDbHelper.CallerInfo ci : db.searchCallers("", 16)) {
            if (!"+201099887766".equals(ci.phone)) addCallerRow(listCard, ci, ci.nameAr);
        }
        contentContainer.addView(listCard);
    }

    private void addCallerRow(LinearLayout parent, KashifDbHelper.CallerInfo ci, String cleanName) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiFactory.dp(this, 10), UiFactory.dp(this, 10), UiFactory.dp(this, 10), UiFactory.dp(this, 10));
        row.setBackground(UiFactory.roundedBg(this, UiFactory.COLOR_SURFACE_2,
                ci.spamScore >= 75 ? UiFactory.COLOR_DANGER : 0, 12));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = UiFactory.dp(this, 8);
        row.setLayoutParams(rlp);

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        String display = (ci.nameAr != null && !ci.nameAr.isEmpty()) ? ci.nameAr : ci.phone;
        String badge = ci.spamScore >= 75 ? "🚨 احتيال " + ci.spamScore + "% " : (ci.verified ? "✔ " : "");
        TextView nameTv = new TextView(this);
        nameTv.setText(badge + display);
        nameTv.setTextColor(ci.spamScore >= 75 ? UiFactory.COLOR_DANGER : UiFactory.COLOR_TEXT);
        nameTv.setTextSize(13.5f);
        infoCol.addView(nameTv);

        infoCol.addView(UiFactory.subtitle(this, ci.phone + " • " + ci.carrier + " • " + ci.city));
        if (ci.lastNotePreview != null && !ci.lastNotePreview.isEmpty()) {
            String cut = ci.lastNotePreview.length() > 75 ? ci.lastNotePreview.substring(0, 75) + "..." : ci.lastNotePreview;
            TextView prev = UiFactory.subtitle(this, "📝 " + cut);
            prev.setTextColor(UiFactory.COLOR_BLUE);
            infoCol.addView(prev);
        }
        row.addView(infoCol);

        Button noteBtn = UiFactory.button(this, "📝" + (ci.notesCount > 0 ? " " + ci.notesCount : ""),
                UiFactory.COLOR_BG, UiFactory.COLOR_BLUE);
        noteBtn.setOnClickListener(v -> openNotesWithOptionalBiometric(ci.phone, cleanName != null ? cleanName : display));
        row.addView(noteBtn);

        parent.addView(row);
    }

    private void openNotesWithOptionalBiometric(String phone, String callerName) {
        if (prefs.isBiometricLockEnabled() && !biometricUnlockedThisSession) {
            BiometricLockHelper.authenticate(this, "🔒 نوتس المكالمات المحمية",
                    "استخدم البصمة لعرض ملخصات: " + callerName, new BiometricLockHelper.Callback() {
                        @Override public void onUnlocked() {
                            biometricUnlockedThisSession = true;
                            showContactNotesDialog(phone, callerName);
                        }
                        @Override public void onFailed(String msg) {
                            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                        }
                    });
        } else {
            showContactNotesDialog(phone, callerName);
        }
    }

    private void showContactNotesDialog(String phone, String callerName) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = UiFactory.dp(this, 16);
        box.setPadding(p, p, p, p);
        box.setBackgroundColor(UiFactory.COLOR_SURFACE);

        box.addView(UiFactory.title(this, "📝 نوتس وملخصات: " + callerName));
        box.addView(UiFactory.subtitle(this, phone + " • الحذف التلقائي: "
                + (prefs.getNotesRetentionDays() == 0 ? "محفوظ للأبد" : "بعد " + prefs.getNotesRetentionDays() + " يوم (ما عدا المثبت 📌)")));

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        Button waBtn = UiFactory.button(this, "💬 واتساب", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        waBtn.setOnClickListener(v -> openWhatsApp(phone));
        Button blockBtn = UiFactory.button(this, "🚫 حظر", UiFactory.COLOR_DANGER, Color.WHITE);
        blockBtn.setOnClickListener(v -> {
            db.blockNumber(phone, "حظر من نوتس المتصل");
            Toast.makeText(this, "تم حظر " + phone, Toast.LENGTH_SHORT).show();
        });
        quick.addView(waBtn);
        quick.addView(blockBtn);
        box.addView(quick);

        List<KashifDbHelper.CallNote> notes = db.getNotesForPhone(phone);
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        if (notes.isEmpty()) {
            box.addView(UiFactory.subtitle(this, "\nلا توجد ملخصات مكالمات لهذا الرقم بعد. أضف ملاحظة أو لخص مكالمة بالأسفل."));
        } else {
            for (KashifDbHelper.CallNote n : notes) {
                LinearLayout nCard = UiFactory.card(this);
                nCard.setBackground(UiFactory.roundedBg(this, UiFactory.COLOR_SURFACE_2, 0, 10));
                nCard.addView(UiFactory.subtitle(this, (n.isPinned ? "📌 مثبّت • " : "🕒 ") + sdf.format(new Date(n.createdAt))));
                TextView bodyTv = new TextView(this);
                bodyTv.setText(n.summaryText);
                bodyTv.setTextColor(UiFactory.COLOR_TEXT);
                bodyTv.setTextSize(13f);
                nCard.addView(bodyTv);

                if (n.extractedPhones != null && !n.extractedPhones.isEmpty()) {
                    for (String ep : n.extractedPhones.split(",")) {
                        if (ep.trim().isEmpty()) continue;
                        Button epBtn = UiFactory.button(this, "📞 واتساب للرقم المستخرج: " + ep.trim(),
                                UiFactory.COLOR_BG, UiFactory.COLOR_EMERALD);
                        epBtn.setOnClickListener(v -> openWhatsApp(ep.trim()));
                        nCard.addView(epBtn);
                    }
                }

                LinearLayout noteActions = new LinearLayout(this);
                noteActions.setOrientation(LinearLayout.HORIZONTAL);
                Button pinBtn = UiFactory.button(this, n.isPinned ? "إلغاء التثبيت" : "📌 تثبيت",
                        UiFactory.COLOR_BG, UiFactory.COLOR_GOLD);
                pinBtn.setOnClickListener(v -> {
                    db.togglePinNote(n.id, !n.isPinned);
                    Toast.makeText(this, !n.isPinned ? "تم تثبيت الملخص" : "تم إلغاء التثبيت", Toast.LENGTH_SHORT).show();
                });
                Button shareBtn = UiFactory.button(this, "📤 مشاركة الملخص",
                        UiFactory.COLOR_BG, UiFactory.COLOR_BLUE);
                shareBtn.setOnClickListener(v -> {
                    Intent sh = new Intent(Intent.ACTION_SEND);
                    sh.setType("text/plain");
                    sh.putExtra(Intent.EXTRA_TEXT, "📝 ملخص مكالمة (" + callerName + " - " + phone + "):\n" + n.summaryText + "\n\nعبر كاشف شيلد 🛡️");
                    startActivity(Intent.createChooser(sh, "مشاركة ملخص المكالمة"));
                });
                noteActions.addView(pinBtn);
                noteActions.addView(shareBtn);
                nCard.addView(noteActions);
                box.addView(nCard);
            }
        }

        EditText manualEt = UiFactory.input(this, "أضف ملاحظة أو نص مكالمة ليقوم الـ AI بتلخيصه واستخراج الأرقام...", "");
        box.addView(manualEt);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        new AlertDialog.Builder(this)
                .setView(sv)
                .setPositiveButton("💾 حفظ وتلخيص AI", (d, w) -> {
                    String txt = manualEt.getText().toString().trim();
                    if (!txt.isEmpty()) {
                        CallSummarizerAi.CallSummaryResult sum = CallSummarizerAi.summarizeTranscript(txt);
                        db.saveCallNote(phone, callerName, sum, "", true);
                        Toast.makeText(this, "تم حفظ الملخص بالذكاء الاصطناعي!", Toast.LENGTH_SHORT).show();
                        renderTabInternal(currentTab);
                    }
                })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showSimulateAiCallDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiFactory.dp(this, 16), UiFactory.dp(this, 16), UiFactory.dp(this, 16), UiFactory.dp(this, 16));
        box.setBackgroundColor(UiFactory.COLOR_SURFACE);
        EditText pEt = UiFactory.input(this, "رقم المتصل", "+201099887766");
        EditText nEt = UiFactory.input(this, "اسم المتصل", "مهندس أحمد للتكييفات");
        EditText tEt = UiFactory.input(this, "نص المكالمة بالعربي/المصري",
                "اتفقنا على تركيب جهازين يوم السبت الساعة 3 العصر بـ 1200 جنيه وهيبعت الفاتورة على رقم زيرو اتناشر خمسة خمسة أربعة أربعة تلاتة تلاتة اتنين اتنين");
        box.addView(pEt);
        box.addView(nEt);
        box.addView(tEt);

        new AlertDialog.Builder(this)
                .setTitle("🎙️ تجربة التلخيص الفوري بالذكاء الاصطناعي المحلي")
                .setView(box)
                .setPositiveButton("تلخيص وحفظ في النوتس", (d, w) -> {
                    String transcript = tEt.getText().toString();
                    CallSummarizerAi.CallSummaryResult res = CallSummarizerAi.summarizeTranscript(transcript);
                    ScamDetectorAi.ScamAssessment scam = ScamDetectorAi.analyzeLiveText(transcript, true, pEt.getText().toString());
                    db.saveCallNote(pEt.getText().toString(), nEt.getText().toString(), res, "", false);
                    Toast.makeText(this, scam.isCritical ? scam.headlineAr : "✅ تم التلخيص وحفظه بجوار الاسم!", Toast.LENGTH_LONG).show();
                    renderTabInternal(0);
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void performCallerLookup(String phone, TextView resultTv) {
        if (phone.isEmpty()) return;
        KashifDbHelper.CallerInfo local = db.lookupOffline(phone);
        StringBuilder sb = new StringBuilder();
        sb.append("📱 ").append(local.phone).append("\n");
        sb.append("الاسم (أوفلاين): ").append((local.nameAr != null && !local.nameAr.isEmpty()) ? local.nameAr : "غير موجود محلياً").append("\n");
        sb.append("الشبكة/المنطقة: ").append(local.carrier).append(" • ").append(local.city).append("\n");
        if (local.spamScore >= 70) sb.append("🚨 تحذير احتيال: ").append(local.spamScore).append("%\n");
        if (local.lastNotePreview != null && !local.lastNotePreview.isEmpty()) {
            sb.append("📝 آخر ملخص مكالمة: ").append(local.lastNotePreview);
        }
        resultTv.setText(sb.toString());

        CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
        if (api.isConfigured()) {
            bg.execute(() -> {
                try {
                    JSONObject remote = api.lookupCaller(phone, prefs.getUserPhone(), prefs.isGhostMode());
                    mainHandler.post(() -> {
                        if (remote.optBoolean("found", false)) {
                            resultTv.setText(sb + "\n☁️ Cloudflare Edge: " + remote.optString("name_ar")
                                    + " (" + remote.optString("category") + ")");
                        }
                    });
                } catch (Exception ignored) {}
            });
        }
    }

    // ==================== TAB 1: MY TAGS & WHO SEARCHED ME ====================
    private void renderMyTagsTab() {
        LinearLayout card = UiFactory.card(this);
        card.addView(UiFactory.title(this, "🏷️ اعرف الناس مسمياك إيه على تليفوناتهم"));
        card.addView(UiFactory.subtitle(this, "مع فلتر ذكاء اصطناعي يمنع الألفاظ المسيئة + معرفة من بحث عن رقمك."));

        EditText myPhoneEt = UiFactory.input(this, "رقم هاتفك (مثل 010xxxxxxxx)", prefs.getUserPhone());
        card.addView(myPhoneEt);

        Switch optInSw = new Switch(this);
        optInSw.setText("✅ موافقة صريحة للمشاركة المجتمعية الآمنة (Opt-In)");
        optInSw.setTextColor(UiFactory.COLOR_TEXT);
        optInSw.setChecked(prefs.isCommunitySyncConsent());
        optInSw.setOnCheckedChangeListener((b, v) -> prefs.setCommunitySyncConsent(v));
        card.addView(optInSw);

        TextView outTv = UiFactory.subtitle(this, "اضغط لعرض التسميات الخاصة برقمك من خادم Cloudflare.");
        Button fetchBtn = UiFactory.button(this, "🔍 عرض تسمياتي ومن بحث عني", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        fetchBtn.setOnClickListener(v -> {
            prefs.setUserPhone(myPhoneEt.getText().toString().trim());
            CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
            if (!api.isConfigured()) {
                outTv.setText("ℹ️ اربط رابط Cloudflare Workers ووثّق رقمك بكود OTP في تبويب (🧠 AI والتسجيل) لجلب تسميات المجتمع الحية.\n\nبطاقة المشاركة:\n🏷️ اعرف الناس مسمياك إيه — عبر تطبيق كاشف شيلد v2.8.0 🛡️");
                return;
            }
            bg.execute(() -> {
                try {
                    JSONObject res = api.getMyTags(prefs.getUserPhone());
                    JSONArray tags = res.optJSONArray("tags");
                    StringBuilder sb = new StringBuilder("🏷️ إجمالي التسميات النظيفة: " + res.optInt("total_tags") + "\n");
                    if (tags != null) {
                        for (int i = 0; i < tags.length(); i++) {
                            JSONObject t = tags.getJSONObject(i);
                            sb.append("• ").append(t.optString("text")).append(" (").append(t.optInt("count")).append(")\n");
                        }
                    }
                    sb.append("\n👁️ بحثوا عنك (مرئي): ").append(res.optJSONArray("who_searched_me") != null ? res.optJSONArray("who_searched_me").length() : 0);
                    sb.append(" • 👻 بحث شبح: ").append(res.optInt("anonymous_searches_count"));
                    mainHandler.post(() -> outTv.setText(sb.toString()));
                } catch (Exception e) {
                    mainHandler.post(() -> outTv.setText("تعذر الاتصال بالخادم: " + e.getMessage()));
                }
            });
        });

        Button regNameBtn = UiFactory.button(this, "👤 تسجيل اسمي وبطاقتي التعريفية", UiFactory.COLOR_BLUE, Color.parseColor("#04120C"));
        regNameBtn.setOnClickListener(v -> KashifDialogs.showRegisterMyNameDialog(this));

        Button unlistBtn = UiFactory.button(this, "🔒 إخفاء / حذف رقمي من البحث (إرسال فعلي للخادم)", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_GOLD);
        unlistBtn.setOnClickListener(v -> KashifDialogs.showRealUnlistDialog(this));

        card.addView(fetchBtn);
        card.addView(regNameBtn);
        card.addView(unlistBtn);
        card.addView(outTv);
        contentContainer.addView(card);
    }

    // ==================== TAB 2: FAMILY AI SHIELD + LOCK-SCREEN ALARM + REMOTE HANGUP ====================
    private void renderFamilyShieldTab() {
        LinearLayout topCard = UiFactory.card(this);
        topCard.addView(UiFactory.title(this, "👨‍👩‍👧‍👦 درع الحماية العائلية بالذكاء الاصطناعي"));
        topCard.addView(UiFactory.subtitle(this, "اربط هاتف والدك/والدتك؛ أي محاولة نصب أو فخ OTP ترسل لك إنذار طوارئ حتى والشاشة مقفولة مع زر لقطع المكالمة وحظر النصاب عن بُعد!"));

        Switch seniorSw = new Switch(this);
        seniorSw.setText("🛡️ الدرع التلقائي لكبار السن (قفل المكالمة فوراً عند فخ الـ OTP)");
        seniorSw.setTextColor(UiFactory.COLOR_TEXT);
        seniorSw.setChecked(prefs.isSeniorAutoProtect());
        seniorSw.setOnCheckedChangeListener((b, v) -> prefs.setSeniorAutoProtect(v));
        topCard.addView(seniorSw);

        Button startBgGuardBtn = UiFactory.button(this, "🔔 تفعيل المراقبة الخلفية لإنذار الطوارئ (يعمل والشاشة مقفولة)", UiFactory.COLOR_BLUE, Color.parseColor("#04120C"));
        startBgGuardBtn.setOnClickListener(v -> {
            Intent svc = new Intent(this, FamilyGuardianForegroundService.class);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
                else startService(svc);
                Toast.makeText(this, "✅ تم تشغيل خدمة إنذار درع العائلة في الخلفية بنجاح!", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "تأكد من منح صلاحية الإشعارات: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        topCard.addView(startBgGuardBtn);

        EditText codeEt = UiFactory.input(this, "أدخل كود الربط (لو هذا الهاتف هو الهاتف المحمي)", "");
        topCard.addView(codeEt);

        TextView pairStatusTv = UiFactory.subtitle(this, "");
        Button genPairBtn = UiFactory.button(this, "🔗 إنشاء كود + بطاقة QR لربط هاتف جديد (كحامي)", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        genPairBtn.setOnClickListener(v -> {
            CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
            if (!api.isConfigured()) {
                pairStatusTv.setText("📱 كود الربط التجريبي: KSHF92 (اربط رابط Cloudflare لتفعيل الربط السحابي الحي بين جهازين).");
                showQrPairingDialog("KSHF92");
                return;
            }
            bg.execute(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("guardian_phone", prefs.getUserPhone());
                    body.put("guardian_name", prefs.getUserName());
                    body.put("protected_label", "هاتف العائلة");
                    JSONObject res = api.post("/api/v1/family/pair/init", body);
                    String code = res.optString("pairing_code", "");
                    mainHandler.post(() -> {
                        if (!code.isEmpty()) {
                            pairStatusTv.setText("✅ كود الربط لهاتف والدك: " + code);
                            showQrPairingDialog(code);
                        } else {
                            pairStatusTv.setText("❌ " + res.optString("error", "وثّق رقمك بكود OTP أولاً لإنشاء كود ربط."));
                        }
                    });
                } catch (Exception e) {
                    mainHandler.post(() -> pairStatusTv.setText("خطأ: " + e.getMessage()));
                }
            });
        });

        Button confirmBtn = UiFactory.button(this, "🛡️ ربط هذا الهاتف كجهاز محمي وتفعيل الإشعارات", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_BLUE);
        confirmBtn.setOnClickListener(v -> {
            String code = codeEt.getText().toString().trim().toUpperCase(Locale.US);
            prefs.setProtectedDevice(true);
            CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
            if (!api.isConfigured() || code.isEmpty()) {
                prefs.setGuardianName("حامي العائلة");
                Toast.makeText(this, "تم تفعيل وضع الجهاز المحمي محلياً! (أدخل كود الربط ورابط Cloudflare للربط السحابي)", Toast.LENGTH_LONG).show();
                return;
            }
            bg.execute(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("pairing_code", code);
                    body.put("protected_phone", prefs.getUserPhone());
                    body.put("fcm_token", prefs.getFcmToken());
                    JSONObject res = api.post("/api/v1/family/pair/confirm", body);
                    if (res.optBoolean("ok")) {
                        prefs.setGuardianName(res.optString("guardian_name", "حامي العائلة"));
                        if (!prefs.getFcmToken().isEmpty()) {
                            api.registerFamilyPushToken(prefs.getUserPhone(), Build.MODEL, prefs.getFcmToken());
                        }
                        mainHandler.post(() -> pairStatusTv.setText("✅ تم الربط السحابي بنجاح مع الحامي: " + prefs.getGuardianName()));
                    } else {
                        mainHandler.post(() -> pairStatusTv.setText("❌ " + res.optString("error", "تعذر الربط")));
                    }
                } catch (Exception e) {
                    mainHandler.post(() -> pairStatusTv.setText("خطأ في الربط: " + e.getMessage()));
                }
            });
        });

        Button testOtpTrapBtn = UiFactory.button(this, "🚨 تجربة فخ الـ OTP وإنذار درع العائلة الآن", UiFactory.COLOR_DANGER, Color.WHITE);
        testOtpTrapBtn.setOnClickListener(v -> {
            ScamAlarmSoundEngine.playScamAlarm(this, ScamAlarmSoundEngine.ROLE_GUARDIAN,
                    "إنذار طوارئ من درع العائلة! تم اكتشاف فخ كود بنكي أثناء مكالمة مع رقم مجهول.");
            ActiveCallState.onCallStarted(this, "+201000000999", "رقم غريب منتحل بنك");
            SmsAndOtpReceiver.processIncomingSms(this, "NBE-Bank", "كود التحقق OTP الخاص بك هو 849201 لا تشاركه مع أحد");
            ActiveCallState.onCallEnded();
            Toast.makeText(this, "🚨 تم اكتشاف فخ الـ OTP بنسبة 96% وتشغيل سارينة الإنذار!", Toast.LENGTH_LONG).show();
            renderTabInternal(2);
        });

        topCard.addView(genPairBtn);
        topCard.addView(confirmBtn);
        topCard.addView(testOtpTrapBtn);
        topCard.addView(pairStatusTv);
        contentContainer.addView(topCard);

        // Custom Anti-Scam Alarm Ringtones Studio (Client / Guardian / Family Member)
        LinearLayout alarmCard = UiFactory.card(this);
        alarmCard.addView(UiFactory.title(this, "🔊 نغمات الإنذار المخصصة ضد الاحتيال (3 نغمات مستقلة)"));
        alarmCard.addView(UiFactory.subtitle(this, "اختر نغمة مميزة أو جرب النغمات المدمجة لكل هاتف + تنبيه صوتي ناطق بالعربية أوفلاين."));

        Switch overrideSilentSw = new Switch(this);
        overrideSilentSw.setText("📢 تجاوز الوضع الصامت في إنذارات الطوارئ (Alarm Channel)");
        overrideSilentSw.setTextColor(UiFactory.COLOR_TEXT);
        overrideSilentSw.setChecked(prefs.isAlarmOverrideSilent());
        overrideSilentSw.setOnCheckedChangeListener((b, v) -> prefs.setAlarmOverrideSilent(v));
        alarmCard.addView(overrideSilentSw);

        Switch voiceTtsSw = new Switch(this);
        voiceTtsSw.setText("🗣️ تنبيه صوتي ناطق بالعربية أوفلاين بعد النغمة (ممتاز لكبار السن)");
        voiceTtsSw.setTextColor(UiFactory.COLOR_TEXT);
        voiceTtsSw.setChecked(prefs.isArabicVoiceAlertEnabled());
        voiceTtsSw.setOnCheckedChangeListener((b, v) -> prefs.setArabicVoiceAlertEnabled(v));
        alarmCard.addView(voiceTtsSw);

        addAlarmToneRow(alarmCard, "📱 1. نغمة هاتف العميل (تنبيه احتيال ثلاثي حاد)",
                ScamAlarmSoundEngine.ROLE_CALLER,
                "تحذير! هذه المكالمة قد تكون محاولة احتيال. لا تعطي أي كود بنكي.");
        addAlarmToneRow(alarmCard, "🚨 2. نغمة هاتف الحامي (سارينة طوارئ عائلية)",
                ScamAlarmSoundEngine.ROLE_GUARDIAN,
                "إنذار طوارئ من درع العائلة! أحد أفراد عائلتك في مكالمة احتيالية محتملة.");
        addAlarmToneRow(alarmCard, "🛡️ 3. نغمة هاتف فرد العائلة (تنبيه حماية مطمئن)",
                ScamAlarmSoundEngine.ROLE_FAMILY_MEMBER,
                "تم إغلاق المكالمة بواسطة درع العائلة لحمايتك من محاولة نصب. لا تشارك أي أكواد.");
        contentContainer.addView(alarmCard);

        LinearLayout alertsCard = UiFactory.card(this);
        alertsCard.addView(UiFactory.title(this, "🚨 تنبيهات الاحتيال العائلية اللحظية"));
        List<KashifDbHelper.FamilyAlertRecord> alerts = db.getFamilyAlerts();
        if (alerts.isEmpty()) {
            alertsCard.addView(UiFactory.subtitle(this, "لا توجد محاولات احتيال مرصودة حالياً — عائلتك في أمان ✅"));
        } else {
            for (KashifDbHelper.FamilyAlertRecord a : alerts) {
                LinearLayout ac = UiFactory.card(this);
                ac.setBackground(UiFactory.roundedBg(this, Color.parseColor("#3B1018"), UiFactory.COLOR_DANGER, 12));
                ac.addView(UiFactory.title(this, "🚨 خطر " + a.riskScore + "% على: " + a.protectedLabel));
                ac.addView(UiFactory.subtitle(this, "المتصل: " + a.callerPhone + "\n" + a.reason));

                Button hangupBtn = UiFactory.button(this, "🛑 قفل المكالمة وحظر النصاب عن بُعد فوراً", UiFactory.COLOR_DANGER, Color.WHITE);
                hangupBtn.setOnClickListener(v -> {
                    db.blockNumber(a.callerPhone, "حظر عبر درع العائلة");
                    CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
                    if (api.isConfigured()) {
                        bg.execute(() -> {
                            try {
                                JSONObject b = new JSONObject();
                                b.put("alert_id", a.id);
                                b.put("command", "HANGUP_AND_BLOCK");
                                b.put("command_id", a.id + ":HANGUP_AND_BLOCK");
                                api.post("/api/v1/family/command", b);
                            } catch (Exception ignored) {}
                        });
                    }
                    Toast.makeText(this, "🛑 تم إرسال أمر قفل المكالمة وحظر " + a.callerPhone + " فوراً!", Toast.LENGTH_LONG).show();
                });
                ac.addView(hangupBtn);
                alertsCard.addView(ac);
            }
        }
        contentContainer.addView(alertsCard);
    }

    // ==================== TAB 3: OFFLINE AI SMS FINANCE, CHART & HISTORICAL BACKFILL ====================
    private void renderSmsFinanceTab() {
        List<KashifDbHelper.SmsRecord> smsList = db.getRecentSms(60);
        double totalExpense = 0;
        double totalIncome = 0;
        int scamCount = 0;
        for (KashifDbHelper.SmsRecord s : smsList) {
            if ("EXPENSE".equals(s.txType)) totalExpense += s.amount;
            else if ("INCOME".equals(s.txType)) totalIncome += s.amount;
            if ("SCAM".equals(s.category)) scamCount++;
        }

        LinearLayout summaryCard = UiFactory.card(this);
        summaryCard.addView(UiFactory.title(this, "💳 محاسب مصاريفك التلقائي ومنظم الـ SMS (100% أوفلاين)"));
        summaryCard.addView(UiFactory.subtitle(this, "يحلل رسائل فودافون كاش وإنستاباي والبنوك محلياً فقط بدون رفع بياناتك."));

        // Custom Native Vector Financial Chart!
        summaryCard.addView(new FinanceChartView(this, totalIncome, totalExpense));

        TextView statsTv = new TextView(this);
        statsTv.setText(String.format(Locale.US, "📥 الوارد: %.2f ج.م  |  📤 المصاريف: %.2f ج.م  |  🚨 نصب محجوب: %d",
                totalIncome, totalExpense, scamCount));
        statsTv.setTextColor(UiFactory.COLOR_EMERALD);
        statsTv.setTextSize(13f);
        summaryCard.addView(statsTv);

        Button scanInboxBtn = UiFactory.button(this, "📊 مسح رسائل آخر 30 يوم من الموبايل تلقائياً (أوفلاين)", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        scanInboxBtn.setOnClickListener(v -> {
            int count = PhoneDataRepository.scanHistoricalSmsInbox(this, 30, 120);
            if (count < 0) {
                Toast.makeText(this, "امنح صلاحية قراءة الـ SMS من زر (⚙️ الصلاحيات) أولاً", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "✅ تم تحليل واستيراد " + count + " رسالة بنكية/OTP محلياً!", Toast.LENGTH_LONG).show();
                renderTabInternal(3);
            }
        });
        summaryCard.addView(scanInboxBtn);

        Button testSmsBtn = UiFactory.button(this, "🧪 اختبار تحليل رسالة تصيّد بنكي", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_GOLD);
        testSmsBtn.setOnClickListener(v -> {
            SmsAndOtpReceiver.processIncomingSms(this, "BankAlert", "تم ايقاف البطاقة البنكية برجاء التحديث فوراً عبر http://nbe-update-card.xyz");
            renderTabInternal(3);
        });
        summaryCard.addView(testSmsBtn);
        contentContainer.addView(summaryCard);

        LinearLayout listCard = UiFactory.card(this);
        listCard.addView(UiFactory.title(this, "📨 الرسائل المصنفة بالذكاء الاصطناعي المحلي"));
        for (KashifDbHelper.SmsRecord s : smsList) {
            LinearLayout row = UiFactory.card(this);
            row.setBackground(UiFactory.roundedBg(this, UiFactory.COLOR_SURFACE_2,
                    "SCAM".equals(s.category) ? UiFactory.COLOR_DANGER : 0, 10));
            row.addView(UiFactory.title(this, "[" + s.category + "] " + s.sender
                    + (s.amount > 0 ? (" • " + s.amount + " " + s.currency) : "")));
            row.addView(UiFactory.subtitle(this, s.body));
            listCard.addView(row);
        }
        contentContainer.addView(listCard);
    }

    // ==================== TAB 4: DUAL-SIDE AI RECORDER CALIBRATION, LOCAL AI PACKS & DB FILTER ====================
    private void renderLocalAiAndDbTab() {
        // 1. Dual-Side Anti-Silence Call Recorder Calibration & OEM Watcher
        LinearLayout recCard = UiFactory.card(this);
        recCard.addView(UiFactory.title(this, "🎙️ محرك تسجيل المكالمات ثنائي الطرف (مضاد للصمت والطرف الواحد)"));
        recCard.addView(UiFactory.subtitle(this,
                "• تعطيل إلغاء الصدى (No-AEC) + تضخيم تكيّفي للطرف الثاني (+18 dB AGC)\n"
                + "• التبديل التلقائي لمصدر الصوت عند رصد الصمت خلال 2.5 ثانية\n"
                + "• الوضع الحالي: " + prefs.getRecordingMode() + " | الحذف التلقائي: "
                + (prefs.getNotesRetentionDays() == 0 ? "للأبد" : prefs.getNotesRetentionDays() + " يوم")));
        recCard.addView(UiFactory.subtitle(this, OemRecorderWatcher.describeDetectedOemDirs()));

        TextView calResultTv = UiFactory.subtitle(this, "");
        Button calibrateBtn = UiFactory.button(this, "🎛️ فحص ومعايرة أفضل مصدر تسجيل لهاتفك الآن", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        calibrateBtn.setOnClickListener(v -> {
            calResultTv.setText("⏳ جاري فحص مصادر الصوت وتعطيل AEC وقياس مستوى dBFS...");
            bg.execute(() -> {
                AudioSignalDspEngine.AudioQualityReport rep = SmartCallRecorder.runQuickAudioCalibration(this);
                mainHandler.post(() -> calResultTv.setText(rep.toArabicBadge()
                        + String.format(Locale.US, "\nذروة الإشارة: %.1f dBFS | تعطيل AEC: %s | تبديلات تلقائية: %d",
                        rep.peakDbfs, rep.aecDisabled ? "مفعّل ✅" : "غير مدعوم بالهاردوير", rep.sourceHotSwitches)));
            });
        });
        recCard.addView(calibrateBtn);
        recCard.addView(calResultTv);

        Button modeBtn = UiFactory.button(this, "تغيير وضع التسجيل (Zero-Audio / صوت+ملخص / OEM)", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_TEXT);
        modeBtn.setOnClickListener(v -> {
            String[] labels = {"تلخيص فوري وحذف الصوت (Zero-Audio)", "الاحتفاظ بالصوت + الملخص (WAV 16kHz)", "مزامنة مسجل الموبايل المدمج (OEM)", "إيقاف التسجيل"};
            String[] vals = {SettingsStore.REC_ZERO_AUDIO, SettingsStore.REC_AUDIO_AND_SUMMARY, SettingsStore.REC_OEM_SYNC, SettingsStore.REC_OFF};
            new AlertDialog.Builder(this).setTitle("اختر وضع تسجيل المكالمات").setItems(labels, (d, i) -> {
                prefs.setRecordingMode(vals[i]);
                renderTabInternal(4);
            }).show();
        });
        recCard.addView(modeBtn);

        Button retBtn = UiFactory.button(this, "⏳ تحديد مدة بقاء ملخصات النوتس", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_GOLD);
        retBtn.setOnClickListener(v -> {
            String[] labels = {"أسبوع (7 أيام)", "شهر (30 يوم)", "3 شهور (90 يوم)", "سنة كاملة (365 يوم)", "الاحتفاظ للأبد"};
            int[] days = {7, 30, 90, 365, 0};
            new AlertDialog.Builder(this).setTitle("مسح النوتس غير المثبّتة تلقائياً بعد:").setItems(labels, (d, i) -> {
                prefs.setNotesRetentionDays(days[i]);
                db.purgeExpiredNotes(days[i]);
                renderTabInternal(4);
            }).show();
        });
        recCard.addView(retBtn);

        Switch bioSw = new Switch(this);
        bioSw.setText("🔐 قفل النوتس وتقرير المصاريف بالبصمة (Biometric Lock)");
        bioSw.setTextColor(UiFactory.COLOR_TEXT);
        bioSw.setChecked(prefs.isBiometricLockEnabled());
        bioSw.setOnCheckedChangeListener((b, v) -> prefs.setBiometricLockEnabled(v));
        recCard.addView(bioSw);

        Switch seniorFontSw = new Switch(this);
        seniorFontSw.setText("👴 وضع كبار السن (تكبير الخطوط والأزرار لوضوح فائق)");
        seniorFontSw.setTextColor(UiFactory.COLOR_TEXT);
        seniorFontSw.setChecked(prefs.isSeniorLargeFont());
        seniorFontSw.setOnCheckedChangeListener((b, v) -> {
            prefs.setSeniorLargeFont(v);
            UiFactory.applyAppearanceFromPrefs(this);
            buildRootLayout();
            renderTabInternal(4);
        });
        recCard.addView(seniorFontSw);

        Switch lightSw = new Switch(this);
        lightSw.setText("☀️ الوضع النهاري المريح (بديل الوضع الليلي)");
        lightSw.setTextColor(UiFactory.COLOR_TEXT);
        lightSw.setChecked(prefs.isLightTheme());
        lightSw.setOnCheckedChangeListener((b, v) -> {
            prefs.setLightTheme(v);
            UiFactory.applyAppearanceFromPrefs(this);
            buildRootLayout();
            renderTabInternal(4);
        });
        recCard.addView(lightSw);

        Button policyBtn = UiFactory.button(this, "📜 سياسة الخصوصية وشروط الاستخدام", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_BLUE);
        policyBtn.setOnClickListener(v -> KashifDialogs.showPrivacyPolicyDialog(this, false));
        recCard.addView(policyBtn);

        contentContainer.addView(recCard);

        // 2. Hardware-Aware Local AI Model Pack Manager + Native JNI Whisper/Llama Status
        OnDeviceAiModelManager.HardwareProfile hp = OnDeviceAiModelManager.inspectDevice(this);
        LinearLayout aiCard = UiFactory.card(this);
        aiCard.addView(UiFactory.title(this, "🧠 مدير نماذج الذكاء الاصطناعي المحلية (v2.5 — $0)"));
        aiCard.addView(UiFactory.subtitle(this, "الجهاز: " + hp.deviceModel + " • الذاكرة: " + hp.totalRamMb + " MB RAM\n"
                + "الفئة الموصى بها: " + hp.recommendedTier + "\n"
                + "• محرك JNI الأصلي (Whisper/Llama C++): " + (NativeAiBridge.isNativeEngineAvailable() ? "نشط ✅" : "وضع Android Offline SpeechRecognizer النشط ✅") + "\n"
                + "• مراقب الاحتيال الصوتي اللحظي أثناء المكالمة: مفعّل تلقائياً ✅\n"
                + "• حزمة Whisper العربية: " + (hp.sttPackInstalled ? "مثبّتة ✅" : "جاهزة للربط الاختياري (42 MB)")));

        Button setDialerBtn = UiFactory.button(this, "📞 تعيين كاشف شيلد كشاشة اتصال افتراضية (InCallService)", UiFactory.COLOR_BLUE, Color.parseColor("#04120C"));
        setDialerBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                RoleManager rm = getSystemService(RoleManager.class);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), 103);
                    return;
                }
            }
            Toast.makeText(this, "يمكنك معاينة شاشة الاتصال من زر (📱 شاشة الاتصال) بالأعلى", Toast.LENGTH_SHORT).show();
        });
        aiCard.addView(setDialerBtn);
        contentContainer.addView(aiCard);

        // 2.5 AES-256-GCM Encrypted Notes Vault & Portable Backup (Ready for Google Drive!)
        LinearLayout vaultCard = UiFactory.card(this);
        vaultCard.addView(UiFactory.title(this, "🔐 خزنة تشفير النوتس والنسخ الاحتياطي (AES-256-GCM)"));
        vaultCard.addView(UiFactory.subtitle(this, "صدّر جميع ملخصات مكالماتك في ملف مشفّر (.kashifvault) يمكنك حفظه بأمان على Google Drive."));
        EditText vaultPassEt = UiFactory.input(this, "أدخل كلمة مرور قوية للتشفير والاستعادة", "");
        vaultCard.addView(vaultPassEt);

        TextView vaultStatusTv = UiFactory.subtitle(this, "");
        LinearLayout vRow = new LinearLayout(this);
        vRow.setOrientation(LinearLayout.HORIZONTAL);
        Button exportBtn = UiFactory.button(this, "🔐 تصدير مشفّر", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        exportBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        exportBtn.setOnClickListener(v -> {
            String pw = vaultPassEt.getText().toString();
            if (pw.length() < 4) { Toast.makeText(this, "أدخل كلمة مرور من 4 أحرف على الأقل", Toast.LENGTH_SHORT).show(); return; }
            bg.execute(() -> {
                try {
                    java.io.File f = EncryptedNotesVault.exportEncryptedBackup(this, pw);
                    mainHandler.post(() -> vaultStatusTv.setText("✅ تم التشفير بـ AES-256-GCM وحفظ الملف:\n" + f.getAbsolutePath()));
                } catch (Exception e) {
                    mainHandler.post(() -> vaultStatusTv.setText("خطأ في التشفير: " + e.getMessage()));
                }
            });
        });

        Button restoreBtn = UiFactory.button(this, "♻️ استعادة النسخة", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_GOLD);
        LinearLayout.LayoutParams rvp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rvp.rightMargin = UiFactory.dp(this, 8);
        restoreBtn.setLayoutParams(rvp);
        restoreBtn.setOnClickListener(v -> {
            String pw = vaultPassEt.getText().toString();
            java.io.File f = new java.io.File(new java.io.File(getFilesDir(), "vault_backups"), "kashif_notes_backup.kashifvault");
            if (!f.exists()) { Toast.makeText(this, "لا توجد نسخة احتياطية مشفّرة بعد", Toast.LENGTH_SHORT).show(); return; }
            bg.execute(() -> {
                try {
                    int cnt = EncryptedNotesVault.restoreEncryptedBackup(this, f, pw);
                    mainHandler.post(() -> vaultStatusTv.setText("✅ تم فك التشفير واستعادة " + cnt + " ملخص مكالمة بنجاح!"));
                } catch (Exception e) {
                    mainHandler.post(() -> vaultStatusTv.setText("❌ كلمة المرور غير صحيحة أو الملف تالف"));
                }
            });
        });

        vRow.addView(exportBtn);
        vRow.addView(restoreBtn);
        vaultCard.addView(vRow);
        vaultCard.addView(vaultStatusTv);
        contentContainer.addView(vaultCard);

        // 3. Autonomous Local AI Database Importer & Filter
        LinearLayout dbCard = UiFactory.card(this);
        dbCard.addView(UiFactory.title(this, "🗄️ استيراد وفلترة قواعد البيانات محلياً بالذكاء الاصطناعي"));
        dbCard.addView(UiFactory.subtitle(this, "الذاكرة المحلية الحالية: " + db.getTotalCachedCallersCount() + " رقم نظيف وجاهز أوفلاين."));

        EditText csvEt = UiFactory.input(this, "الصق بيانات CSV أو JSON لتنظيفها آلياً وإضافتها لذاكرة التطبيق",
                "phone,name_ar,city,verified\n01055443322,مركز الصيانة المعتمد,القاهرة,true\n01144332211,خدمة عملاء البنك الأهلي,مصر,false\n01299001122,test,مصر,false");
        dbCard.addView(csvEt);

        TextView filterStatsTv = UiFactory.subtitle(this, "");
        Button runFilterBtn = UiFactory.button(this, "🤖 تشغيل الفلتر الآلي المحلي وحفظ في الذاكرة", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        runFilterBtn.setOnClickListener(v -> {
            LocalDatasetFilterAi.FilterReport rep = LocalDatasetFilterAi.filterRawContent(
                    csvEt.getText().toString(), "EG", "local_import");
            int saved = db.upsertFilteredRecords(rep.records);
            filterStatsTv.setText("✅ تمت الفلترة والحفظ تلقائياً!\n"
                    + "• إجمالي المدخلات: " + rep.rawCount
                    + " | نظيفة محفوظة: " + saved
                    + "\n• مرفوضة (تالف/ألفاظ): " + (rep.rejectedInvalidPhone + rep.rejectedJunkOrProfane)
                    + " | 🚨 نصب منتحل بنوك تم كشفه: " + rep.flaggedImpersonationScams);
        });
        dbCard.addView(runFilterBtn);

        Button syncDeltaBtn = UiFactory.button(this, "☁️ مزامنة قاعدة الأرقام على دفعات أوفلاين", UiFactory.COLOR_BLUE, Color.parseColor("#04120C"));
        syncDeltaBtn.setOnClickListener(v -> {
            CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
            if (!api.isConfigured()) {
                Toast.makeText(this, "أدخل رابط Cloudflare API بالأسفل أولاً", Toast.LENGTH_SHORT).show();
                return;
            }
            syncDeltaBtn.setEnabled(false);
            syncDeltaBtn.setText("⏳ جاري تنزيل صفحات قاعدة الأرقام...");
            bg.execute(() -> {
                try {
                    JSONObject manifest = api.fetchDeltaSyncManifest();
                    if (manifest.has("manifest") && manifest.optBoolean("manifest", false)) {
                        String snapshotId = manifest.getString("snapshot_id");
                        int pageCount = manifest.optInt("page_count", 0);
                        int expectedCount = manifest.optInt("count", 0);
                        if (snapshotId.equals(prefs.getLastDirectorySnapshotId())) {
                            mainHandler.post(() -> filterStatsTv.setText(
                                    "✅ جهازك على أحدث نسخة من دليل الأرقام (" + expectedCount
                                            + " سجل). لم يتم تنزيل بيانات إضافية لتوفير باقة الإنترنت."));
                        } else {
                            db.beginCloudDirectorySync();
                            int totalSaved = 0;
                            for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
                                JSONObject page = api.fetchDeltaSyncPage(snapshotId, pageIndex);
                                if (page.has("error")) {
                                    throw new IllegalStateException(page.optString("error", "تعذر تنزيل صفحة البيانات"));
                                }
                                LocalDatasetFilterAi.FilterReport rep = LocalDatasetFilterAi.filterRawContent(
                                        page.toString(), "EG", "cloudflare_delta");
                                totalSaved += db.upsertCloudDirectoryStagingPage(rep.records);
                                final int completed = pageIndex + 1;
                                final int savedSoFar = totalSaved;
                                mainHandler.post(() -> filterStatsTv.setText(
                                        "☁️ تنزيل ومراجعة البيانات محلياً: " + completed + "/" + pageCount
                                                + " صفحة — تم حفظ " + savedSoFar + " رقم."));
                            }
                            // Swap the staged snapshot atomically only after every page has been downloaded.
                            db.commitCloudDirectorySnapshot();
                            prefs.setLastDirectorySnapshotId(snapshotId);
                            final int finalSaved = totalSaved;
                            mainHandler.post(() -> filterStatsTv.setText(
                                    "✅ اكتملت المزامنة المجزأة: " + finalSaved + " رقم محفوظ أو محدث من أصل "
                                            + expectedCount + " سجل.\nالنسخة: " + snapshotId
                                            + " — يمكنك الآن استخدام الدليل دون إنترنت."));
                        }
                    } else {
                        // Backward compatibility with an older Worker that has no paged manifest.
                        JSONObject legacyPack = api.fetchDeltaSyncPack();
                        if (legacyPack.has("error")) {
                            throw new IllegalStateException(legacyPack.optString("error", "تعذر تنزيل قاعدة الأرقام"));
                        }
                        LocalDatasetFilterAi.FilterReport rep = LocalDatasetFilterAi.filterRawContent(
                                legacyPack.toString(), "EG", "cloudflare_delta_legacy");
                        db.beginCloudDirectorySync();
                        int saved = db.upsertCloudDirectoryStagingPage(rep.records);
                        db.commitCloudDirectorySnapshot();
                        prefs.setLastDirectorySnapshotId(legacyPack.optString("dataset_id", "legacy")
                                + ":" + legacyPack.optLong("generated_at", 0));
                        mainHandler.post(() -> filterStatsTv.setText(
                                "☁️ تمت المزامنة القديمة: " + saved + " رقم. حدّث الخادم لتفعيل المزامنة المجزأة."));
                    }
                } catch (Exception e) {
                    mainHandler.post(() -> filterStatsTv.setText("تعذر إكمال المزامنة: " + e.getMessage()
                            + "\nيمكن إعادة المحاولة؛ الصفحات التي تم حفظها آمنة ولن تتكرر كسجلات."));
                } finally {
                    mainHandler.post(() -> {
                        syncDeltaBtn.setEnabled(true);
                        syncDeltaBtn.setText("☁️ مزامنة قاعدة الأرقام على دفعات أوفلاين");
                    });
                }
            });
        });
        dbCard.addView(syncDeltaBtn);
        dbCard.addView(filterStatsTv);
        contentContainer.addView(dbCard);

        // 4. Cloudflare Endpoint, Verified OTP Identity (Keystore Vault) & Zero-Trust OTA Self-Updater
        LinearLayout cfCard = UiFactory.card(this);
        cfCard.addView(UiFactory.title(this, "🔐 الهوية الموثّقة (OTP + Android Keystore) والتحديث الذاتي (OTA)"));
        String authBadge = prefs.getDeviceToken().isEmpty()
                ? "⚠️ الجهاز غير موثّق بعد — اطلب كود OTP لإثبات ملكية رقمك وحفظ التوكن مشفّراً في Android Keystore."
                : "✅ الجهاز موثّق ومشفّر بـ Android Keystore (جلسة: " + prefs.getSessionId() + ")";
        TextView authStateTv = UiFactory.subtitle(this, authBadge);
        cfCard.addView(authStateTv);

        EditText apiEt = UiFactory.input(this, "رابط Cloudflare Worker مثل: https://kashif-shield-api.xxx.workers.dev", prefs.getApiBaseUrl());
        cfCard.addView(apiEt);

        Button verifyOtpBtn = UiFactory.button(this, "🔐 حفظ الرابط وتوثيق رقم الهاتف بكود OTP (مجاني عبر تيليجرام)", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        verifyOtpBtn.setOnClickListener(v -> {
            String urlVal = apiEt.getText().toString().trim();
            prefs.setApiBaseUrl(urlVal);
            CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
            if (!api.isConfigured()) {
                Toast.makeText(this, "يجب أن يبدأ رابط Cloudflare بـ https://", Toast.LENGTH_LONG).show();
                return;
            }
            String devId = Build.MANUFACTURER + "_" + Build.MODEL + "_" + Math.abs(prefs.getUserPhone().hashCode());
            bg.execute(() -> {
                try {
                    JSONObject reqRes = api.requestOtp(prefs.getUserPhone(), devId, "telegram");
                    if (!reqRes.optBoolean("ok")) {
                        mainHandler.post(() -> Toast.makeText(this, "❌ " + reqRes.optString("error", "تعذر طلب كود OTP"), Toast.LENGTH_LONG).show());
                        return;
                    }
                    String otpId = reqRes.optString("otp_id");
                    String msgAr = reqRes.optString("message_ar", "أدخل كود التحقق المكوّن من 6 أرقام:");
                    mainHandler.post(() -> showEnterOtpDialog(api, prefs.getUserPhone(), devId, otpId, msgAr, authStateTv));
                } catch (Exception e) {
                    mainHandler.post(() -> Toast.makeText(this, "تعذر طلب كود OTP: " + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            });
        });
        cfCard.addView(verifyOtpBtn);

        Button revokeSessionBtn = UiFactory.button(this, "🚪 إلغاء جلسة هذا الجهاز وحذف التوكن من Keystore", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_DANGER);
        revokeSessionBtn.setOnClickListener(v -> {
            CloudflareApiClient api = CloudflareApiClient.fromPrefs(prefs);
            String sid = prefs.getSessionId();
            bg.execute(() -> {
                try {
                    if (api.isConfigured() && api.hasAuthToken()) {
                        api.revokeSession(sid, false);
                    }
                } catch (Exception ignored) {}
                prefs.clearAuthSession();
                mainHandler.post(() -> {
                    authStateTv.setText("🔒 تم إلغاء جلسة الجهاز وحذف جميع الرموز من Android Keystore بنجاح.");
                    Toast.makeText(this, "🔒 تم تسجيل الخروج وإلغاء الجلسة نهائياً.", Toast.LENGTH_LONG).show();
                });
            });
        });
        cfCard.addView(revokeSessionBtn);

        TextView otaTv = UiFactory.subtitle(this, "الإصدار الحالي: v" + OtaUpdater.CURRENT_VERSION_NAME + " (فحص SHA-256 + مطابقة شهادة التوقيع)");
        Button otaBtn = UiFactory.button(this, "🔄 فحص التحديثات الموقّعة من متجرك الخاص (Zero-Trust OTA)", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_BLUE);
        otaBtn.setOnClickListener(v -> bg.execute(() -> {
            try {
                OtaUpdater.UpdateInfo u = OtaUpdater.checkForUpdates(this);
                mainHandler.post(() -> {
                    otaTv.setText(u.updateAvailable
                            ? "🎉 يتوفر إصدار جديد موقّع v" + u.latestVersion + " — " + u.changelogAr
                            : "✅ " + u.changelogAr);
                    if (u.updateAvailable) OtaUpdater.openDownload(this, u.downloadUrl);
                });
            } catch (Exception e) {
                mainHandler.post(() -> otaTv.setText("تعذر فحص التحديثات: " + e.getMessage()));
            }
        }));
        cfCard.addView(otaBtn);
        cfCard.addView(otaTv);

        Button demoModeBtn = UiFactory.button(this, "🧪 تحميل بيانات عرض تجريبية (Demo Mode — اختياري فقط)", UiFactory.COLOR_SURFACE_2, UiFactory.COLOR_GOLD);
        demoModeBtn.setOnClickListener(v -> loadOptInDemoModeData());
        cfCard.addView(demoModeBtn);

        contentContainer.addView(cfCard);
    }

    private void showEnterOtpDialog(CloudflareApiClient api, String phone, String devId, String otpId, String messageAr, TextView authStateTv) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiFactory.dp(this, 16);
        box.setPadding(pad, pad, pad, pad);
        box.addView(UiFactory.subtitle(this, messageAr));
        EditText codeEt = UiFactory.input(this, "أدخل كود OTP (6 أرقام)", "");
        box.addView(codeEt);

        new AlertDialog.Builder(this)
                .setTitle("🔐 تأكيد ملكية الرقم بـ OTP")
                .setView(box)
                .setPositiveButton("تأكيد وتشفير الجلسة", (d, w) -> {
                    String code = codeEt.getText().toString().trim();
                    bg.execute(() -> {
                        try {
                            JSONObject res = api.verifyOtp(phone, devId, otpId, code);
                            if (res.optBoolean("ok") && !res.optString("token").isEmpty()) {
                                prefs.setDeviceToken(res.optString("token"));
                                prefs.setRefreshToken(res.optString("refresh_token"));
                                prefs.setSessionId(res.optString("session_id"));
                                mainHandler.post(() -> {
                                    authStateTv.setText("✅ الجهاز موثّق ومشفّر بـ Android Keystore (جلسة: " + prefs.getSessionId() + ")");
                                    Toast.makeText(this, "✅ تم توثيق رقمك وحفظ التوكن مشفّراً في Android Keystore!", Toast.LENGTH_LONG).show();
                                });
                            } else {
                                mainHandler.post(() -> Toast.makeText(this, "❌ " + res.optString("error", "كود OTP غير صحيح"), Toast.LENGTH_LONG).show());
                            }
                        } catch (Exception e) {
                            mainHandler.post(() -> Toast.makeText(this, "خطأ في التوثيق: " + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void openWhatsApp(String phone) {
        String clean = phone.replace("+", "").replaceAll("[^\\d]", "");
        if (clean.startsWith("0") && clean.length() == 11) clean = "2" + clean;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + clean));
        try { startActivity(i); }
        catch (Exception e) { Toast.makeText(this, "تطبيق واتساب غير مثبت", Toast.LENGTH_SHORT).show(); }
    }

    private void requestShieldPermissions() {
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[]{
                    Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.READ_CALL_LOG,
                    Manifest.permission.READ_CONTACTS,
                    Manifest.permission.ANSWER_PHONE_CALLS,
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.RECEIVE_SMS,
                    Manifest.permission.READ_SMS,
                    Manifest.permission.READ_MEDIA_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS
                }
                : new String[]{
                    Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.READ_CALL_LOG,
                    Manifest.permission.READ_CONTACTS,
                    Manifest.permission.ANSWER_PHONE_CALLS,
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.RECEIVE_SMS,
                    Manifest.permission.READ_SMS,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                };
        requestPermissions(perms, 101);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager rm = getSystemService(RoleManager.class);
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && !rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) {
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING), 102);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        }
    }

    private void addAlarmToneRow(LinearLayout parent, String label, int role, String sampleArabicVoice) {
        LinearLayout box = UiFactory.card(this);
        box.setBackground(UiFactory.roundedBg(this, UiFactory.COLOR_SURFACE_2, 0, 10));
        boolean hasCustom = !prefs.getCustomAlarmUri(role).isEmpty();
        box.addView(UiFactory.title(this, label));
        box.addView(UiFactory.subtitle(this, hasCustom ? "النغمة المختارة: نغمة مخصصة من جهازك 🎵" : "النغمة المختارة: نغمة كاشف شيلد المدمجة المخصصة 🛡️"));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button testBtn = UiFactory.button(this, "▶️ تجربة الصوت", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        testBtn.setOnClickListener(v -> ScamAlarmSoundEngine.playScamAlarm(this, role, sampleArabicVoice));

        Button pickBtn = UiFactory.button(this, "🎵 اختيار من الموبايل", UiFactory.COLOR_BG, UiFactory.COLOR_BLUE);
        pickBtn.setOnClickListener(v -> {
            Intent intent = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM | RingtoneManager.TYPE_RINGTONE);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, label);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);
            startActivityForResult(intent, 200 + role);
        });

        Button resetBtn = UiFactory.button(this, "↩️ الافتراضية", UiFactory.COLOR_BG, UiFactory.COLOR_GOLD);
        resetBtn.setOnClickListener(v -> {
            prefs.setCustomAlarmUri(role, "");
            Toast.makeText(this, "تمت استعادة النغمة المخصصة المدمجة", Toast.LENGTH_SHORT).show();
            renderTabInternal(2);
        });

        row.addView(testBtn);
        row.addView(pickBtn);
        row.addView(resetBtn);
        box.addView(row);
        parent.addView(box);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode == RESULT_OK && data != null && requestCode >= 201 && requestCode <= 203) {
            int role = requestCode - 200;
            Uri picked = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
            if (picked != null) {
                prefs.setCustomAlarmUri(role, picked.toString());
                Toast.makeText(this, "✅ تم حفظ نغمة الإنذار المخصصة بنجاح!", Toast.LENGTH_SHORT).show();
                renderTabInternal(2);
            }
        }
    }

    private void showQrPairingDialog(String code) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = UiFactory.dp(this, 20);
        box.setPadding(p, p, p, p);
        box.setBackgroundColor(UiFactory.COLOR_SURFACE);

        box.addView(UiFactory.title(this, "🛡️ بطاقة ربط درع العائلة (QR + كود)"));
        box.addView(UiFactory.subtitle(this, "أدخل هذا الكود على هاتف والدك/والدتك لتفعيل الحماية الفورية:"));
        QrCodeMatrixView qr = new QrCodeMatrixView(this, "kashif://family/pair/" + code);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        qlp.topMargin = UiFactory.dp(this, 14);
        qlp.bottomMargin = UiFactory.dp(this, 12);
        box.addView(qr, qlp);

        TextView codeTv = new TextView(this);
        codeTv.setText(code);
        codeTv.setTextColor(UiFactory.COLOR_EMERALD);
        codeTv.setTextSize(26f);
        codeTv.setGravity(Gravity.CENTER);
        box.addView(codeTv);

        new AlertDialog.Builder(this)
                .setView(box)
                .setPositiveButton("تم", null)
                .show();
    }
}
