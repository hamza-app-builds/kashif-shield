package com.kashif.shield.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4-Layer Real-Time On-Device AI Scam & Social Engineering Detector.
 * Runs 100% locally in milliseconds:
 *  Layer 1: Pre-ring database + Bank-Impersonation mismatch
 *  Layer 2: LIVE OTP-in-Call Trap Guard (OTP SMS arriving during unknown call -> 96% critical alert!)
 *  Layer 3: Arabic/Egyptian & English speech/SMS social-engineering risk scorer
 *  Layer 4: Phishing URL domain detector
 */
public class ScamDetectorAi {

    public static class ScamAssessment {
        public int riskScore; // 0..100
        public boolean isCritical; // >= 75
        public String headlineAr;
        public List<String> reasons = new ArrayList<>();
    }

    private static final String[] HIGH_SENSITIVE_PHRASES = {
        "otp", "cvv", "pin", "الرقم السري", "الكود اللي وصلك", "كود التاكيد", "كود التحقق",
        "التلات ارقام", "الثلاث ارقام", "ضهر الكارت", "ظهر البطاقه", "تاريخ الانتهاء",
        "انستاباي", "كود فودافون كاش", "باسورد", "anydesk", "teamviewer", "اني ديسك", "تيم فيور"
    };

    private static final String[] URGENCY_SOCIAL_ENG = {
        "حسابك هيتوقف", "تم ايقاف البطاقه", "حسابك اتجمد", "عمليه سحب", "تحديث بيانات البنك",
        "مبروك كسبت", "فزت بجائزه", "جائزه ماليه", "بسرعه قبل ما الكود ينتهي", "حول مبلغ لتاكيد"
    };

    private static final Pattern OTP_PATTERN = Pattern.compile("(?:otp|كود|رمز|تحقق|تأكيد|تاكيد|verification|code)[^\\d]{0,20}(\\d{4,8})|(\\d{4,8})[^\\d]{0,18}(?:هو كود|رمز التحقق|otp)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_PATTERN = Pattern.compile("(https?://[^\\s]+|(?:[a-z0-9\\-]+\\.)+(?:xyz|top|click|site|online|tk|ml|ga|cf|vip|buzz)[^\\s]*)", Pattern.CASE_INSENSITIVE);

    public static String extractOtpCode(String smsBody) {
        if (smsBody == null) return null;
        String ascii = LocalDatasetFilterAi.toAsciiDigits(smsBody);
        Matcher m = OTP_PATTERN.matcher(ascii);
        if (m.find()) {
            return m.group(1) != null ? m.group(1) : m.group(2);
        }
        return null;
    }

    /**
     * Layer 2 (Killer Feature): Evaluates an incoming SMS while a call is currently active!
     */
    public static ScamAssessment evaluateOtpDuringCall(String smsSender, String smsBody, boolean isCallActive, boolean isCallerKnownContact, String activeCallerPhone) {
        ScamAssessment res = new ScamAssessment();
        String otp = extractOtpCode(smsBody);
        String normBody = LocalDatasetFilterAi.normalizeArabic(smsBody);

        if (isCallActive && !isCallerKnownContact && otp != null) {
            res.riskScore = 96;
            res.isCritical = true;
            res.headlineAr = "🚨 فخ احتيال بنكي مؤكد (96%) — لا تُملي الكود!";
            res.reasons.add("وصل كود تحقق سري (" + otp + ") من (" + smsSender + ") أثناء مكالمة مع رقم غير مسجل (" + activeCallerPhone + ")");
            res.reasons.add("البنوك والمحافظ لا تطلب أبداً كود الـ OTP عبر الهاتف!");
            return res;
        }

        // Layer 4: Phishing URL detection
        Matcher um = URL_PATTERN.matcher(smsBody == null ? "" : smsBody);
        if (um.find()) {
            String url = um.group(1).toLowerCase();
            if (url.matches(".*\\.(xyz|top|click|site|tk|ml|ga|cf|vip|buzz).*")
                    || ((normBody.contains("بنك") || normBody.contains("البريد") || normBody.contains("انستاباي") || normBody.contains("فودافون"))
                        && !url.contains(".gov.eg") && !url.contains("nbe.com.eg") && !url.contains("banquemisr.com"))) {
                res.riskScore = Math.max(res.riskScore, 88);
                res.reasons.add("رابط تصيد مشبوه: " + url);
            }
        }

        // Also run speech/text social engineering analysis
        ScamAssessment textEval = analyzeLiveText(smsBody, !isCallerKnownContact, activeCallerPhone);
        if (textEval.riskScore > res.riskScore) {
            res.riskScore = textEval.riskScore;
            res.reasons.addAll(textEval.reasons);
        }
        res.isCritical = res.riskScore >= 75;
        if (res.isCritical && res.headlineAr == null) {
            res.headlineAr = "🚨 تحذير: محاولة احتيال محتملة (" + res.riskScore + "%)";
        }
        return res;
    }

    /**
     * Layer 3: Real-time streaming speech / transcript scam analysis.
     */
    public static ScamAssessment analyzeLiveText(String text, boolean isUnknownMobile, String callerPhone) {
        ScamAssessment res = new ScamAssessment();
        if (text == null || text.trim().isEmpty()) return res;
        String norm = LocalDatasetFilterAi.normalizeArabic(text);

        int score = 0;
        int sensitiveHits = 0;
        for (String phrase : HIGH_SENSITIVE_PHRASES) {
            if (norm.contains(LocalDatasetFilterAi.normalizeArabic(phrase))) {
                sensitiveHits++;
                score += 34;
                res.reasons.add("طلب بيانات سرية أو تحكم عن بُعد (" + phrase + ")");
            }
        }

        int urgencyHits = 0;
        for (String phrase : URGENCY_SOCIAL_ENG) {
            if (norm.contains(LocalDatasetFilterAi.normalizeArabic(phrase))) {
                urgencyHits++;
                score += 28;
                res.reasons.add("أسلوب ضغط نفسي أو جائزة وهمية (" + phrase + ")");
            }
        }

        // Bank impersonation from personal Egyptian mobile number
        if (isUnknownMobile && callerPhone != null
                && (callerPhone.startsWith("+2010") || callerPhone.startsWith("+2011") || callerPhone.startsWith("+2012") || callerPhone.startsWith("+2015"))
                && (norm.contains("خدمه عملاء البنك") || norm.contains("البنك الاهلي") || norm.contains("بنك مصر") || norm.contains("البنك المركزي"))) {
            score += 45;
            res.reasons.add("انتحال صفة بنك من رقم محمول شخصي (" + callerPhone + ")");
        }

        if (sensitiveHits >= 1 && urgencyHits >= 1) score += 20;

        res.riskScore = Math.min(100, score);
        res.isCritical = res.riskScore >= 75;
        if (res.isCritical) {
            res.headlineAr = "🚨 تحذير ذكاء اصطناعي: احتمال احتيال " + res.riskScore + "%";
        } else if (res.riskScore >= 40) {
            res.headlineAr = "⚠️ تنبيه حذر: إشارات مشبوهة في المحادثة (" + res.riskScore + "%)";
        } else {
            res.headlineAr = "✅ المحادثة تبدو آمنة";
        }
        return res;
    }
}
