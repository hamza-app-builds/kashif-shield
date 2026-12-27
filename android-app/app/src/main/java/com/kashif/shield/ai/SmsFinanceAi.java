package com.kashif.shield.ai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 100% Offline On-Device AI SMS Organizer, Auto-OTP Extractor & Personal Expense/Income Tracker.
 * Parses Vodafone Cash, InstaPay, NBE, Banque Misr, CIB, QNB, and Arab bank SMS completely locally.
 */
public class SmsFinanceAi {

    public static class ParsedSms {
        public String category; // OTP | FINANCE | SCAM | PROMO | PERSONAL
        public String otpCode;
        public String txType;   // EXPENSE | INCOME | NONE
        public double amount;
        public String currency;
        public String merchantOrProvider;
        public int scamRisk;
    }

    private static final Pattern MONEY_RE = Pattern.compile("(?:EGP|LE|SAR|AED|USD|جنيه|ج\\.م|ريال|درهم)\\s*([\\d,]+(?:\\.\\d{1,2})?)|([\\d,]+(?:\\.\\d{1,2})?)\\s*(?:EGP|LE|SAR|AED|USD|جنيه|ج\\.م|ريال|درهم)", Pattern.CASE_INSENSITIVE);

    public static ParsedSms analyzeSms(String sender, String body) {
        ParsedSms out = new ParsedSms();
        out.category = "PERSONAL";
        out.txType = "NONE";
        out.currency = "ج.م";
        out.merchantOrProvider = sender == null ? "" : sender;

        String norm = LocalDatasetFilterAi.normalizeArabic(body);
        String asciiBody = LocalDatasetFilterAi.toAsciiDigits(body == null ? "" : body);

        // 1) Scam check first
        ScamDetectorAi.ScamAssessment scam = ScamDetectorAi.evaluateOtpDuringCall(sender, body, false, true, "");
        out.scamRisk = scam.riskScore;
        if (scam.isCritical) {
            out.category = "SCAM";
        }

        // 2) OTP detection
        String otp = ScamDetectorAi.extractOtpCode(body);
        if (otp != null) {
            out.otpCode = otp;
            if (!"SCAM".equals(out.category)) out.category = "OTP";
        }

        // 3) Financial transaction parsing (Vodafone Cash, InstaPay, Banks)
        boolean looksFinancial = norm.contains("تم خصم") || norm.contains("تم سحب") || norm.contains("تم ايداع")
                || norm.contains("تم استلام") || norm.contains("تم تحويل") || norm.contains("شراء")
                || norm.contains("debited") || norm.contains("credited") || norm.contains("purchase")
                || norm.contains("instapay") || norm.contains("فودافون كاش") || norm.contains("رصيدك");

        if (looksFinancial) {
            Matcher m = MONEY_RE.matcher(asciiBody);
            if (m.find()) {
                String numStr = (m.group(1) != null ? m.group(1) : m.group(2)).replace(",", "");
                try {
                    out.amount = Double.parseDouble(numStr);
                    if (!"SCAM".equals(out.category)) out.category = "FINANCE";
                    if (norm.contains("استلام") || norm.contains("ايداع") || norm.contains("credited") || norm.contains("received")) {
                        out.txType = "INCOME";
                    } else {
                        out.txType = "EXPENSE";
                    }
                    if (asciiBody.toUpperCase().contains("SAR") || norm.contains("ريال")) out.currency = "ر.س";
                    else if (asciiBody.toUpperCase().contains("AED") || norm.contains("درهم")) out.currency = "د.إ";
                    else if (asciiBody.toUpperCase().contains("USD")) out.currency = "$";
                } catch (Exception ignored) {}
            }
        }

        // 4) Promo / Ads detection
        if ("PERSONAL".equals(out.category) && (norm.contains("خصم") || norm.contains("عرض") || norm.contains("كود خصم") || norm.contains("اشترك الان") || norm.contains("للالغاء ارسل"))) {
            out.category = "PROMO";
        }

        return out;
    }
}
