/**
 * Kashif Shield v2.7.0 — Hardened Storefront, XSS-Safe Admin Portal & AI Filter Studio.
 * Every external string is strictly HTML-escaped (escapeHtml) and URLs validated (safeUrl).
 */

function escapeHtml(val) {
  return String(val ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function safeUrl(url) {
  const s = String(url ?? '').trim();
  if (s.startsWith('./') || s.startsWith('/') || s.startsWith('https://') || s.startsWith('#')) {
    return escapeHtml(s);
  }
  return '#';
}

const BUILTIN_APPS = [
  {
    slug: 'kashif-shield',
    name_ar: 'كاشف شيلد — Kashif Shield',
    tagline_ar: 'كاشف المتصل والذكاء الاصطناعي المحلي ودرع الحماية العائلية',
    description_ar: 'الإصدار المؤمّن v2.7.0: حماية HTTPS/SHA-256، تحقق ملكية BOLA لدرع العائلة، شاشة اتصال بديلة، بحث بالرقم/الاسم/المدينة، شاشات تسجيل اسمي وبلاغ نصب وأضف نشاطي وإخفاء رقمي، نغمات إنذار مخصصة، وضع كبار السن، وخزنة AES-256.',
    latest_version: '2.7.0',
    category: 'الحماية والاتصالات',
    apk_download_url: './releases/kashif-shield-v2.7.0.apk',
    downloads_count: 1,
  },
  {
    slug: 'kashif-ai-packs',
    name_ar: 'حزم الذكاء الاصطناعي المحلي الأوفلاين (NDK Optional)',
    tagline_ar: 'حزم Whisper.cpp و Llama.cpp للعمل بدون إنترنت بعد التجميع بـ Android NDK',
    description_ar: 'حزم اختيارية محمية بفحص SHA-256 لتشغيل تفريغ الصوت العربي والتلخيص العميق على الهواتف القوية.',
    latest_version: '2.7.0',
    category: 'ذكاء اصطناعي محلي',
    apk_download_url: '#ai-packs',
    downloads_count: 0,
  },
];

const LOCAL_SEED_DIRECTORY = {
  '19623': { name_ar: 'البنك الأهلي المصري - الخط الساخن الرسمي', category: 'bank', city: 'مصر', verified: true, spam_score: 0 },
  '19888': { name_ar: 'بنك مصر - الخط الساخن الرسمي', category: 'bank', city: 'مصر', verified: true, spam_score: 0 },
  '19666': { name_ar: 'البنك التجاري الدولي CIB', category: 'bank', city: 'مصر', verified: true, spam_score: 0 },
  '15989': { name_ar: 'شبكة إنستاباي InstaPay', category: 'bank', city: 'مصر', verified: true, spam_score: 0 },
  '19082': { name_ar: 'بوسطة للشحن Bosta', category: 'delivery', city: 'مصر', verified: true, spam_score: 0 },
  '19600': { name_ar: 'صيدليات العزبي', category: 'medical', city: 'مصر', verified: true, spam_score: 0 },
  '+201000000999': { name_ar: 'تحذير: رقم منتحل خدمة عملاء بنك', category: 'scam', city: 'مصر', verified: false, spam_score: 96 },
};

const ARABIC_DIACRITICS = /[\u0617-\u061A\u064B-\u0652\u0640]/g;
const JUNK_PATTERNS = [
  /^[\d\s\p{P}\p{S}_]+$/u,
  /^(رقم|تليفون|موبايل|هاتف|مجهول|غير معروف|unknown|no name|test|xxx+)$/i,
  /(شرموط|عرص|متناك|وسخ|زباله|حرامي|كلب|fuck|shit)/i,
];
const BANK_WORDS = ['بنك', 'مصرف', 'انستاباي', 'bank', 'cib', 'nbe', 'qnb', 'hsbc'];

function normAr(s = '') {
  return String(s).replace(ARABIC_DIACRITICS, '').replace(/[أإآ]/g, 'ا').replace(/ة/g, 'ه').replace(/ى/g, 'ي').toLowerCase().trim();
}

function normPhone(raw, cc = 'EG') {
  if (!raw) return null;
  let s = String(raw).split(/[;,]/)[0].trim().replace(/[^\d+]/g, '');
  if (!s) return null;
  const digits = s.replace(/^\+/, '');
  if (digits.length >= 3 && digits.length <= 6) return s;
  if (s.startsWith('00')) s = '+' + s.slice(2);
  if (s.startsWith('+')) return s.length >= 7 ? s : null;
  if (cc === 'EG' && digits.startsWith('0') && digits.length >= 9 && digits.length <= 11) return '+20' + digits.slice(1);
  if (cc === 'SA' && digits.startsWith('0')) return '+966' + digits.slice(1);
  if (cc === 'AE' && digits.startsWith('0')) return '+971' + digits.slice(1);
  return digits.length >= 8 ? '+' + digits : null;
}

function parseCsvOrJson(text) {
  const trimmed = text.trim();
  if (!trimmed) return [];
  if (trimmed.startsWith('[') || trimmed.startsWith('{')) {
    const parsed = JSON.parse(trimmed);
    return Array.isArray(parsed) ? parsed : (parsed.records || []);
  }
  const delim = trimmed.includes('\t') && !trimmed.includes(',') ? '\t' : ',';
  const lines = trimmed.replace(/\r\n/g, '\n').split('\n').filter((l) => l.trim());
  if (lines.length < 2) return [];
  const headers = lines[0].split(delim).map((h) => h.trim().toLowerCase().replace(/^"|"$/g, ''));
  return lines.slice(1).map((line) => {
    const cols = line.split(delim).map((v) => v.trim().replace(/^"|"$/g, ''));
    const obj = {};
    headers.forEach((h, i) => { obj[h] = cols[i] ?? ''; });
    return obj;
  });
}

function runBrowserAiFilter(rawRows, defaultCountry = 'EG') {
  const map = new Map();
  const stats = { raw: 0, clean: 0, rejected: 0, duplicates: 0, flaggedScam: 0 };

  for (const r of rawRows) {
    stats.raw += 1;
    const phone = normPhone(r.phone || r.number || r.mobile || r['الرقم'], r.country || defaultCountry);
    const nameAr = String(r.name_ar || r.name || r['الاسم'] || '').trim();
    const nameEn = String(r.name_en || '').trim();
    if (!phone || (JUNK_PATTERNS.some((p) => p.test(normAr(nameAr))) && (!nameEn || JUNK_PATTERNS.some((p) => p.test(normAr(nameEn)))))) {
      stats.rejected += 1;
      continue;
    }
    if (map.has(phone)) stats.duplicates += 1;

    const verified = r.verified === true || String(r.verified).toLowerCase() === 'true' || r.verified === 1;
    const combined = normAr(`${nameAr} ${nameEn}`);
    const isBankName = BANK_WORDS.some((w) => combined.includes(w));
    const isEgyptMobile = /^\+20(10|11|12|15)/.test(phone);
    const impersonation = !verified && isBankName && isEgyptMobile;

    const category = impersonation ? 'scam' : (isBankName ? 'bank' : (r.category || 'business'));
    const spamScore = impersonation ? 90 : (parseInt(r.spam_score || '0', 10) || 0);
    if (spamScore >= 75) stats.flaggedScam += 1;

    map.set(phone, {
      phone,
      name_ar: nameAr || nameEn,
      name_en: nameEn || nameAr,
      category,
      city: r.city || 'مصر',
      verified,
      spam_score: spamScore,
    });
  }

  const records = Array.from(map.values());
  stats.clean = records.length;
  return { records, stats };
}

function getApiBase() {
  const val = document.getElementById('api-base-url')?.value?.trim() || '';
  return val.replace(/\/$/, '');
}

function renderCatalog(apps) {
  const grid = document.getElementById('store-catalog-grid');
  grid.innerHTML = apps.map((app) => `
    <article class="app-card">
      <div class="badge-row">
        <span class="badge emerald">v${escapeHtml(app.latest_version)}</span>
        <span class="badge blue">${escapeHtml(app.category || 'تطبيقات')}</span>
      </div>
      <h4>${escapeHtml(app.name_ar)}</h4>
      <p>${escapeHtml(app.description_ar || app.tagline_ar)}</p>
      <div class="cta-row">
        <a class="btn primary" href="${safeUrl(app.apk_download_url)}" download>⬇️ تحميل مباشر</a>
      </div>
    </article>
  `).join('');
}

let lastFilteredRecords = [];

document.querySelectorAll('.nav-btn').forEach((btn) => {
  btn.addEventListener('click', () => {
    document.querySelectorAll('.nav-btn').forEach((b) => b.classList.remove('active'));
    document.querySelectorAll('.tab-panel').forEach((p) => p.classList.remove('active'));
    btn.classList.add('active');
    document.getElementById(`tab-${btn.dataset.tab}`)?.classList.add('active');
  });
});

document.getElementById('btn-show-install-guide')?.addEventListener('click', () => {
  document.getElementById('install-guide-box')?.classList.toggle('hidden');
});

document.getElementById('btn-do-lookup')?.addEventListener('click', async () => {
  const phone = document.getElementById('lookup-phone-input').value.trim();
  const box = document.getElementById('lookup-result');
  if (!phone) { box.textContent = 'أدخل رقم هاتف للبحث.'; return; }

  const api = getApiBase();
  if (api) {
    try {
      const res = await fetch(`${api}/api/v1/lookup?phone=${encodeURIComponent(phone)}`);
      const data = await res.json();
      const pre = document.createElement('pre');
      pre.textContent = JSON.stringify(data, null, 2);
      box.replaceChildren(pre);
      return;
    } catch (e) {
      box.textContent = `تعذر الاتصال بـ API (${e.message}) — جاري العرض من الذاكرة المحلية`;
    }
  }
  const n = normPhone(phone, 'EG') || phone;
  const hit = LOCAL_SEED_DIRECTORY[n];
  if (hit) {
    box.innerHTML = `
      <strong>${escapeHtml(hit.name_ar)}</strong>
      <div class="badge-row" style="margin-top:8px">
        <span class="badge ${hit.spam_score >= 70 ? 'danger' : 'emerald'}">التصنيف: ${escapeHtml(hit.category)}</span>
        <span class="badge blue">المنطقة: ${escapeHtml(hit.city)}</span>
        ${hit.verified ? '<span class="badge gold">✔ رقم رسمي موثق</span>' : ''}
      </div>
    `;
  } else {
    box.textContent = `الرقم ${n} غير موجود في العينة المحلية — اربط رابط Cloudflare Worker API للبحث السحابي الكامل.`;
  }
});

document.getElementById('btn-my-tags')?.addEventListener('click', async () => {
  const phone = document.getElementById('lookup-phone-input').value.trim();
  const box = document.getElementById('lookup-result');
  const api = getApiBase();
  if (!api) {
    box.textContent = 'لعرض الناس مسمياك إيه ومن بحث عنك (محمية بمصادقة ملكية الحساب)، استخدم التطبيق على أندرويد أو اربط رابط Cloudflare Workers API.';
    return;
  }
  const res = await fetch(`${api}/api/v1/my-tags?phone=${encodeURIComponent(phone)}`);
  const pre = document.createElement('pre');
  pre.textContent = JSON.stringify(await res.json(), null, 2);
  box.replaceChildren(pre);
});

document.getElementById('ds-file')?.addEventListener('change', async (ev) => {
  const file = ev.target.files?.[0];
  if (!file) return;
  document.getElementById('ds-paste').value = await file.text();
});

function previewFiltered() {
  const text = document.getElementById('ds-paste').value;
  const country = document.getElementById('ds-country').value;
  const rawRows = parseCsvOrJson(text);
  const { records, stats } = runBrowserAiFilter(rawRows, country);
  lastFilteredRecords = records;

  const statsEl = document.getElementById('ai-filter-stats');
  statsEl.classList.remove('hidden');
  statsEl.innerHTML = `
    <div class="stat-box"><strong>${Number(stats.raw)}</strong>إجمالي السجلات</div>
    <div class="stat-box"><strong>${Number(stats.clean)}</strong>سجلات نظيفة مقبولة</div>
    <div class="stat-box"><strong>${Number(stats.rejected)}</strong>مرفوضة (ألفاظ/تالف)</div>
    <div class="stat-box"><strong>${Number(stats.duplicates)}</strong>مكررات تم دمجها</div>
    <div class="stat-box danger"><strong>${Number(stats.flaggedScam)}</strong>نصب منتحل تم كشفه آلياً</div>
  `;

  const previewEl = document.getElementById('ai-filter-preview');
  previewEl.innerHTML = `
    <table>
      <thead>
        <tr><th>الرقم (E.164)</th><th>الاسم</th><th>التصنيف الآلي</th><th>المدينة</th><th>درجة الخطر</th></tr>
      </thead>
      <tbody>
        ${records.slice(0, 50).map((r) => `
          <tr>
            <td>${escapeHtml(r.phone)}</td>
            <td>${escapeHtml(r.name_ar)}</td>
            <td><span class="badge ${r.category === 'scam' ? 'danger' : 'emerald'}">${escapeHtml(r.category)}</span></td>
            <td>${escapeHtml(r.city)}</td>
            <td>${Number(r.spam_score)}%</td>
          </tr>
        `).join('')}
      </tbody>
    </table>
  `;
  return { records, stats };
}

document.getElementById('btn-run-local-ai-filter')?.addEventListener('click', previewFiltered);

document.getElementById('btn-export-delta')?.addEventListener('click', () => {
  if (!lastFilteredRecords.length) previewFiltered();
  const blob = new Blob([JSON.stringify({ generated_at: Math.floor(Date.now() / 1000), records: lastFilteredRecords }, null, 2)], { type: 'application/json' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = 'kashif-filtered-delta-pack.json';
  a.click();
});

document.getElementById('btn-upload-dataset')?.addEventListener('click', async () => {
  const { records } = previewFiltered();
  const api = getApiBase();
  const token = document.getElementById('admin-token').value.trim();
  const name = document.getElementById('ds-name').value.trim();
  const country = document.getElementById('ds-country').value;
  if (!api || !token) {
    alert('أدخل رابط Cloudflare Workers API ومفتاح الإدارة (ADMIN_TOKEN) أولاً.');
    return;
  }
  const res = await fetch(`${api}/api/v1/admin/datasets/upload`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Admin-Token': token },
    body: JSON.stringify({ name, format: 'json', default_country: country, records }),
  });
  const data = await res.json();
  alert(res.ok ? `تم الرفع والتعميم بنجاح! عدد السجلات: ${data.ai_filter_stats?.cleanCount}` : `خطأ: ${data.error}`);
});

document.getElementById('btn-publish-app')?.addEventListener('click', async () => {
  const statusEl = document.getElementById('app-publish-status');
  const api = getApiBase();
  const payload = {
    slug: document.getElementById('app-slug').value.trim(),
    name_ar: document.getElementById('app-name-ar').value.trim(),
    latest_version: document.getElementById('app-version').value.trim(),
    version_code: parseInt(document.getElementById('app-vcode').value || '1', 10),
    tagline_ar: document.getElementById('app-tagline').value.trim(),
    virustotal_url: document.getElementById('app-vt').value.trim(),
    changelog_ar: document.getElementById('app-changelog').value.trim(),
  };
  if (!api) {
    const pre = document.createElement('pre');
    pre.textContent = JSON.stringify(payload, null, 2);
    statusEl.replaceChildren(pre);
    return;
  }
  const token = document.getElementById('admin-token').value.trim();
  const res = await fetch(`${api}/api/v1/admin/store/apps`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Admin-Token': token },
    body: JSON.stringify(payload),
  });
  const pre = document.createElement('pre');
  pre.textContent = JSON.stringify(await res.json(), null, 2);
  statusEl.replaceChildren(pre);
});

async function loadAdminAnalyticsAndQueue() {
  const api = getApiBase();
  const token = document.getElementById('admin-token')?.value?.trim() || '';
  const statsEl = document.getElementById('admin-analytics-stats');
  const topEl = document.getElementById('admin-top-tables');
  const listEl = document.getElementById('admin-submissions-list');
  if (!api || !token) {
    statsEl.innerHTML = '<div class="stat-box">أدخل رابط Cloudflare API ومفتاح الإدارة (ADMIN_TOKEN) أولاً</div>';
    return;
  }
  const headers = { 'X-Admin-Token': token };
  const [aRes, sRes] = await Promise.all([
    fetch(`${api}/api/v1/admin/analytics`, { headers }),
    fetch(`${api}/api/v1/admin/submissions?status=pending`, { headers }),
  ]);
  const aData = await aRes.json();
  const sData = await sRes.json();
  const s = aData.summary || {};

  statsEl.innerHTML = `
    <div class="stat-box"><strong>${Number(s.total_callers ?? 0)}</strong>إجمالي الأرقام</div>
    <div class="stat-box"><strong>${Number(s.verified_callers ?? 0)}</strong>أنشطة موثّقة</div>
    <div class="stat-box danger"><strong>${Number(s.flagged_scams ?? 0)}</strong>أرقام احتيال مرصودة</div>
    <div class="stat-box"><strong>${Number(s.total_lookups ?? 0)}</strong>عمليات بحث</div>
    <div class="stat-box"><strong>${Number(s.active_family_links ?? 0)}</strong>روابط درع العائلة</div>
    <div class="stat-box"><strong>${Number(s.pending_submissions ?? 0)}</strong>طلبات بانتظار المراجعة</div>
  `;

  topEl.innerHTML = `
    <h4>🔥 أكثر أرقام النصب إبلاغاً</h4>
    <table>
      <thead><tr><th>الرقم</th><th>الاسم / الوصف</th><th>بلاغات / خطر</th></tr></thead>
      <tbody>
        ${(aData.top_reported_scams || []).map((r) => `<tr><td>${escapeHtml(r.phone)}</td><td>${escapeHtml(r.name_ar || '-')}</td><td>${Number(r.report_count)} بلاغ (${Number(r.spam_score)}%)</td></tr>`).join('')}
      </tbody>
    </table>
  `;

  const subs = sData.submissions || [];
  listEl.innerHTML = subs.length === 0
    ? '<p class="muted">لا توجد طلبات معلّقة حالياً ✅</p>'
    : `<table>
        <thead><tr><th>النوع</th><th>الرقم</th><th>الاسم / الملاحظة</th><th>المصدر</th><th>قرار الإدارة</th></tr></thead>
        <tbody>
          ${subs.map((sub) => `
            <tr>
              <td>${escapeHtml(sub.submission_type)}</td>
              <td>${escapeHtml(sub.phone)}</td>
              <td>${escapeHtml(sub.name_ar || sub.notes || '-')} (${escapeHtml(sub.city || '')})</td>
              <td>${escapeHtml(sub.source_channel)}</td>
              <td>
                <button class="btn primary" data-review-id="${escapeHtml(sub.id)}" data-decision="approved">✅ موافقة</button>
                <button class="btn secondary" data-review-id="${escapeHtml(sub.id)}" data-decision="rejected">❌ رفض</button>
              </td>
            </tr>
          `).join('')}
        </tbody>
      </table>`;

  listEl.querySelectorAll('[data-review-id]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      await fetch(`${api}/api/v1/admin/submissions/review`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Admin-Token': token },
        body: JSON.stringify({ submission_id: btn.dataset.reviewId, decision: btn.dataset.decision }),
      });
      loadAdminAnalyticsAndQueue();
    });
  });
}

document.getElementById('btn-load-analytics')?.addEventListener('click', loadAdminAnalyticsAndQueue);

renderCatalog(BUILTIN_APPS);
