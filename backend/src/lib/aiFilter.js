/**
 * Kashif Shield — Autonomous AI Database Filter & Phone Intelligence Engine (Zero Dependencies).
 * Runs natively on Cloudflare Workers Edge (<2ms per record) and Node.js.
 */

const ARABIC_DIACRITICS = /[\u0617-\u061A\u064B-\u0652\u0640]/g;
const ARABIC_DIGIT_MAP = {
  '٠': '0', '١': '1', '٢': '2', '٣': '3', '٤': '4',
  '٥': '5', '٦': '6', '٧': '7', '٨': '8', '٩': '9',
  '۰': '0', '۱': '1', '۲': '2', '۳': '3', '۴': '4',
  '۵': '5', '۶': '6', '۷': '7', '۸': '8', '۹': '9',
};

const JUNK_PATTERNS = [
  /^[\d\s\p{P}\p{S}_]+$/u,
  /^(رقم|تليفون|موبايل|هاتف|غير معروف|مجهول|unknown|no name|test|aaa+|xxx+)$/i,
  /(شرموط|عرص|خو[لأ]|متناك|وسخ|زباله|حرامي|كلب|حيوان|fuck|shit|bitch|asshole)/i,
];

const CATEGORY_KEYWORDS = {
  emergency: ['نجده', 'اسعاف', 'مطافي', 'حمايه مدنيه', 'مرور', 'طوارئ', 'شرطه', 'مباحث', 'police', 'ambulance', 'emergency', 'fire'],
  bank: ['بنك', 'مصرف', 'انستاباي', 'فوري', 'فاليو', 'تامين', 'تمويل', 'قرض', 'bank', 'instapay', 'fawry', 'cib', 'qnb', 'hsbc', 'nbe', 'atm', 'credit'],
  medical: ['صيدليه', 'صيدليات', 'مستشفي', 'عياده', 'دكتور', 'معمل', 'تحاليل', 'اشعه', 'طب', 'اسنان', 'pharmacy', 'hospital', 'clinic', 'doctor', 'lab', 'medical'],
  delivery: ['شحن', 'توصيل', 'مندوب', 'ارامكس', 'بوسطه', 'دي اتش ال', 'فيديكس', 'بريد', 'delivery', 'courier', 'aramex', 'bosta', 'dhl', 'fedex', 'express'],
  telecom: ['فودافون', 'اورنج', 'اتصالات', 'المصريه للاتصالات', 'زين', 'موبايلي', 'vodafone', 'orange', 'etisalat', 'telecom', 'stc', 'zain'],
  government: ['وزاره', 'محافظه', 'حكوم', 'شكاوي', 'حمايه المستهلك', 'كهرباء', 'مياه', 'غاز', 'تنظيم الاتصالات', 'ministry', 'government', 'ntra'],
  scam: ['نصاب', 'احتيال', 'نصب', 'منتحل', 'محتال', 'حظر', 'سبام', 'ازعاج', 'scam', 'fraud', 'spam', 'phishing', 'fake bank'],
  business: ['مطعم', 'كافيه', 'فندق', 'شركه', 'محل', 'سوبر ماركت', 'مول', 'اجهزه', 'عقارات', 'طيران', 'restaurant', 'cafe', 'hotel', 'company', 'store', 'shop'],
};

const EGYPT_CARRIERS = {
  '+2010': 'فودافون مصر',
  '+2011': 'إي آند (اتصالات) مصر',
  '+2012': 'أورنج مصر',
  '+2015': 'المصرية للاتصالات WE',
};

const EGYPT_LANDLINES = {
  '+202': 'القاهرة والجيزة',
  '+203': 'الإسكندرية',
  '+2040': 'الغربية',
  '+2045': 'البحيرة',
  '+2046': 'مطروح',
  '+2047': 'كفر الشيخ',
  '+2048': 'المنوفية',
  '+2050': 'الدقهلية',
  '+2055': 'الشرقية',
  '+2057': 'دمياط',
  '+2062': 'السويس',
  '+2064': 'الإسماعيلية',
  '+2065': 'البحر الأحمر',
  '+2066': 'بورسعيد',
  '+2068': 'شمال سيناء',
  '+2069': 'جنوب سيناء',
  '+2082': 'بني سويف',
  '+2084': 'الفيوم',
  '+2086': 'المنيا',
  '+2088': 'أسيوط',
  '+2092': 'الوادي الجديد',
  '+2093': 'سوهاج',
  '+2095': 'الأقصر',
  '+2096': 'قنا',
  '+2097': 'أسوان',
};

const COUNTRY_PREFIXES = [
  ['+20', 'EG', 'مصر'],
  ['+966', 'SA', 'السعودية'],
  ['+971', 'AE', 'الإمارات'],
  ['+965', 'KW', 'الكويت'],
  ['+962', 'JO', 'الأردن'],
  ['+974', 'QA', 'قطر'],
  ['+973', 'BH', 'البحرين'],
  ['+968', 'OM', 'عُمان'],
  ['+961', 'LB', 'لبنان'],
  ['+964', 'IQ', 'العراق'],
  ['+212', 'MA', 'المغرب'],
  ['+213', 'DZ', 'الجزائر'],
  ['+216', 'TN', 'تونس'],
  ['+218', 'LY', 'ليبيا'],
  ['+249', 'SD', 'السودان'],
  ['+1', 'US', 'الولايات المتحدة'],
  ['+44', 'GB', 'المملكة المتحدة'],
];

export function normalizeArabic(text = '') {
  return String(text)
    .replace(ARABIC_DIACRITICS, '')
    .replace(/[أإآ]/g, 'ا')
    .replace(/ة/g, 'ه')
    .replace(/ى/g, 'ي')
    .toLowerCase()
    .trim();
}

export function cleanDisplayName(name = '') {
  return String(name)
    .replace(/[\x00-\x1f\x7f-\x9f]+/g, ' ')
    .replace(/\s+/g, ' ')
    .replace(/^[\s\-_|•*~.,;:/\\]+|[\s\-_|•*~.,;:/\\]+$/g, '')
    .slice(0, 96);
}

export function isJunkOrProfane(name = '') {
  const trimmed = String(name).trim();
  if (trimmed.length < 2) return true;
  const norm = normalizeArabic(trimmed);
  return JUNK_PATTERNS.some((pat) => pat.test(norm));
}

export function inferCountry(phone) {
  for (const [prefix, code, nameAr] of COUNTRY_PREFIXES) {
    if (phone.startsWith(prefix)) return { country: code, countryNameAr: nameAr };
  }
  return { country: 'INTL', countryNameAr: 'دولي' };
}

export function normalizePhone(raw, defaultCountry = 'EG') {
  if (!raw) return null;
  let primary = String(raw).split(/[;/,]/)[0].trim();
  primary = primary.replace(/[٠-٩۰-۹]/g, (d) => ARABIC_DIGIT_MAP[d] || d);
  let cleaned = primary.replace(/[^\d+]/g, '');
  if (!cleaned) return null;

  const digits = cleaned.replace(/^\+/, '');
  if (digits.length >= 3 && digits.length <= 6) {
    if (cleaned.startsWith('+')) {
      return { phone: cleaned, country: inferCountry(cleaned).country };
    }
    return { phone: defaultCountry === 'EG' ? digits : `${defaultCountry}:${digits}`, country: defaultCountry };
  }

  if (cleaned.startsWith('00')) cleaned = '+' + cleaned.slice(2);
  if (cleaned.startsWith('+')) {
    if (cleaned.length < 7 || cleaned.length > 16) return null;
    return { phone: cleaned, country: inferCountry(cleaned).country };
  }

  if (defaultCountry === 'EG') {
    if (digits.startsWith('20') && digits.length >= 10) return { phone: '+' + digits, country: 'EG' };
    if (digits.startsWith('0') && digits.length >= 9 && digits.length <= 11) {
      return { phone: '+20' + digits.slice(1), country: 'EG' };
    }
    if (/^(10|11|12|15)\d{8}$/.test(digits)) return { phone: '+20' + digits, country: 'EG' };
  } else if (defaultCountry === 'SA') {
    if (digits.startsWith('966')) return { phone: '+' + digits, country: 'SA' };
    if (digits.startsWith('0') && digits.length >= 9 && digits.length <= 10) {
      return { phone: '+966' + digits.slice(1), country: 'SA' };
    }
  } else if (defaultCountry === 'AE') {
    if (digits.startsWith('971')) return { phone: '+' + digits, country: 'AE' };
    if (digits.startsWith('0') && digits.length >= 9 && digits.length <= 10) {
      return { phone: '+971' + digits.slice(1), country: 'AE' };
    }
  }

  if (digits.length >= 8) {
    const e164 = '+' + digits;
    return { phone: e164, country: inferCountry(e164).country };
  }
  return null;
}

export function inferCarrierAndCity(phone, existingCity = '') {
  let carrier = '';
  let city = existingCity || '';
  for (const [pref, name] of Object.entries(EGYPT_CARRIERS)) {
    if (phone.startsWith(pref)) {
      carrier = name;
      if (!city) city = 'مصر';
      break;
    }
  }
  if (!carrier && phone.startsWith('+20')) {
    for (const [pref, area] of Object.entries(EGYPT_LANDLINES)) {
      if (phone.startsWith(pref)) {
        carrier = 'أرضي - المصرية للاتصالات';
        if (!city) city = area;
        break;
      }
    }
  }
  if (!city) {
    city = inferCountry(phone).countryNameAr;
  }
  return { carrier, city };
}

export function classifyCategoryAi(nameAr, nameEn = '', hintCategory = '') {
  if (hintCategory && CATEGORY_KEYWORDS[hintCategory]) {
    return { category: hintCategory, aiSpamScore: hintCategory === 'scam' ? 90 : 0 };
  }
  const combined = normalizeArabic(`${nameAr} ${nameEn}`);
  let bestCat = 'personal';
  let bestHits = 0;
  for (const [cat, kws] of Object.entries(CATEGORY_KEYWORDS)) {
    let hits = 0;
    for (const kw of kws) {
      if (combined.includes(kw)) hits += 1;
    }
    if (hits > bestHits) {
      bestHits = hits;
      bestCat = cat;
    }
  }
  return { category: bestCat, aiSpamScore: bestCat === 'scam' ? 90 : 0 };
}

export function detectImpersonationAnomaly(phone, category, verified) {
  if (verified) return 0;
  if (category === 'bank' && /^\+20(10|11|12|15)/.test(phone)) {
    return 88;
  }
  return 0;
}

/**
 * Parses CSV/TSV text into array of raw objects (handles quoted fields cleanly).
 */
export function parseDelimitedText(text, delimiter = ',') {
  const lines = String(text).replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n').filter((l) => l.trim());
  if (lines.length < 2) return [];
  const parseLine = (line) => {
    const out = [];
    let cur = '';
    let inQuotes = false;
    for (let i = 0; i < line.length; i++) {
      const ch = line[i];
      if (ch === '"') {
        if (inQuotes && line[i + 1] === '"') {
          cur += '"';
          i++;
        } else {
          inQuotes = !inQuotes;
        }
      } else if (ch === delimiter && !inQuotes) {
        out.push(cur.trim());
        cur = '';
      } else {
        cur += ch;
      }
    }
    out.push(cur.trim());
    return out;
  };

  const headers = parseLine(lines[0]).map((h) => h.toLowerCase().replace(/^\ufeff/, ''));
  const rows = [];
  for (let i = 1; i < lines.length; i++) {
    const vals = parseLine(lines[i]);
    const obj = {};
    headers.forEach((h, idx) => {
      obj[h] = vals[idx] ?? '';
    });
    rows.push(obj);
  }
  return rows;
}

/**
 * Autonomous AI Batch Filter for uploaded external databases.
 * Cleans, deduplicates via Time-Decay Weighted Consensus, filters profanity/junk,
 * auto-classifies categories, and flags bank-impersonation anomalies.
 */
export function runAutonomousAiDatasetFilter(rawRows, options = {}) {
  const defaultCountry = options.defaultCountry || 'EG';
  const datasetId = options.datasetId || `ds_${Date.now()}`;
  const decayLambda = options.decayLambda ?? 0.002;
  const nowSec = Math.floor(Date.now() / 1000);

  const buckets = new Map();
  const stats = {
    rawCount: 0,
    cleanCount: 0,
    rejectedInvalidPhone: 0,
    rejectedJunkOrProfane: 0,
    mergedDuplicates: 0,
    flaggedScamCount: 0,
  };

  for (const row of rawRows) {
    stats.rawCount += 1;
    const rawPhone = row.phone || row.number || row.mobile || row.tel || row['رقم الهاتف'] || row['الرقم'];
    const norm = normalizePhone(rawPhone, row.country || defaultCountry);
    if (!norm) {
      stats.rejectedInvalidPhone += 1;
      continue;
    }

    const nameAr = cleanDisplayName(row.name_ar || row.name || row.title || row['الاسم'] || '');
    const nameEn = cleanDisplayName(row.name_en || '');

    if (isJunkOrProfane(nameAr) && isJunkOrProfane(nameEn)) {
      stats.rejectedJunkOrProfane += 1;
      continue;
    }

    const candidate = {
      phone: norm.phone,
      country: norm.country,
      name_ar: nameAr || nameEn,
      name_en: nameEn || nameAr,
      category: String(row.category || '').toLowerCase(),
      city: cleanDisplayName(row.city || row['المدينة'] || ''),
      address: cleanDisplayName(row.address || row['العنوان'] || ''),
      website: String(row.website || '').trim().slice(0, 160),
      email: String(row.email || '').trim().slice(0, 120),
      verified: row.verified === true || row.verified === 1 || String(row.verified).toLowerCase() === 'true',
      trust_score: Number(row.trust_score) > 0 ? Math.min(1, Number(row.trust_score)) : 0.78,
      spam_score: Math.min(100, Math.max(0, parseInt(row.spam_score || '0', 10) || 0)),
      timestamp: parseInt(row.timestamp || String(nowSec), 10) || nowSec,
    };

    if (buckets.has(norm.phone)) {
      stats.mergedDuplicates += 1;
      buckets.get(norm.phone).push(candidate);
    } else {
      buckets.set(norm.phone, [candidate]);
    }
  }

  const cleanRecords = [];
  for (const [phone, candidates] of buckets.entries()) {
    let best = candidates[0];
    let bestWeight = -1;
    let maxSpam = 0;
    let verified = false;

    for (const c of candidates) {
      const ageDays = Math.max(0, (nowSec - c.timestamp) / 86400);
      const sourceWeight = c.verified ? 2.0 : 1.0;
      const weight = sourceWeight * c.trust_score * Math.exp(-decayLambda * ageDays);
      if (weight > bestWeight) {
        bestWeight = weight;
        best = c;
      }
      maxSpam = Math.max(maxSpam, c.spam_score);
      verified = verified || c.verified;
    }

    const { category: baseCat, aiSpamScore } = classifyCategoryAi(best.name_ar, best.name_en, best.category);
    const anomalySpam = detectImpersonationAnomaly(phone, baseCat, verified);
    const finalSpam = Math.min(100, Math.max(maxSpam, aiSpamScore, anomalySpam));
    const finalCategory = anomalySpam >= 80 ? 'scam' : baseCat;
    if (finalSpam >= 75) stats.flaggedScamCount += 1;

    const { carrier, city } = inferCarrierAndCity(phone, best.city);
    cleanRecords.push({
      phone,
      country: best.country,
      name_ar: best.name_ar,
      name_en: best.name_en,
      category: finalCategory,
      carrier,
      city,
      address: best.address,
      website: best.website,
      email: best.email,
      verified: verified ? 1 : 0,
      trust_score: Number(best.trust_score.toFixed(3)),
      spam_score: finalSpam,
      dataset_id: datasetId,
      updated_at: nowSec,
    });
  }

  stats.cleanCount = cleanRecords.length;
  return { records: cleanRecords, stats };
}
