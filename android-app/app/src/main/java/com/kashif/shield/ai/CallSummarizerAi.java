package com.kashif.shield.ai;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 100% On-Device AI Call Summarizer & Entity Extractor (Arabic/Egyptian + English).
 * Extracts phone numbers (digits OR spoken Arabic words!), prices/amounts, dates/times,
 * addresses, and action items to populate the per-contact Notes (📝) Timeline automatically.
 */
public class CallSummarizerAi {

    public static class CallSummaryResult {
        public String summaryText;
        public List<String> extractedPhones = new ArrayList<>();
        public List<String> extractedAmounts = new ArrayList<>();
        public List<String> extractedDates = new ArrayList<>();
        public List<String> actionItems = new ArrayList<>();
    }

    private static final Pattern DIGIT_PHONE_PATTERN = Pattern.compile("(?:\\+?\\d[\\d\\s\\-]{7,14}\\d)");
    private static final Pattern AMOUNT_PATTERN = Pattern.compile("(\\d[\\d,\\.]*\\s*(?:جنيه|جنيها|جنيهات|ج\\.م|الف|ألف|مليون|ريال|درهم|دولار|EGP|SAR|AED|USD))", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE_TIME_PATTERN = Pattern.compile("((?:بكرة|بكره|غدا|غداً|النهاردة|النهارده|السبت|الأحد|الاحد|الإثنين|الاثنين|الثلاثاء|التلات|الأربعاء|الاربع|الخميس|الجمعة|الجمعه|الأسبوع الجاي|الاسبوع الجاي|يوم\\s+\\d{1,2})[^،.\\n]{0,28}|(?:الساعة|الساعه)\\s*\\d{1,2}(?::\\d{2})?\\s*(?:صباحا|صباحاً|مساء|مساءً|الضهر|الظهر|بالليل|العصر|المغرب)?)", Pattern.CASE_INSENSITIVE);
    private static final String[] ACTION_TRIGGERS = {
        "اتفقنا", "هبعتلك", "هيبعت", "هحول", "هنتقابل", "الميعاد", "المعاد", "التسليم",
        "الصيانة", "الصيانه", "الفاتورة", "الفاتوره", "العنوان", "رقم", "كلمني", "ابعتلي", "محتاج", "سعر"
    };

    /**
     * Converts Egyptian/Arabic spoken phone digits (e.g. "زيرو عشرة اتنين خمسة...") into standard digits.
     */
    public static String convertSpokenArabicDigits(String text) {
        if (text == null) return "";
        String t = LocalDatasetFilterAi.toAsciiDigits(text);
        String[][] pairs = {
            {"زيرو عشرة", "010"}, {"زيرو عشره", "010"}, {"صفر عشرة", "010"},
            {"زيرو حداشر", "011"}, {"صفر حداشر", "011"},
            {"زيرو اتناشر", "012"}, {"زيرو اثناشر", "012"},
            {"زيرو خمستاشر", "015"}, {"صفر خمستاشر", "015"},
            {"زيرو", "0"}, {"صفر", "0"},
            {"واحد", "1"}, {"اتنين", "2"}, {"اثنين", "2"}, {"تلاتة", "3"}, {"تلاته", "3"}, {"ثلاثة", "3"},
            {"اربعة", "4"}, {"أربعة", "4"}, {"اربعه", "4"}, {"خمسة", "5"}, {"خمسه", "5"},
            {"ستة", "6"}, {"سته", "6"}, {"سبعة", "7"}, {"سبعه", "7"},
            {"تمانية", "8"}, {"تمانيه", "8"}, {"ثمانية", "8"}, {"تسعة", "9"}, {"تسعه", "9"}
        };
        for (String[] p : pairs) {
            t = t.replace(p[0], p[1]);
        }
        // Collapse isolated spoken single digits separated by spaces: "0 1 0 9 9 8 8 7 7 6 6" -> "01099887766"
        t = t.replaceAll("(?<=\\d)\\s+(?=\\d)", "");
        return t;
    }

    public static CallSummaryResult summarizeTranscript(String transcript) {
        CallSummaryResult res = new CallSummaryResult();
        if (transcript == null || transcript.trim().isEmpty()) {
            res.summaryText = "مكالمة قصيرة لم يتم التقاط تفاصيل نصية فيها.";
            return res;
        }

        String normalizedDigits = convertSpokenArabicDigits(transcript);

        // 1) Extract phone numbers mentioned during the call
        Set<String> phones = new LinkedHashSet<>();
        Matcher pm = DIGIT_PHONE_PATTERN.matcher(normalizedDigits);
        while (pm.find()) {
            String candidate = pm.group().replaceAll("[\\s\\-]", "");
            if (candidate.length() >= 8 && candidate.length() <= 15) {
                phones.add(candidate);
            }
        }
        res.extractedPhones.addAll(phones);

        // 2) Extract monetary amounts / prices
        Set<String> amounts = new LinkedHashSet<>();
        Matcher am = AMOUNT_PATTERN.matcher(normalizedDigits);
        while (am.find()) {
            amounts.add(am.group(1).trim());
        }
        res.extractedAmounts.addAll(amounts);

        // 3) Extract dates / appointments
        Set<String> dates = new LinkedHashSet<>();
        Matcher dm = DATE_TIME_PATTERN.matcher(normalizedDigits);
        while (dm.find()) {
            dates.add(dm.group(1).trim());
        }
        res.extractedDates.addAll(dates);

        // 4) Score sentences by importance (extractive Arabic/English AI summarization)
        String[] sentences = normalizedDigits.split("[\\.،!؟\\n]+");
        List<String> ranked = new ArrayList<>();
        for (String s : sentences) {
            String trimmed = s.trim();
            if (trimmed.length() < 6) continue;
            String norm = LocalDatasetFilterAi.normalizeArabic(trimmed);
            int score = 0;
            for (String trig : ACTION_TRIGGERS) {
                if (norm.contains(LocalDatasetFilterAi.normalizeArabic(trig))) score += 2;
            }
            if (DIGIT_PHONE_PATTERN.matcher(trimmed).find()) score += 4;
            if (AMOUNT_PATTERN.matcher(trimmed).find()) score += 3;
            if (DATE_TIME_PATTERN.matcher(trimmed).find()) score += 3;
            if (score > 0) {
                ranked.add(trimmed);
                if (res.actionItems.size() < 4) res.actionItems.add(trimmed);
            }
        }

        StringBuilder summary = new StringBuilder();
        if (!ranked.isEmpty()) {
            int limit = Math.min(3, ranked.size());
            for (int i = 0; i < limit; i++) {
                if (i > 0) summary.append(" • ");
                summary.append(ranked.get(i));
            }
        } else {
            summary.append(transcript.length() > 180 ? transcript.substring(0, 180) + "..." : transcript.trim());
        }

        if (!res.extractedPhones.isEmpty()) {
            summary.append("\n📞 أرقام ذُكرت: ").append(String.join(" , ", res.extractedPhones));
        }
        if (!res.extractedAmounts.isEmpty()) {
            summary.append("\n💰 مبالغ: ").append(String.join(" , ", res.extractedAmounts));
        }
        if (!res.extractedDates.isEmpty()) {
            summary.append("\n📅 مواعيد: ").append(String.join(" , ", res.extractedDates));
        }

        res.summaryText = summary.toString();
        return res;
    }

    /**
     * Powers "اسأل ذاكرة مكالماتي" (Ask My Calls) — semantic token match across Arabic/English call notes.
     */
    public static int computeSearchRelevance(String query, String targetText) {
        if (query == null || targetText == null) return 0;
        String qNorm = LocalDatasetFilterAi.normalizeArabic(convertSpokenArabicDigits(query));
        String tNorm = LocalDatasetFilterAi.normalizeArabic(targetText);
        if (qNorm.isEmpty()) return 0;
        if (tNorm.contains(qNorm)) return 100;

        String[] tokens = qNorm.split("\\s+");
        int hits = 0;
        for (String tok : tokens) {
            if (tok.length() >= 2 && tNorm.contains(tok)) hits++;
        }
        return tokens.length == 0 ? 0 : (hits * 80) / tokens.length;
    }
}
