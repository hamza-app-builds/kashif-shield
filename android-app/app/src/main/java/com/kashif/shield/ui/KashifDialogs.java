package com.kashif.shield.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.kashif.shield.data.CloudflareApiClient;
import com.kashif.shield.data.KashifDbHelper;
import com.kashif.shield.data.SettingsStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Kashif Shield v2.6.0 Modular Dialogs:
 *  - Guided Arabic Step-by-Step Permissions Wizard
 *  - Arabic Privacy Policy & Terms of Use Screen
 *  - Register My Name / Self-Profile Dialog (real API)
 *  - Report Scam / Spam Dialog (real API + local auto-block)
 *  - Add My Business for Admin Moderation Dialog (real API)
 *  - Real Unlist / Hide My Number Dialog (real POST /api/v1/privacy/unlist!)
 *  - Name / City / Category Directory Search Dialog (Offline + Cloud)
 *  - Viral Share App & Telegram Bot helper
 */
public class KashifDialogs {

    private static final ExecutorService BG = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static boolean hasPerm(Activity act, String perm) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || act.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 1) Guided Step-by-Step Arabic Permissions Wizard (explains every permission transparently!).
     */
    public static void showGuidedPermissionsWizard(Activity act) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = UiFactory.dp(act, 16);
        box.setPadding(p, p, p, p);
        box.setBackgroundColor(UiFactory.COLOR_SURFACE);

        box.addView(UiFactory.title(act, "⚙️ معالج الصلاحيات التدريجي — لماذا نطلب كل صلاحية؟"));
        box.addView(UiFactory.subtitle(act, "تتحكم بالكامل في كل صلاحية على حدة، ولا تُرفع مكالماتك أو رسائلك لأي خادم.\n"));

        // Step 1: Call ID & Blocking
        boolean pCall = hasPerm(act, Manifest.permission.READ_PHONE_STATE) && hasPerm(act, Manifest.permission.READ_CALL_LOG);
        addPermStep(act, box, "1️⃣ كشف المتصل وسجل المكالمات والحظر " + (pCall ? "✅" : "❌"),
                "لإظهار هوية المتصل، ربط أيقونة النوتس 📝 بسجل مكالماتك، وتنفيذ قفل مكالمة النصاب في درع العائلة.",
                () -> {
                    act.requestPermissions(new String[]{
                            Manifest.permission.READ_PHONE_STATE,
                            Manifest.permission.READ_CALL_LOG,
                            Manifest.permission.READ_CONTACTS,
                            Manifest.permission.ANSWER_PHONE_CALLS
                    }, 301);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        RoleManager rm = act.getSystemService(RoleManager.class);
                        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && !rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) {
                            act.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING), 102);
                        }
                    }
                });

        // Step 2: Floating Caller ID Overlay
        boolean pOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(act);
        addPermStep(act, box, "2️⃣ إظهار بطاقة المتصل والتحذير الأحمر فوق المكالمة " + (pOverlay ? "✅" : "❌"),
                "لإظهار اسم المتصل وآخر ملخص مكالمة وتحذير الاحتيال الأحمر أثناء رنين الهاتف.",
                () -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        act.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + act.getPackageName())));
                    }
                });

        // Step 3: SMS OTP Trap & Offline Finance
        boolean pSms = hasPerm(act, Manifest.permission.RECEIVE_SMS) && hasPerm(act, Manifest.permission.READ_SMS);
        addPermStep(act, box, "3️⃣ فخ الـ OTP ومحاسب رسائل البنوك (أوفلاين 100%) " + (pSms ? "✅" : "❌"),
                "لرصد وصول أكواد OTP أثناء المكالمات الغريبة وحساب مصاريف فودافون كاش وإنستاباي محلياً فقط.",
                () -> act.requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS}, 302));

        // Step 4: Dual-Side AI Call Recording
        boolean pAudio = hasPerm(act, Manifest.permission.RECORD_AUDIO);
        addPermStep(act, box, "4️⃣ التسجيل الذكي ثنائي الطرف وكشف الاحتيال الصوتي " + (pAudio ? "✅" : "❌"),
                "لتسجيل وتلخيص مكالماتك محلياً وحماية كبار السن من النصب الصوتي — تُحفظ على جهازك فقط.",
                () -> {
                    String[] perms = Build.VERSION.SDK_INT >= 33
                            ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_MEDIA_AUDIO}
                            : new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_EXTERNAL_STORAGE};
                    act.requestPermissions(perms, 303);
                });

        // Step 5: Notifications for Family Shield Emergency Siren
        boolean pNotif = Build.VERSION.SDK_INT < 33 || hasPerm(act, Manifest.permission.POST_NOTIFICATIONS);
        addPermStep(act, box, "5️⃣ إشعارات وسارينة طوارئ درع العائلة " + (pNotif ? "✅" : "❌"),
                "لوصول إنذار الطوارئ وزر قطع المكالمة عن بُعد حتى عندما تكون الشاشة مقفولة.",
                () -> {
                    if (Build.VERSION.SDK_INT >= 33) {
                        act.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 304);
                    }
                });

        ScrollView sv = new ScrollView(act);
        sv.addView(box);
        new AlertDialog.Builder(act).setView(sv).setPositiveButton("إغلاق", null).show();
    }

    private static void addPermStep(Activity act, LinearLayout parent, String title, String desc, Runnable action) {
        LinearLayout c = UiFactory.card(act);
        c.setBackground(UiFactory.roundedBg(act, UiFactory.COLOR_SURFACE_2, 0, 10));
        c.addView(UiFactory.title(act, title));
        c.addView(UiFactory.subtitle(act, desc));
        Button b = UiFactory.button(act, "تفعيل هذه الصلاحية", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        b.setOnClickListener(v -> action.run());
        c.addView(b);
        parent.addView(c);
    }

    /**
     * 2) Clear In-App Arabic Privacy Policy & Terms of Use (Egyptian Data Law 151/2020 & GDPR aligned).
     */
    public static void showPrivacyPolicyDialog(Activity act, boolean requireAccept) {
        SettingsStore prefs = new SettingsStore(act);
        String policy = "🛡️ سياسة الخصوصية وشروط الاستخدام — كاشف شيلد v2.6.0\n\n"
                + "1. المعالجة المحلية 100%: جميع تسجيلات المكالمات، ملخصات النوتس، رسائل الـ SMS، وتقارير المصاريف تُعالج وتُحفظ على هاتفك فقط ولا تُرفع أبداً لخوادمنا.\n\n"
                + "2. المشاركة المجتمعية الطوعية (Opt-In): لا تتم مشاركة أي تسميات جهات اتصال إلا بموافقتك الصريحة، مع فلتر ذكاء اصطناعي يمنع الألفاظ المسيئة.\n\n"
                + "3. حق الإخفاء والحذف (قانون حماية البيانات المصري 151 لسنة 2020): يمكنك إخفاء رقمك فوراً من نتائج البحث في أي وقت عبر زر (إخفاء رقمي) داخل التطبيق أو بوت تيليجرام.\n\n"
                + "4. شفافية درع العائلة: ربط هواتف العائلة يتم بموافقة صريحة وبشارة ظاهرة للحماية من الاحتيال فقط وليس للتجسس على المكالمات العادية.\n\n"
                + "5. مسؤولية تسجيل المكالمات: تفعيل التسجيل اختياري بالكامل، ويتحمل المستخدم مسؤولية الالتزام بالقوانين المحلية في بلده عند استخدام التسجيلات.";

        AlertDialog.Builder builder = new AlertDialog.Builder(act)
                .setTitle("📜 سياسة الخصوصية وشروط الاستخدام")
                .setMessage(policy)
                .setPositiveButton("أوافق وأفهم", (d, w) -> prefs.setPrivacyAccepted(true));
        if (!requireAccept) builder.setNegativeButton("إغلاق", null);
        else builder.setCancelable(false);
        builder.show();
    }

    /**
     * 3) Register My Name / Self-Profile Screen (POST /api/v1/profile/update).
     */
    public static void showRegisterMyNameDialog(Activity act) {
        SettingsStore prefs = new SettingsStore(act);
        LinearLayout box = baseDialogLayout(act, "👤 تسجيل اسمي وبطاقتي التعريفية");
        EditText phoneEt = UiFactory.input(act, "رقم هاتفك", prefs.getUserPhone());
        EditText nameEt = UiFactory.input(act, "اسمك الصحيح الظاهر للناس", prefs.getUserName());
        EditText cityEt = UiFactory.input(act, "المدينة / المحافظة", "القاهرة");
        EditText emailEt = UiFactory.input(act, "الإيميل (اختياري)", "");
        EditText webEt = UiFactory.input(act, "رابط الموقع أو السوشيال (اختياري)", "");
        box.addView(phoneEt); box.addView(nameEt); box.addView(cityEt); box.addView(emailEt); box.addView(webEt);

        new AlertDialog.Builder(act)
                .setView(wrapScroll(act, box))
                .setPositiveButton("💾 حفظ وتسجيل على الخادم", (d, w) -> {
                    String phone = phoneEt.getText().toString().trim();
                    String name = nameEt.getText().toString().trim();
                    prefs.setUserPhone(phone);
                    prefs.setUserName(name);
                    CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
                    if (!api.isConfigured()) {
                        Toast.makeText(act, "تم الحفظ محلياً (اربط Cloudflare لمزامنته عالمياً)", Toast.LENGTH_LONG).show();
                        return;
                    }
                    BG.execute(() -> {
                        try {
                            JSONObject res = api.updateMyProfile(phone, name, cityEt.getText().toString(), "personal", webEt.getText().toString(), emailEt.getText().toString());
                            MAIN.post(() -> Toast.makeText(act, res.optBoolean("ok") ? "✅ تم تسجيل اسمك رسمياً على الخادم!" : "❌ " + res.optString("error"), Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            MAIN.post(() -> Toast.makeText(act, "خطأ اتصال: " + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("إلغاء", null).show();
    }

    /**
     * 4) Report Scam / Spam Screen (POST /api/v1/tags/report + immediate local block).
     */
    public static void showReportScamDialog(Activity act) {
        SettingsStore prefs = new SettingsStore(act);
        LinearLayout box = baseDialogLayout(act, "🚨 الإبلاغ عن رقم نصب أو إزعاج");
        EditText phoneEt = UiFactory.input(act, "رقم النصاب أو المزعج (مثل 010xxxxxxxx)", "");
        EditText reasonEt = UiFactory.input(act, "وصف البلاغ (مثال: منتحل خدمة عملاء بنك يطلب OTP)", "");
        box.addView(phoneEt); box.addView(reasonEt);

        new AlertDialog.Builder(act)
                .setView(wrapScroll(act, box))
                .setPositiveButton("🚨 إرسال البلاغ وحظر الرقم", (d, w) -> {
                    String phone = phoneEt.getText().toString().trim();
                    String reason = reasonEt.getText().toString().trim();
                    if (phone.isEmpty()) return;
                    KashifDbHelper.getInstance(act).blockNumber(phone, reason.isEmpty() ? "بلاغ نصب" : reason);
                    CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
                    if (!api.isConfigured()) {
                        Toast.makeText(act, "✅ تم حظر الرقم محلياً بنجاح!", Toast.LENGTH_LONG).show();
                        return;
                    }
                    BG.execute(() -> {
                        try {
                            JSONObject res = api.reportScamOrTag(phone, reason, true, prefs.getUserPhone());
                            MAIN.post(() -> Toast.makeText(act, res.optBoolean("ok") ? "✅ تم حظر الرقم وإرسال البلاغ لحماية الجميع!" : "❌ " + res.optString("error"), Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            MAIN.post(() -> Toast.makeText(act, "تم الحظر محلياً (تعذر الإرسال السحابي)", Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("إلغاء", null).show();
    }

    /**
     * 5) Add My Business for Admin Verification Screen (POST /api/v1/submissions/business).
     */
    public static void showAddBusinessDialog(Activity act) {
        SettingsStore prefs = new SettingsStore(act);
        LinearLayout box = baseDialogLayout(act, "🏢 أضف نشاطك التجاري للتوثيق المجاني");
        EditText phoneEt = UiFactory.input(act, "رقم النشاط أو الخط الساخن", "");
        EditText nameEt = UiFactory.input(act, "اسم الشركة / الصيدلية / العيادة / المحل", "");
        EditText catEt = UiFactory.input(act, "التصنيف (business / medical / delivery / bank)", "business");
        EditText cityEt = UiFactory.input(act, "المدينة / المحافظة", "القاهرة");
        EditText addrEt = UiFactory.input(act, "العنوان (اختياري)", "");
        EditText webEt = UiFactory.input(act, "الموقع أو صفحة فيسبوك (اختياري)", "");
        box.addView(phoneEt); box.addView(nameEt); box.addView(catEt); box.addView(cityEt); box.addView(addrEt); box.addView(webEt);

        new AlertDialog.Builder(act)
                .setView(wrapScroll(act, box))
                .setPositiveButton("📤 إرسال للمراجعة والتوثيق", (d, w) -> {
                    CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
                    if (!api.isConfigured()) {
                        Toast.makeText(act, "اربط رابط Cloudflare API أولاً لإرسال طلب التوثيق للوحة الإدارة", Toast.LENGTH_LONG).show();
                        return;
                    }
                    BG.execute(() -> {
                        try {
                            JSONObject res = api.submitBusiness(
                                    phoneEt.getText().toString().trim(),
                                    nameEt.getText().toString().trim(),
                                    catEt.getText().toString().trim(),
                                    cityEt.getText().toString().trim(),
                                    addrEt.getText().toString().trim(),
                                    webEt.getText().toString().trim(),
                                    prefs.getUserPhone());
                            MAIN.post(() -> Toast.makeText(act, res.optBoolean("ok")
                                    ? "✅ تم إرسال نشاطك للمراجعة! رقم الطلب: " + res.optString("submission_id")
                                    : "❌ " + res.optString("error"), Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            MAIN.post(() -> Toast.makeText(act, "خطأ اتصال: " + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("إلغاء", null).show();
    }

    /**
     * 6) REAL Unlist / Hide My Number Dialog (actually calls POST /api/v1/privacy/unlist!).
     */
    public static void showRealUnlistDialog(Activity act) {
        SettingsStore prefs = new SettingsStore(act);
        LinearLayout box = baseDialogLayout(act, "🔒 طلب إخفاء / حذف رقمي من البحث");
        box.addView(UiFactory.subtitle(act, "سيتم إرسال طلب إخفاء فوري لخادم Cloudflare لإزالة رقمك من نتائج البحث العام وحذف الكاش فوراً."));
        EditText phoneEt = UiFactory.input(act, "رقم هاتفك المراد إخفاؤه", prefs.getUserPhone());
        box.addView(phoneEt);

        new AlertDialog.Builder(act)
                .setView(wrapScroll(act, box))
                .setPositiveButton("🔒 تأكيد الإخفاء الفوري", (d, w) -> {
                    String phone = phoneEt.getText().toString().trim();
                    CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
                    if (!api.isConfigured()) {
                        Toast.makeText(act, "أدخل رابط Cloudflare API أولاً ليتم إرسال طلب الإخفاء للخادم فعلياً", Toast.LENGTH_LONG).show();
                        return;
                    }
                    BG.execute(() -> {
                        try {
                            JSONObject res = api.unlistMyNumber(phone);
                            MAIN.post(() -> Toast.makeText(act, res.optBoolean("unlisted")
                                    ? "✅ تم إخفاء الرقم (" + res.optString("phone") + ") من الخادم نهائياً!"
                                    : "❌ " + res.optString("error"), Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            MAIN.post(() -> Toast.makeText(act, "تعذر الاتصال بالخادم: " + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("إلغاء", null).show();
    }

    /**
     * 7) Directory Search by Name, City & Category (Offline SQLite + Live Cloudflare /api/v1/search).
     */
    public static void showDirectorySearchDialog(Activity act) {
        SettingsStore prefs = new SettingsStore(act);
        LinearLayout box = baseDialogLayout(act, "🔎 البحث بالاسم والمدينة والتصنيف");
        EditText qEt = UiFactory.input(act, "الاسم أو الخدمة (مثال: صيدلية، بنك، مستشفى، شحن)", "");
        EditText cityEt = UiFactory.input(act, "المدينة (اختياري، مثال: القاهرة، الإسكندرية)", "");
        EditText catEt = UiFactory.input(act, "التصنيف (اختياري: bank / medical / delivery / business)", "");
        TextView outTv = UiFactory.subtitle(act, "");
        Button goBtn = UiFactory.button(act, "🔍 بحث في الدليل (أوفلاين + سحابي)", UiFactory.COLOR_EMERALD, Color.parseColor("#04120C"));
        goBtn.setOnClickListener(v -> {
            String q = qEt.getText().toString().trim();
            String city = cityEt.getText().toString().trim();
            String cat = catEt.getText().toString().trim();
            List<KashifDbHelper.CallerInfo> local = KashifDbHelper.getInstance(act).searchCallers(q, 20);
            StringBuilder sb = new StringBuilder("📋 نتائج أوفلاين:\n");
            int shown = 0;
            for (KashifDbHelper.CallerInfo ci : local) {
                if (!city.isEmpty() && (ci.city == null || !ci.city.contains(city))) continue;
                if (!cat.isEmpty() && !cat.equalsIgnoreCase(ci.category)) continue;
                sb.append("• ").append(ci.nameAr).append(" — ").append(ci.phone).append(" (").append(ci.city).append(")\n");
                shown++;
            }
            if (shown == 0) sb.append("لا توجد نتائج أوفلاين مطابقة.\n");
            outTv.setText(sb.toString());

            CloudflareApiClient api = new CloudflareApiClient(prefs.getApiBaseUrl(), prefs.getDeviceToken());
            if (api.isConfigured()) {
                BG.execute(() -> {
                    try {
                        JSONObject res = api.searchDirectory(q, city, cat);
                        JSONArray arr = res.optJSONArray("results");
                        if (arr != null && arr.length() > 0) {
                            StringBuilder csb = new StringBuilder(sb).append("\n☁️ نتائج Cloudflare السحابية:\n");
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.getJSONObject(i);
                                csb.append("• ").append(o.optString("name_ar")).append(" — ").append(o.optString("phone"))
                                        .append(" (").append(o.optString("city")).append(")\n");
                            }
                            MAIN.post(() -> outTv.setText(csb.toString()));
                        }
                    } catch (Exception ignored) {}
                });
            }
        });
        box.addView(qEt); box.addView(cityEt); box.addView(catEt); box.addView(goBtn); box.addView(outTv);
        new AlertDialog.Builder(act).setView(wrapScroll(act, box)).setNegativeButton("إغلاق", null).show();
    }

    /**
     * 8) Viral Share App & Telegram Bot button for zero-budget growth.
     */
    public static void shareAppAndBot(Activity act) {
        String text = "🛡️ جرب تطبيق كاشف شيلد (Kashif Shield v2.6.0) مجاناً 100%!\n"
                + "• كشف هوية المتصل أوفلاين + اعرف الناس مسمياك إيه\n"
                + "• أيقونة نوتس 📝 بجوار كل اسم لتلخيص مكالماتك بالذكاء الاصطناعي المحلي\n"
                + "• درع الحماية العائلية وفخ الـ OTP مع 3 نغمات إنذار مخصصة وقفل المكالمة عن بُعد\n"
                + "• محاسب مصاريف فودافون كاش وإنستاباي والبنوك أوفلاين\n\n"
                + "⬇️ حمله الآن من متجرنا الرسمي على Cloudflare!";
        Intent sh = new Intent(Intent.ACTION_SEND);
        sh.setType("text/plain");
        sh.putExtra(Intent.EXTRA_TEXT, text);
        act.startActivity(Intent.createChooser(sh, "مشاركة تطبيق وبوت كاشف شيلد"));
    }

    private static LinearLayout baseDialogLayout(Activity act, String heading) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = UiFactory.dp(act, 16);
        box.setPadding(p, p, p, p);
        box.setBackgroundColor(UiFactory.COLOR_SURFACE);
        box.addView(UiFactory.title(act, heading));
        return box;
    }

    private static ScrollView wrapScroll(Activity act, View content) {
        ScrollView sv = new ScrollView(act);
        sv.addView(content);
        return sv;
    }
}
