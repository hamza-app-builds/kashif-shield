/**
 * Kashif Shield — Cloudflare Workers Zero-Cost Scalable API
 * Bindings: DB (D1), LOOKUP_CACHE (KV), ASSETS_BUCKET (R2), ADMIN_TOKEN, FCM_SERVER_KEY
 */

import {
  cleanDisplayName,
  inferCarrierAndCity,
  inferCountry,
  isJunkOrProfane,
  normalizeArabic,
  normalizePhone,
  parseDelimitedText,
  runAutonomousAiDatasetFilter,
} from './lib/aiFilter.js';
import {
  checkRateLimit,
  generateNumericOtp,
  getAuthenticatedUser,
  getRequiredJwtSecret,
  isAdminAuthorized as checkAdminSecret,
  randomHex,
  sha256Hex,
  signDeviceToken,
  timingSafeEqualStr,
} from './lib/security.js';
import { handleTelegramWebhook } from './lib/telegramBot.js';

const CORS_HEADERS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type, Authorization, X-Admin-Token, X-App-Slug, X-App-Version',
};

function jsonResponse(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function nowSec() {
  return Math.floor(Date.now() / 1000);
}

async function bumpDirectoryCacheVersion(env) {
  if (!env.LOOKUP_CACHE) return;
  try {
    await env.LOOKUP_CACHE.put('directory:version', randomId('dv'), { expirationTtl: 86400 });
  } catch {
    // Cache is an optimization only; D1 remains authoritative if the free KV quota is exhausted.
  }
}

function randomId(prefix) {
  return `${prefix}_${randomHex(8)}`;
}

function randomPairingCode() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => chars[b % chars.length]).join('');
}

function isAdminAuthorized(request, env) {
  const res = checkAdminSecret(request, env);
  return res.ok;
}

function requireAdminError(request, env) {
  const res = checkAdminSecret(request, env);
  if (res.misconfigured) {
    return jsonResponse({ error: 'الخادم غير مهيأ — يجب ضبط ADMIN_TOKEN عبر wrangler secret put ADMIN_TOKEN' }, 503);
  }
  if (!res.ok) {
    return jsonResponse({ error: 'غير مصرح — مفتاح الإدارة غير صالح' }, 401);
  }
  return null;
}

/**
 * Row-Level BOLA/IDOR Ownership Verification:
 * Verifies valid signed Bearer token AND confirms user.phone === targetPhone.
 */
async function requireOwnerError(request, env, targetPhone) {
  if (env.REQUIRE_DEVICE_AUTH === '0') return null; // Explicit test/dev opt-out only
  const user = await getAuthenticatedUser(request, env);
  if (!user) {
    return jsonResponse({ error: 'مطلوب توثيق الحساب والجهاز (Authorization: Bearer Token)' }, 401);
  }
  if (targetPhone && user.phone !== targetPhone) {
    return jsonResponse({ error: 'ممنوع الوصول (403) — لا تملك صلاحية على هذا الرقم أو العلاقة العائلية' }, 403);
  }
  return null;
}

async function sendFcmPush(env, token, payload) {
  if (!token || !env.FCM_SERVER_KEY) return false;
  try {
    const res = await fetch('https://fcm.googleapis.com/fcm/send', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `key=${env.FCM_SERVER_KEY}`,
      },
      body: JSON.stringify({ to: token, priority: 'high', data: payload }),
    });
    return res.ok;
  } catch {
    return false;
  }
}

async function handleLookup(request, env, url) {
  const rawPhone = url.searchParams.get('phone') || '';
  const defaultCountry = url.searchParams.get('country') || env.DEFAULT_COUNTRY || 'EG';
  const viewerRaw = url.searchParams.get('viewer') || '';
  const viewerName = cleanDisplayName(url.searchParams.get('viewer_name') || '');
  const ghostMode = url.searchParams.get('ghost') === '1' ? 1 : 0;

  const norm = normalizePhone(rawPhone, defaultCountry);
  if (!norm) return jsonResponse({ error: 'رقم هاتف غير صالح' }, 400);

  const phone = norm.phone;
  const cacheVersion = env.LOOKUP_CACHE
    ? ((await env.LOOKUP_CACHE.get('directory:version')) || 'seed-v1')
    : 'no-cache';
  const cacheKey = `lookup:${cacheVersion}:${phone}`;

  // Record lookup event (respecting Ghost Mode!)
  if (viewerRaw) {
    const viewerNorm = normalizePhone(viewerRaw, defaultCountry);
    if (viewerNorm && viewerNorm.phone !== phone) {
      await env.DB.prepare(
        `INSERT INTO lookup_events (target_phone, viewer_phone, viewer_name, ghost_mode, created_at)
         VALUES (?, ?, ?, ?, ?)`
      )
        .bind(phone, viewerNorm.phone, viewerName, ghostMode, nowSec())
        .run();
    }
  }

  // 1) Edge KV Cache (<25ms latency in Cairo/MENA)
  if (env.LOOKUP_CACHE) {
    const cached = await env.LOOKUP_CACHE.get(cacheKey, 'json');
    if (cached) {
      return jsonResponse({ ...cached, cache_hit: true });
    }
  }

  // 2) Query D1 database
  const record = await env.DB.prepare(`SELECT * FROM phone_records WHERE phone = ?`).bind(phone).first();
  if (record && record.unlisted === 1) {
    return jsonResponse({
      phone,
      found: false,
      unlisted: true,
      ...inferCarrierAndCity(phone),
      ...inferCountry(phone),
    });
  }

  const tagsRes = await env.DB.prepare(
    `SELECT tag_text, COUNT(*) AS cnt, MAX(created_at) AS last_seen
     FROM contact_tags
     WHERE phone = ? AND is_offensive = 0
     GROUP BY normalized_tag
     ORDER BY cnt DESC, last_seen DESC
     LIMIT 12`
  )
    .bind(phone)
    .all();

  const { carrier, city } = inferCarrierAndCity(phone, record?.city || '');
  const { country, countryNameAr } = inferCountry(phone);

  const result = {
    phone,
    found: Boolean(record || (tagsRes.results && tagsRes.results.length > 0)),
    country: record?.country || country,
    country_name_ar: countryNameAr,
    name_ar: record?.name_ar || (tagsRes.results?.[0]?.tag_text ?? ''),
    name_en: record?.name_en || '',
    category: record?.category || 'personal',
    carrier: record?.carrier || carrier,
    city: record?.city || city,
    address: record?.address || '',
    website: record?.website || '',
    email: record?.email || '',
    avatar_url: record?.avatar_url || '',
    social: safeJsonParse(record?.social_json, {}),
    verified: Boolean(record?.verified),
    trust_score: record?.trust_score ?? 0.5,
    spam_score: record?.spam_score ?? 0,
    report_count: record?.report_count ?? 0,
    tags: (tagsRes.results || []).map((t) => ({ text: t.tag_text, count: t.cnt })),
    whatsapp_url: phone.startsWith('+') ? `https://wa.me/${phone.slice(1)}` : '',
    telegram_url: phone.startsWith('+') ? `https://t.me/${phone}` : '',
    cache_hit: false,
  };

  if (env.LOOKUP_CACHE && result.found) {
    try {
      await env.LOOKUP_CACHE.put(cacheKey, JSON.stringify(result), { expirationTtl: 900 });
    } catch {
      // Never fail caller lookup because the optional free-tier cache is full.
    }
  }

  return jsonResponse(result);
}

async function handleMyTags(request, env, url) {
  const rawPhone = url.searchParams.get('phone') || '';
  const norm = normalizePhone(rawPhone, env.DEFAULT_COUNTRY || 'EG');
  if (!norm) return jsonResponse({ error: 'رقم هاتف غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const phone = norm.phone;
  const tagsRes = await env.DB.prepare(
    `SELECT tag_text, COUNT(*) AS cnt, MAX(created_at) AS last_seen
     FROM contact_tags
     WHERE phone = ? AND is_offensive = 0
     GROUP BY normalized_tag
     ORDER BY cnt DESC, last_seen DESC
     LIMIT 50`
  )
    .bind(phone)
    .all();

  const viewersRes = await env.DB.prepare(
    `SELECT viewer_phone, viewer_name, created_at
     FROM lookup_events
     WHERE target_phone = ? AND ghost_mode = 0
     ORDER BY created_at DESC
     LIMIT 25`
  )
    .bind(phone)
    .all();

  const ghostCountRow = await env.DB.prepare(
    `SELECT COUNT(*) AS cnt FROM lookup_events WHERE target_phone = ? AND ghost_mode = 1`
  )
    .bind(phone)
    .first();

  return jsonResponse({
    phone,
    total_tags: (tagsRes.results || []).length,
    tags: (tagsRes.results || []).map((t) => ({
      text: t.tag_text,
      count: t.cnt,
      last_seen: t.last_seen,
    })),
    who_searched_me: viewersRes.results || [],
    anonymous_searches_count: ghostCountRow?.cnt ?? 0,
  });
}

async function handleReportOrTag(request, env) {
  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  if (!norm) return jsonResponse({ error: 'رقم هاتف غير صالح' }, 400);

  const phone = norm.phone;
  const now = nowSec();
  const contributorHash = await sha256Hex(String(body.reporter_phone || body.device_id || 'anon'));
  const suggestedName = cleanDisplayName(body.name || '');
  const isSpam = Boolean(body.is_spam);
  const category = String(body.category || (isSpam ? 'scam' : 'personal')).toLowerCase();

  let tagSaved = false;
  if (suggestedName && !isJunkOrProfane(suggestedName)) {
    const normTag = normalizeArabic(suggestedName);
    await env.DB.prepare(
      `INSERT OR IGNORE INTO contact_tags (phone, tag_text, normalized_tag, contributor_hash, trust_weight, is_offensive, created_at)
       VALUES (?, ?, ?, ?, 1.0, 0, ?)`
    )
      .bind(phone, suggestedName, normTag, contributorHash, now)
      .run();
    tagSaved = true;
  }

  const existing = await env.DB.prepare(`SELECT * FROM phone_records WHERE phone = ?`).bind(phone).first();
  const { carrier, city } = inferCarrierAndCity(phone, existing?.city || '');

  if (existing) {
    const newReports = (existing.report_count || 0) + (isSpam ? 1 : 0);
    const newSpam = isSpam ? Math.min(100, Math.max(existing.spam_score || 0, 55) + 12) : existing.spam_score || 0;
    const newName = existing.verified ? existing.name_ar : (existing.name_ar || suggestedName);
    await env.DB.prepare(
      `UPDATE phone_records
       SET name_ar = ?, category = ?, spam_score = ?, report_count = ?, updated_at = ?
       WHERE phone = ?`
    )
      .bind(newName, isSpam && !existing.verified ? 'scam' : existing.category, newSpam, newReports, now, phone)
      .run();
  } else {
    await env.DB.prepare(
      `INSERT INTO phone_records
       (phone, country, name_ar, name_en, category, carrier, city, verified, trust_score, spam_score, report_count, dataset_id, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, 0, 0.72, ?, ?, 'community', ?)`
    )
      .bind(
        phone,
        norm.country,
        suggestedName || (isSpam ? 'رقم مزعج / محتال محتمل' : ''),
        suggestedName,
        category,
        carrier,
        city,
        isSpam ? 70 : 0,
        isSpam ? 1 : 0,
        now
      )
      .run();
  }

  await bumpDirectoryCacheVersion(env);
  return jsonResponse({ ok: true, phone, tag_saved: tagSaved });
}

async function handleCommunitySync(request, env) {
  const body = await request.json();
  if (body.explicit_consent !== true) {
    return jsonResponse({ error: 'يتطلب موافقة المستخدم الصريحة (Opt-In Consent)' }, 400);
  }
  const contacts = Array.isArray(body.contacts) ? body.contacts.slice(0, 500) : [];
  const contributorHash = await sha256Hex(String(body.user_phone || body.device_id || 'member'));
  const now = nowSec();
  let accepted = 0;
  let filteredOut = 0;

  for (const c of contacts) {
    const norm = normalizePhone(c.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
    const cleanName = cleanDisplayName(c.name || '');
    if (!norm || isJunkOrProfane(cleanName)) {
      filteredOut += 1;
      continue;
    }
    await env.DB.prepare(
      `INSERT OR IGNORE INTO contact_tags (phone, tag_text, normalized_tag, contributor_hash, trust_weight, is_offensive, created_at)
       VALUES (?, ?, ?, ?, 1.0, 0, ?)`
    )
      .bind(norm.phone, cleanName, normalizeArabic(cleanName), contributorHash, now)
      .run();
    accepted += 1;
  }

  if (accepted > 0) await bumpDirectoryCacheVersion(env);
  return jsonResponse({ ok: true, accepted, filtered_out: filteredOut });
}

async function handleProfileUpdate(request, env) {
  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  if (!norm) return jsonResponse({ error: 'رقم هاتف غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const phone = norm.phone;
  const nameAr = cleanDisplayName(body.name_ar || body.name || '');
  const { carrier, city } = inferCarrierAndCity(phone, cleanDisplayName(body.city || ''));
  const socialJson = JSON.stringify(body.social || {});
  const now = nowSec();

  await env.DB.prepare(
    `INSERT INTO phone_records
     (phone, country, name_ar, name_en, category, carrier, city, address, website, email, avatar_url, social_json, verified, trust_score, spam_score, dataset_id, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0.85, 0, 'self_profile', ?)
     ON CONFLICT(phone) DO UPDATE SET
       name_ar = excluded.name_ar,
       name_en = excluded.name_en,
       city = excluded.city,
       address = excluded.address,
       website = excluded.website,
       email = excluded.email,
       avatar_url = excluded.avatar_url,
       social_json = excluded.social_json,
       unlisted = 0,
       updated_at = excluded.updated_at`
  )
    .bind(
      phone,
      norm.country,
      nameAr,
      cleanDisplayName(body.name_en || nameAr),
      String(body.category || 'personal'),
      carrier,
      city,
      cleanDisplayName(body.address || ''),
      String(body.website || '').slice(0, 160),
      String(body.email || '').slice(0, 120),
      String(body.avatar_url || '').slice(0, 240),
      socialJson,
      now
    )
    .run();

  await bumpDirectoryCacheVersion(env);
  return jsonResponse({ ok: true, phone });
}

async function handleUnlist(request, env) {
  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  if (!norm) return jsonResponse({ error: 'رقم هاتف غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const now = nowSec();
  await env.DB.prepare(
    `INSERT INTO phone_records (phone, country, unlisted, dataset_id, updated_at)
     VALUES (?, ?, 1, 'privacy_unlist', ?)
     ON CONFLICT(phone) DO UPDATE SET unlisted = 1, updated_at = excluded.updated_at`
  )
    .bind(norm.phone, norm.country, now)
    .run();
  await bumpDirectoryCacheVersion(env);
  return jsonResponse({ ok: true, phone: norm.phone, unlisted: true });
}

/**
 * Admin External Database Upload + Autonomous AI Filter + Automatic Global Sync (D1 + R2 Delta Pack)
 */
function readAdminDatasetRows(body, env) {
  const format = String(body.format || 'json').toLowerCase();
  const defaultCountry = String(body.default_country || env.DEFAULT_COUNTRY || 'EG').toUpperCase();
  let rawRows = [];
  if (Array.isArray(body.records)) {
    rawRows = body.records;
  } else if (format === 'csv') {
    rawRows = parseDelimitedText(body.content || '', ',');
  } else if (format === 'tsv') {
    rawRows = parseDelimitedText(body.content || '', '\\t');
  } else if (format === 'json') {
    const parsed = safeJsonParse(body.content || '[]', []);
    rawRows = Array.isArray(parsed) ? parsed : (Array.isArray(parsed?.records) ? parsed.records : []);
  }
  if (!['csv', 'tsv', 'json'].includes(format)) {
    return { error: 'الصيغ المدعومة هي CSV وTSV وJSON فقط بعد استخراج جداول SQLite إلى سجلات.' };
  }
  if (!Array.isArray(rawRows) || rawRows.length === 0) return { error: 'لا توجد سجلات صالحة داخل الملف المرفوع' };
  if (rawRows.length > 2000) return { error: 'الحد الأقصى 2,000 سجل في الدفعة الواحدة؛ قسّم القاعدة إلى دفعات أصغر.' };
  if (JSON.stringify(rawRows).length > 5_000_000) return { error: 'حجم البيانات بعد التحويل أكبر من 5 ميجابايت؛ قسّم القاعدة.' };
  const name = cleanDisplayName(body.name || '');
  const source = String(body.source || '').trim().slice(0, 500);
  const license = String(body.license || '').trim().slice(0, 300);
  if (!name || !source || !license) return { error: 'اسم القاعدة والمصدر والترخيص حقول إلزامية.' };
  return { rawRows, format, defaultCountry, name, source, license };
}

async function publishCurrentDirectorySnapshot(env, datasetId, datasetName) {
  if (!env.ASSETS_BUCKET) return { published: false, building: false, count: 0, reason: 'R2 unavailable' };
  const totalRow = await env.DB.prepare(
    'SELECT COUNT(*) AS total FROM phone_records WHERE unlisted = 0'
  ).first();
  const total = Number(totalRow?.total) || 0;
  const maxRecords = 100000;
  const pageSize = 2000;
  if (total > maxRecords) {
    return { published: false, building: false, count: total, limit: maxRecords, reason: 'directory exceeds paged snapshot safety limit' };
  }

  const snapshotId = randomId('snap');
  const state = {
    snapshot_id: snapshotId,
    dataset_id: datasetId || 'directory_snapshot',
    name: datasetName || 'Kashif Shield Global Directory',
    created_at: nowSec(),
    count: total,
    page_size: pageSize,
    page_count: Math.ceil(total / pageSize),
    next_page: 0,
    cursor: '',
    written: 0,
    building: true,
    published: false,
  };
  await env.ASSETS_BUCKET.put(`delta-packs/${snapshotId}/build-state.json`, JSON.stringify(state), {
    httpMetadata: { contentType: 'application/json', cacheControl: 'no-store' }
  });

  if (state.page_count === 0) {
    const manifest = {
      manifest: true, snapshot: true, snapshot_id: snapshotId,
      generated_at: nowSec(), count: 0, page_size: pageSize, page_count: 0,
      pages_key_prefix: `delta-packs/${snapshotId}/`,
    };
    const body = JSON.stringify(manifest);
    await env.ASSETS_BUCKET.put(`delta-packs/${snapshotId}/manifest.json`, body);
    await env.ASSETS_BUCKET.put('delta-packs/latest-manifest.json', body);
    const legacy = { dataset_id: state.dataset_id, name: state.name, generated_at: manifest.generated_at,
      count: 0, records: [], snapshot: true, truncated_at_10000: false, manifest_available: true };
    await env.ASSETS_BUCKET.put('delta-packs/latest.json', JSON.stringify(legacy));
    await env.ASSETS_BUCKET.put('delta-packs/snapshot.json', JSON.stringify(legacy));
    state.building = false;
    state.published = true;
    state.completed_at = nowSec();
    await env.ASSETS_BUCKET.put(`delta-packs/${snapshotId}/build-state.json`, JSON.stringify(state));
  }
  return state;
}

async function advanceDirectorySnapshotBuild(env, snapshotId) {
  if (!env.ASSETS_BUCKET) return { error: 'R2 غير مربوط بالخادم' };
  if (!/^[A-Za-z0-9_-]{1,80}$/.test(snapshotId || '')) return { error: 'معرّف لقطة غير صالح' };
  const stateKey = `delta-packs/${snapshotId}/build-state.json`;
  const stateObj = await env.ASSETS_BUCKET.get(stateKey);
  if (!stateObj) return { error: 'مهمة بناء اللقطة غير موجودة' };
  const state = safeJsonParse(await new Response(stateObj.body).text(), null);
  if (!state || state.snapshot_id !== snapshotId) return { error: 'حالة بناء اللقطة غير صالحة' };
  if (state.published) return state;
  if (!state.building) return { error: state.error || 'مهمة بناء اللقطة متوقفة' };

  const result = await env.DB.prepare(
    `SELECT phone, country, name_ar, name_en, category, carrier, city, address, website, email, verified, trust_score, spam_score, report_count, updated_at
     FROM phone_records
     WHERE unlisted = 0 AND phone > ?
     ORDER BY phone
     LIMIT ?`
  ).bind(state.cursor || '', state.page_size).all();
  const records = result.results || [];
  if (!records.length) {
    state.building = false;
    state.error = 'تغير عدد السجلات أثناء بناء اللقطة؛ لم يتم نشر نسخة غير مكتملة. ابدأ إعادة البناء.';
    await env.ASSETS_BUCKET.put(stateKey, JSON.stringify(state));
    return { error: state.error, state };
  }

  const pageIndex = state.next_page;
  const pagePack = {
    snapshot_id: snapshotId,
    page_index: pageIndex,
    page_count: state.page_count,
    generated_at: state.created_at,
    count: records.length,
    records,
    snapshot: true,
  };
  await env.ASSETS_BUCKET.put(
    `delta-packs/${snapshotId}/page-${String(pageIndex).padStart(5, '0')}.json`,
    JSON.stringify(pagePack),
    { httpMetadata: { contentType: 'application/json', cacheControl: 'public, max-age=31536000, immutable' } }
  );
  state.cursor = String(records[records.length - 1].phone || '');
  state.next_page++;
  state.written += records.length;

  if (state.next_page >= state.page_count) {
    const currentTotalRow = await env.DB.prepare(
      'SELECT COUNT(*) AS total FROM phone_records WHERE unlisted = 0'
    ).first();
    const currentTotal = Number(currentTotalRow?.total) || 0;
    if (state.written !== state.count || currentTotal !== state.count) {
      state.building = false;
      state.error = 'تغير الدليل أثناء بناء اللقطة؛ لم يتم نشر نسخة غير متطابقة. أعد بناء اللقطة.';
      await env.ASSETS_BUCKET.put(stateKey, JSON.stringify(state));
      return { error: state.error, state };
    }

    const manifest = {
      manifest: true, snapshot: true, snapshot_id: snapshotId,
      generated_at: nowSec(), count: state.count, page_size: state.page_size,
      page_count: state.page_count, pages_key_prefix: `delta-packs/${snapshotId}/`,
    };
    const manifestBody = JSON.stringify(manifest);
    await env.ASSETS_BUCKET.put(`delta-packs/${snapshotId}/manifest.json`, manifestBody, {
      httpMetadata: { contentType: 'application/json', cacheControl: 'public, max-age=31536000, immutable' }
    });
    // Publish the current pointer only after every page and the immutable manifest are ready.
    await env.ASSETS_BUCKET.put('delta-packs/latest-manifest.json', manifestBody, {
      httpMetadata: { contentType: 'application/json', cacheControl: 'public, max-age=60' }
    });

    const legacyResult = await env.DB.prepare(
      `SELECT phone, country, name_ar, name_en, category, carrier, city, address, website, email, verified, trust_score, spam_score, report_count, updated_at
       FROM phone_records WHERE unlisted = 0 ORDER BY phone LIMIT 10000`
    ).all();
    const legacyRecords = legacyResult.results || [];
    const legacy = {
      dataset_id: state.dataset_id, name: state.name, generated_at: manifest.generated_at,
      count: legacyRecords.length, records: legacyRecords, snapshot: true,
      truncated_at_10000: state.count > legacyRecords.length, manifest_available: true,
    };
    await env.ASSETS_BUCKET.put('delta-packs/latest.json', JSON.stringify(legacy), {
      httpMetadata: { contentType: 'application/json', cacheControl: 'public, max-age=300' }
    });
    await env.ASSETS_BUCKET.put('delta-packs/snapshot.json', JSON.stringify(legacy), {
      httpMetadata: { contentType: 'application/json' }
    });
    state.building = false;
    state.published = true;
    state.completed_at = nowSec();
  }

  await env.ASSETS_BUCKET.put(stateKey, JSON.stringify(state), {
    httpMetadata: { contentType: 'application/json', cacheControl: 'no-store' }
  });
  return state;
}

async function handleAdminDatasetPreview(request, env) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  let body;
  try { body = await request.json(); } catch { return jsonResponse({ error: 'صيغة الطلب JSON غير صحيحة' }, 400); }
  const input = readAdminDatasetRows(body, env);
  if (input.error) return jsonResponse({ error: input.error }, 400);
  const datasetId = 'preview';
  const { records, stats } = runAutonomousAiDatasetFilter(input.rawRows, {
    defaultCountry: input.defaultCountry,
    datasetId,
  });
  return jsonResponse({
    ok: true,
    name: input.name,
    source: input.source,
    license: input.license,
    stats,
    sample: records.slice(0, 20),
    checksum: await sha256Hex(JSON.stringify(records)),
    publishable: records.length > 0,
  });
}

async function handleAdminDatasetUpload(request, env) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  if (!env.ASSETS_BUCKET) return jsonResponse({ error: 'يلزم ربط R2 قبل نشر قاعدة بيانات للعملاء؛ لم يتم حفظ أي تغيير.' }, 503);
  let body;
  try { body = await request.json(); } catch { return jsonResponse({ error: 'صيغة الطلب JSON غير صحيحة' }, 400); }
  const input = readAdminDatasetRows(body, env);
  if (input.error) return jsonResponse({ error: input.error }, 400);

  const datasetId = randomId('ds');
  const { records, stats } = runAutonomousAiDatasetFilter(input.rawRows, {
    defaultCountry: input.defaultCountry,
    datasetId,
  });
  if (!records.length) return jsonResponse({ error: 'لم ينتج الفلتر أي سجل صالح؛ لم يتم النشر.' }, 422);

  const checksum = await sha256Hex(JSON.stringify(records));
  const now = nowSec();
  const previousByPhone = new Map();
  let newUniqueCount = 0;

  // Batch indexed lookups in groups of 100 to stay below D1's bound-parameter cap.
  for (let offset = 0; offset < records.length; offset += 100) {
    const group = records.slice(offset, offset + 100);
    const placeholders = group.map(() => '?').join(',');
    const previousRows = await env.DB.prepare(
      `SELECT * FROM phone_records WHERE phone IN (${placeholders})`
    ).bind(...group.map(r => r.phone)).all();
    const found = new Map((previousRows.results || []).map(row => [row.phone, row]));
    for (const r of group) {
      const previous = found.get(r.phone) || null;
      previousByPhone.set(r.phone, previous);
      if (!previous) newUniqueCount++;
    }
  }

  const totalBefore = await env.DB.prepare('SELECT COUNT(*) AS total FROM phone_records WHERE unlisted = 0').first();
  if ((Number(totalBefore?.total) || 0) + newUniqueCount > 100000) {
    return jsonResponse({
      error: 'تجاوزت القاعدة الحد الآمن الحالي للمزامنة المجزأة (100,000 سجل). لم يتم حفظ أي تغيير.',
      current_count: Number(totalBefore?.total) || 0,
      new_records: newUniqueCount,
      limit: 100000,
    }, 409);
  }

  const statements = [];
  const upsertColumns = '(phone, country, name_ar, name_en, category, carrier, city, address, website, email, verified, trust_score, spam_score, dataset_id, updated_at)';
  const upsertSql = `INSERT INTO phone_records ${upsertColumns}
    VALUES %VALUES%
    ON CONFLICT(phone) DO UPDATE SET
      name_ar = CASE WHEN phone_records.verified = 1 AND excluded.verified = 0 THEN phone_records.name_ar ELSE excluded.name_ar END,
      name_en = CASE WHEN excluded.name_en = '' THEN phone_records.name_en ELSE excluded.name_en END,
      category = excluded.category,
      carrier = CASE WHEN excluded.carrier = '' THEN phone_records.carrier ELSE excluded.carrier END,
      city = CASE WHEN excluded.city = '' THEN phone_records.city ELSE excluded.city END,
      address = CASE WHEN excluded.address = '' THEN phone_records.address ELSE excluded.address END,
      website = CASE WHEN excluded.website = '' THEN phone_records.website ELSE excluded.website END,
      email = CASE WHEN excluded.email = '' THEN phone_records.email ELSE excluded.email END,
      verified = MAX(phone_records.verified, excluded.verified),
      trust_score = MAX(phone_records.trust_score, excluded.trust_score),
      spam_score = MAX(phone_records.spam_score, excluded.spam_score),
      dataset_id = excluded.dataset_id,
      updated_at = excluded.updated_at`;

  // Six records per multi-row statement keeps each SQL statement under D1's 100-parameter limit.
  for (let offset = 0; offset < records.length; offset += 6) {
    const group = records.slice(offset, offset + 6);
    const historyValues = group.map(() => '(?, ?, ?)').join(',');
    const historyParams = [];
    const upsertValues = group.map(() => '(' + Array(15).fill('?').join(',') + ')').join(',');
    const upsertParams = [];
    for (const r of group) {
      const previous = previousByPhone.get(r.phone);
      historyParams.push(datasetId, r.phone, previous ? JSON.stringify(previous) : null);
      upsertParams.push(
        r.phone, r.country, r.name_ar, r.name_en, r.category, r.carrier || '', r.city || '',
        r.address || '', r.website || '', r.email || '', r.verified ? 1 : 0,
        r.trust_score ?? 0.7, r.spam_score ?? 0, datasetId, now
      );
    }
    statements.push(env.DB.prepare(
      `INSERT INTO dataset_record_history (dataset_id, phone, previous_json) VALUES ${historyValues}`
    ).bind(...historyParams));
    statements.push(env.DB.prepare(upsertSql.replace('%VALUES%', upsertValues)).bind(...upsertParams));
  }

  // Include dataset provenance in the same atomic D1 batch as its records and rollback history.
  statements.push(env.DB.prepare(
    `INSERT INTO datasets
     (id, name, source_type, raw_count, clean_count, rejected_count, flagged_scam_count, r2_delta_key, status, uploaded_at, source, license, checksum, published_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?, ?, ?, ?)`
  ).bind(
    datasetId, input.name, input.format, stats.rawCount, stats.cleanCount,
    stats.rejectedInvalidPhone + stats.rejectedJunkOrProfane, stats.flaggedScamCount,
    'delta-packs/snapshot.json', now, input.source, input.license, checksum, now
  ));

  await env.DB.batch(statements);

  const snapshot = await publishCurrentDirectorySnapshot(env, datasetId, input.name);
  await bumpDirectoryCacheVersion(env);
  await env.DB.prepare(
    'INSERT INTO admin_audit_logs (action, entity_type, entity_id, details_json, created_at) VALUES (?, ?, ?, ?, ?)'
  ).bind('dataset.publish', 'dataset', datasetId, JSON.stringify({
    name: input.name, source: input.source, license: input.license,
    count: records.length, checksum, snapshot_count: snapshot.count,
  }), now).run();

  return jsonResponse({
    ok: true, dataset_id: datasetId, name: input.name, checksum,
    ai_filter_stats: stats, global_snapshot: snapshot,
  });
}

async function handleAdminRebuildSnapshot(request, env) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  const snapshot = await publishCurrentDirectorySnapshot(env, 'manual_rebuild', 'Manual directory rebuild');
  if (!snapshot.building && !snapshot.published) {
    return jsonResponse({ error: 'تعذر بدء بناء لقطة المزامنة.', snapshot }, 409);
  }
  await env.DB.prepare(
    'INSERT INTO admin_audit_logs (action, entity_type, entity_id, details_json, created_at) VALUES (?, ?, ?, ?, ?)'
  ).bind('directory.rebuild.started', 'directory', snapshot.snapshot_id, JSON.stringify(snapshot), nowSec()).run();
  return jsonResponse({ ok: true, snapshot });
}

async function handleAdminSnapshotNext(request, env) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  let body;
  try { body = await request.json(); } catch { return jsonResponse({ error: 'صيغة الطلب JSON غير صحيحة' }, 400); }
  const snapshot = await advanceDirectorySnapshotBuild(env, String(body.snapshot_id || ''));
  if (snapshot.error) return jsonResponse({ error: snapshot.error, snapshot: snapshot.state || null }, 409);
  return jsonResponse({ ok: true, snapshot });
}

async function handleAdminListDatasets(request, env) {
  if (!isAdminAuthorized(request, env)) {
    return jsonResponse({ error: 'غير مصرح' }, 401);
  }
  const res = await env.DB.prepare(`SELECT * FROM datasets ORDER BY uploaded_at DESC LIMIT 50`).all();
  return jsonResponse({ datasets: res.results || [] });
}

async function handleAdminDeleteDataset(request, env, datasetId) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  if (!env.ASSETS_BUCKET) return jsonResponse({ error: 'يلزم ربط R2 قبل التراجع حتى لا تنقطع مزامنة العملاء.' }, 503);
  const dataset = await env.DB.prepare("SELECT id, name, status FROM datasets WHERE id = ?").bind(datasetId).first();
  if (!dataset) return jsonResponse({ error: 'قاعدة البيانات غير موجودة' }, 404);
  if (dataset.status === 'rolled_back') return jsonResponse({ ok: true, rolled_back: datasetId, already_rolled_back: true });

  const superseded = await env.DB.prepare(
    `SELECT COUNT(*) AS total
     FROM dataset_record_history h
     JOIN phone_records p ON p.phone = h.phone
     WHERE h.dataset_id = ? AND p.dataset_id <> ?`
  ).bind(datasetId, datasetId).first();
  if ((Number(superseded?.total) || 0) > 0) {
    return jsonResponse({
      error: 'لا يمكن التراجع عن هذه الدفعة قبل التراجع عن الدفعات الأحدث التي عدّلت بعض سجلاتها.',
      superseded_records: Number(superseded.total),
      required_order: 'الأحدث أولًا ثم الأقدم',
    }, 409);
  }
  const history = await env.DB.prepare(
    'SELECT phone, previous_json FROM dataset_record_history WHERE dataset_id = ?'
  ).bind(datasetId).all();
  let restored = 0, removed = 0, skipped = 0;
  for (const item of history.results || []) {
    const current = await env.DB.prepare('SELECT dataset_id FROM phone_records WHERE phone = ?').bind(item.phone).first();
    if (!current || current.dataset_id !== datasetId) { skipped++; continue; }
    if (!item.previous_json) {
      await env.DB.prepare('DELETE FROM phone_records WHERE phone = ? AND dataset_id = ?').bind(item.phone, datasetId).run();
      removed++;
    } else {
      const p = safeJsonParse(item.previous_json, null);
      if (!p) { skipped++; continue; }
      await env.DB.prepare(
        `INSERT OR REPLACE INTO phone_records
         (phone, country, name_ar, name_en, category, carrier, city, address, website, email, avatar_url, social_json, verified, trust_score, spam_score, report_count, unlisted, dataset_id, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        p.phone, p.country, p.name_ar, p.name_en, p.category, p.carrier, p.city, p.address,
        p.website, p.email, p.avatar_url, p.social_json, p.verified, p.trust_score,
        p.spam_score, p.report_count, p.unlisted, p.dataset_id, p.updated_at
      ).run();
      restored++;
    }
  }
  await env.DB.prepare("UPDATE datasets SET status = 'rolled_back' WHERE id = ?").bind(datasetId).run();
  const snapshot = await publishCurrentDirectorySnapshot(env, datasetId, 'Directory after rollback');
  await bumpDirectoryCacheVersion(env);
  await env.DB.prepare(
    'INSERT INTO admin_audit_logs (action, entity_type, entity_id, details_json, created_at) VALUES (?, ?, ?, ?, ?)'
  ).bind('dataset.rollback', 'dataset', datasetId, JSON.stringify({ restored, removed, skipped, snapshot_count: snapshot.count }), nowSec()).run();
  return jsonResponse({ ok: true, rolled_back: datasetId, restored, removed, skipped, global_snapshot: snapshot });
}

async function handleSyncDelta(env, url) {
  const manifestOnly = url.searchParams.get('manifest') === '1';
  const snapshotId = String(url.searchParams.get('snapshot_id') || '');
  const pageParam = url.searchParams.get('page');
  if (env.ASSETS_BUCKET && (manifestOnly || pageParam !== null)) {
    if (!manifestOnly && !/^[A-Za-z0-9_-]{1,80}$/.test(snapshotId)) {
      return jsonResponse({ error: 'معرّف نسخة المزامنة غير صالح' }, 400);
    }
    const manifestKey = manifestOnly
      ? 'delta-packs/latest-manifest.json'
      : `delta-packs/${snapshotId}/manifest.json`;
    const manifestObj = await env.ASSETS_BUCKET.get(manifestKey);
    if (!manifestObj) return jsonResponse({ error: 'نسخة المزامنة المطلوبة غير موجودة أو انتهت صلاحيتها' }, 404);
    const manifest = safeJsonParse(await new Response(manifestObj.body).text(), null);
    if (!manifest || manifest.manifest !== true || manifest.snapshot !== true) {
      return jsonResponse({ error: 'بيانات فهرس المزامنة غير صالحة' }, 503);
    }
    if (manifestOnly) {
      return jsonResponse(manifest, 200, { 'Cache-Control': 'public, max-age=60' });
    }
    if (manifest.snapshot_id !== snapshotId) {
      return jsonResponse({ error: 'معرّف نسخة المزامنة لا يطابق الفهرس' }, 400);
    }
    const pageIndex = Number(pageParam);
    if (!Number.isInteger(pageIndex) || pageIndex < 0 || pageIndex >= Number(manifest.page_count)) {
      return jsonResponse({ error: 'رقم صفحة المزامنة غير صالح' }, 400);
    }
    const key = `delta-packs/${snapshotId}/page-${String(pageIndex).padStart(5, '0')}.json`;
    const pageObj = await env.ASSETS_BUCKET.get(key);
    if (!pageObj) return jsonResponse({ error: 'صفحة المزامنة غير موجودة؛ أعد بناء اللقطة' }, 503);
    const pagePack = safeJsonParse(await new Response(pageObj.body).text(), null);
    if (!pagePack || pagePack.snapshot_id !== snapshotId || pagePack.page_index !== pageIndex || !Array.isArray(pagePack.records)) {
      return jsonResponse({ error: 'صفحة المزامنة غير مكتملة أو غير صالحة' }, 503);
    }
    return jsonResponse(pagePack, 200, { 'Cache-Control': 'public, max-age=31536000, immutable' });
  }

  if (env.ASSETS_BUCKET) {
    const obj = await env.ASSETS_BUCKET.get('delta-packs/latest.json');
    if (obj) {
      const storedPack = safeJsonParse(await new Response(obj.body).text(), null);
      if (storedPack?.snapshot === true && Array.isArray(storedPack.records)) {
        return jsonResponse(storedPack, 200, { 'Cache-Control': 'public, max-age=300' });
      }
    }
  }
  const res = await env.DB.prepare(
    `SELECT phone, country, name_ar, name_en, category, carrier, city, address, website, email, verified, trust_score, spam_score, report_count, updated_at
     FROM phone_records WHERE unlisted = 0 ORDER BY phone LIMIT 10000`
  ).all();
  return jsonResponse({
    dataset_id: 'live_d1_snapshot',
    generated_at: nowSec(),
    count: (res.results || []).length,
    records: res.results || [],
    snapshot: true,
    truncated_at_10000: (res.results || []).length === 10000,
  }, 200, { 'Cache-Control': 'public, max-age=300' });
}

/**
 * Family AI Shield Endpoints — Pairing, Real-Time Scam Alerting, Remote Hangup & Block Command
 */
async function handleFamilyPairInit(request, env) {
  const body = await request.json();
  const guardian = normalizePhone(body.guardian_phone, env.DEFAULT_COUNTRY || 'EG');
  if (!guardian) return jsonResponse({ error: 'رقم الحامي غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, guardian.phone);
  if (authErr) return authErr;

  const id = randomId('fam');
  const code = randomPairingCode();
  await env.DB.prepare(
    `INSERT INTO family_links (id, guardian_phone, guardian_name, protected_label, pairing_code, status, auto_hangup_otp, fcm_token_guardian, created_at)
     VALUES (?, ?, ?, ?, ?, 'pending', ?, ?, ?)`
  )
    .bind(
      id,
      guardian.phone,
      cleanDisplayName(body.guardian_name || 'الحامي'),
      cleanDisplayName(body.protected_label || 'الوالد / العائلة'),
      code,
      body.auto_hangup_otp === false ? 0 : 1,
      String(body.fcm_token || ''),
      nowSec()
    )
    .run();

  return jsonResponse({ ok: true, link_id: id, pairing_code: code, qr_payload: `kashif://family/pair/${code}` });
}

async function handleFamilyPairConfirm(request, env) {
  const body = await request.json();
  const code = String(body.pairing_code || '').trim().toUpperCase();
  const protectedNorm = normalizePhone(body.protected_phone, env.DEFAULT_COUNTRY || 'EG');
  if (!code || !protectedNorm) return jsonResponse({ error: 'كود الربط أو الرقم غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, protectedNorm.phone);
  if (authErr) return authErr;

  const link = await env.DB.prepare(`SELECT * FROM family_links WHERE pairing_code = ?`).bind(code).first();
  if (!link) return jsonResponse({ error: 'كود الربط غير موجود أو منتهي الصلاحية' }, 404);

  await env.DB.prepare(
    `UPDATE family_links
     SET protected_phone = ?, fcm_token_protected = ?, status = 'active'
     WHERE id = ?`
  )
    .bind(protectedNorm.phone, String(body.fcm_token || ''), link.id)
    .run();

  return jsonResponse({
    ok: true,
    link_id: link.id,
    guardian_name: link.guardian_name,
    guardian_phone: link.guardian_phone,
    auto_hangup_otp: Boolean(link.auto_hangup_otp),
  });
}

async function handleFamilyMembers(request, env, url) {
  const norm = normalizePhone(url.searchParams.get('phone') || '', env.DEFAULT_COUNTRY || 'EG');
  if (!norm) return jsonResponse({ error: 'رقم غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const asGuardian = await env.DB.prepare(
    `SELECT * FROM family_links WHERE guardian_phone = ? ORDER BY created_at DESC`
  )
    .bind(norm.phone)
    .all();
  const asProtected = await env.DB.prepare(
    `SELECT * FROM family_links WHERE protected_phone = ? AND status = 'active'`
  )
    .bind(norm.phone)
    .all();
  return jsonResponse({
    protected_devices: asGuardian.results || [],
    my_guardians: asProtected.results || [],
  });
}

async function handleFamilyAlert(request, env) {
  const body = await request.json();
  const protectedNorm = normalizePhone(body.protected_phone, env.DEFAULT_COUNTRY || 'EG');
  if (!protectedNorm) return jsonResponse({ error: 'رقم الجهاز المحمي غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, protectedNorm.phone);
  if (authErr) return authErr;

  const links = await env.DB.prepare(
    `SELECT * FROM family_links WHERE protected_phone = ? AND status = 'active'`
  )
    .bind(protectedNorm.phone)
    .all();

  const callerPhone = String(body.caller_phone || 'رقم مجهول');
  const riskScore = Math.min(100, Math.max(0, parseInt(body.risk_score || '85', 10)));
  const reason = cleanDisplayName(body.reason || 'اشتباه في محاولة احتيال بالذكاء الاصطناعي');
  const now = nowSec();
  const createdAlerts = [];

  for (const link of links.results || []) {
    const alertId = randomId('alt');
    await env.DB.prepare(
      `INSERT INTO family_alerts (id, link_id, guardian_phone, protected_phone, protected_label, caller_phone, risk_score, reason, status, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?)`
    )
      .bind(
        alertId, link.id, link.guardian_phone, protectedNorm.phone,
        link.protected_label, callerPhone, riskScore, reason, now, now
      )
      .run();

    await sendFcmPush(env, link.fcm_token_guardian, {
      type: 'FAMILY_SCAM_ALERT',
      alert_id: alertId,
      protected_label: link.protected_label,
      protected_phone: protectedNorm.phone,
      caller_phone: callerPhone,
      risk_score: String(riskScore),
      reason,
    });
    createdAlerts.push(alertId);
  }

  return jsonResponse({ ok: true, alerts_dispatched: createdAlerts.length, alert_ids: createdAlerts });
}

async function handleFamilyAlertsList(request, env, url) {
  const guardian = normalizePhone(url.searchParams.get('guardian') || '', env.DEFAULT_COUNTRY || 'EG');
  if (!guardian) return jsonResponse({ error: 'رقم الحامي غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, guardian.phone);
  if (authErr) return authErr;

  const res = await env.DB.prepare(
    `SELECT * FROM family_alerts WHERE guardian_phone = ? ORDER BY created_at DESC LIMIT 30`
  )
    .bind(guardian.phone)
    .all();
  return jsonResponse({ alerts: res.results || [] });
}

async function handleFamilyCommand(request, env) {
  const body = await request.json();
  const alertId = String(body.alert_id || '');
  const command = String(body.command || '').toUpperCase();
  if (!['HANGUP_AND_BLOCK', 'WARN_ONLY', 'DISMISS'].includes(command)) {
    return jsonResponse({ error: 'أمر غير مدعوم' }, 400);
  }

  const alert = await env.DB.prepare(`SELECT * FROM family_alerts WHERE id = ?`).bind(alertId).first();
  if (!alert) return jsonResponse({ error: 'التنبيه غير موجود' }, 404);

  // CRITICAL BOLA/IDOR FIX: Verify the authenticated caller IS the guardian of THIS specific alert!
  const authErr = await requireOwnerError(request, env, alert.guardian_phone);
  if (authErr) return authErr;

  // Verify the family link itself is still active and matches this guardian
  const link = await env.DB.prepare(
    `SELECT * FROM family_links WHERE id = ? AND guardian_phone = ? AND status = 'active'`
  )
    .bind(alert.link_id, alert.guardian_phone)
    .first();
  if (!link) {
    return jsonResponse({ error: 'ممنوع (403) — لا توجد علاقة حماية عائلية نشطة مرتبطة بهذا التنبيه' }, 403);
  }

  // Idempotency guard: prevent duplicate execution when a Hangup/Block command is retried!
  const commandKey = String(body.command_id || `${alertId}:${command}`).trim().slice(0, 128);
  const existingReceipt = await env.DB.prepare(
    `SELECT command_key, created_at FROM family_command_receipts WHERE command_key = ?`
  )
    .bind(commandKey)
    .first();
  if (existingReceipt) {
    return jsonResponse({
      ok: true,
      alert_id: alertId,
      command,
      command_key: commandKey,
      idempotent_replay: true,
    });
  }

  const now = nowSec();
  await env.DB.prepare(
    `INSERT INTO family_command_receipts (command_key, alert_id, command, guardian_phone, created_at)
     VALUES (?, ?, ?, ?, ?)`
  )
    .bind(commandKey, alertId, command, alert.guardian_phone, now)
    .run();

  await env.DB.prepare(
    `UPDATE family_alerts SET remote_command = ?, status = ?, command_acked = 0, updated_at = ? WHERE id = ?`
  )
    .bind(command, command === 'DISMISS' ? 'dismissed' : 'command_sent', now, alertId)
    .run();

  if (link?.fcm_token_protected) {
    await sendFcmPush(env, link.fcm_token_protected, {
      type: 'FAMILY_REMOTE_COMMAND',
      alert_id: alertId,
      command,
      command_key: commandKey,
      caller_phone: alert.caller_phone,
      guardian_name: link.guardian_name,
    });
  }

  return jsonResponse({ ok: true, alert_id: alertId, command, command_key: commandKey, idempotent_replay: false });
}

async function handleFamilyCommandsPoll(request, env, url) {
  const norm = normalizePhone(url.searchParams.get('protected_phone') || '', env.DEFAULT_COUNTRY || 'EG');
  if (!norm) return jsonResponse({ error: 'رقم غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const pending = await env.DB.prepare(
    `SELECT id, caller_phone, remote_command, reason, updated_at
     FROM family_alerts
     WHERE protected_phone = ? AND remote_command != '' AND command_acked = 0
     ORDER BY updated_at DESC
     LIMIT 5`
  )
    .bind(norm.phone)
    .all();

  for (const row of pending.results || []) {
    await env.DB.prepare(`UPDATE family_alerts SET command_acked = 1 WHERE id = ?`).bind(row.id).run();
  }

  return jsonResponse({ commands: pending.results || [] });
}

/**
 * Multi-App Storefront & In-App OTA Self-Updater Endpoints
 */
async function handleStoreApps(env) {
  const res = await env.DB.prepare(`SELECT * FROM store_apps ORDER BY updated_at DESC`).all();
  return jsonResponse({ apps: res.results || [] });
}

async function handleStoreLatest(env, url) {
  const slug = url.searchParams.get('slug') || 'kashif-shield';
  const app = await env.DB.prepare(`SELECT * FROM store_apps WHERE slug = ?`).bind(slug).first();
  if (!app) {
    return jsonResponse({
      slug,
      latest_version: '1.0.0',
      version_code: 1,
      apk_download_url: `/api/v1/store/download/${slug}`,
      changelog_ar: 'الإصدار الكامل الأول — كاشف المتصل والذكاء الاصطناعي المحلي ودرع العائلة',
    });
  }
  return jsonResponse(app);
}

async function handleAdminUploadAppFile(request, env) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  if (!env.ASSETS_BUCKET) return jsonResponse({ error: 'تخزين R2 غير مربوط بالخادم' }, 503);

  const slug = String(request.headers.get('X-App-Slug') || '').toLowerCase();
  const version = String(request.headers.get('X-App-Version') || '').trim();
  if (!/^[a-z0-9][a-z0-9-_]{1,63}$/.test(slug) || !/^[0-9]+\.[0-9]+\.[0-9]+(?:[-+][a-zA-Z0-9.-]+)?$/.test(version)) {
    return jsonResponse({ error: 'معرّف التطبيق أو رقم الإصدار غير صالح' }, 400);
  }
  const declaredLength = Number(request.headers.get('Content-Length') || 0);
  if (declaredLength > 25 * 1024 * 1024) return jsonResponse({ error: 'الحد الأقصى لحجم APK هو 25 ميجابايت' }, 413);

  const bytes = new Uint8Array(await request.arrayBuffer());
  if (bytes.length < 4 || bytes.length > 25 * 1024 * 1024) {
    return jsonResponse({ error: 'حجم ملف APK غير صالح أو يتجاوز 25 ميجابايت' }, 400);
  }
  // APK is a ZIP container. Reject obvious non-APK payloads before writing to R2.
  if (bytes[0] !== 0x50 || bytes[1] !== 0x4b || bytes[2] !== 0x03 || bytes[3] !== 0x04) {
    return jsonResponse({ error: 'الملف لا يحمل ترويسة ZIP متوقعة لملف APK' }, 415);
  }
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  const sha256 = Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, '0')).join('');
  const key = `apks/${slug}-${version}.apk`;
  await env.ASSETS_BUCKET.put(key, bytes, {
    httpMetadata: { contentType: 'application/vnd.android.package-archive' },
    customMetadata: { sha256, version, slug },
  });
  return jsonResponse({ ok: true, slug, version, apk_r2_key: key, apk_sha256: sha256, apk_size_bytes: bytes.length });
}

async function handleAdminPublishApp(request, env) {
  if (!isAdminAuthorized(request, env)) {
    return jsonResponse({ error: 'غير مصرح' }, 401);
  }
  const b = await request.json();
  const slug = String(b.slug || '').toLowerCase().replace(/[^a-z0-9-_]/g, '');
  if (!slug || !b.name_ar || !b.latest_version) {
    return jsonResponse({ error: 'الحقول الأساسية مطلوبة (slug, name_ar, latest_version)' }, 400);
  }
  const requestedApkKey = String(b.apk_r2_key || '').trim();
  const requestedSha = String(b.apk_sha256 || '').trim();
  const requestedSize = parseInt(b.apk_size_bytes || '0', 10);
  if (requestedApkKey && (!/^[a-zA-Z0-9/_-]+\.apk$/.test(requestedApkKey)
      || !/^[a-f0-9]{64}$/i.test(requestedSha) || requestedSize <= 0)) {
    return jsonResponse({ error: 'لا يمكن نشر APK دون مسار R2 صالح وبصمة SHA-256 وحجم صحيح.' }, 400);
  }
  await env.DB.prepare(
    `INSERT INTO store_apps
     (slug, name_ar, name_en, tagline_ar, description_ar, category, latest_version, version_code, apk_r2_key, apk_download_url, apk_sha256, apk_size_bytes, virustotal_url, changelog_ar, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(slug) DO UPDATE SET
       name_ar = excluded.name_ar,
       name_en = excluded.name_en,
       tagline_ar = excluded.tagline_ar,
       description_ar = excluded.description_ar,
       latest_version = excluded.latest_version,
       version_code = excluded.version_code,
       apk_r2_key = excluded.apk_r2_key,
       apk_download_url = excluded.apk_download_url,
       apk_sha256 = excluded.apk_sha256,
       apk_size_bytes = excluded.apk_size_bytes,
       virustotal_url = excluded.virustotal_url,
       changelog_ar = excluded.changelog_ar,
       updated_at = excluded.updated_at`
  )
    .bind(
      slug,
      cleanDisplayName(b.name_ar),
      cleanDisplayName(b.name_en || b.name_ar),
      cleanDisplayName(b.tagline_ar || ''),
      String(b.description_ar || '').slice(0, 1000),
      String(b.category || 'tools'),
      String(b.latest_version),
      parseInt(b.version_code || '1', 10),
      String(b.apk_r2_key || `apks/${slug}-${b.latest_version}.apk`),
      String(b.apk_download_url || `/api/v1/store/download/${slug}`),
      String(b.apk_sha256 || ''),
      parseInt(b.apk_size_bytes || '0', 10),
      String(b.virustotal_url || ''),
      String(b.changelog_ar || ''),
      nowSec()
    )
    .run();

  return jsonResponse({ ok: true, slug });
}

async function handleStoreDownload(env, slug) {
  const app = await env.DB.prepare(`SELECT * FROM store_apps WHERE slug = ?`).bind(slug).first();
  if (!app) return jsonResponse({ error: 'التطبيق غير موجود' }, 404);

  await env.DB.prepare(`UPDATE store_apps SET downloads_count = downloads_count + 1 WHERE slug = ?`)
    .bind(slug)
    .run();

  if (env.ASSETS_BUCKET && app.apk_r2_key) {
    const file = await env.ASSETS_BUCKET.get(app.apk_r2_key);
    if (file) {
      return new Response(file.body, {
        headers: {
          'Content-Type': 'application/vnd.android.package-archive',
          'Content-Disposition': `attachment; filename="${slug}-v${app.latest_version}.apk"`,
          ...CORS_HEADERS,
        },
      });
    }
  }
  return jsonResponse({
    slug,
    version: app.latest_version,
    download_url: app.apk_download_url,
    sha256: app.apk_sha256,
    note: 'ارفع ملف الـ APK إلى R2 على المسار: ' + app.apk_r2_key,
  });
}

async function handleDirectorySearch(env, url) {
  const q = cleanDisplayName(url.searchParams.get('q') || '');
  const city = cleanDisplayName(url.searchParams.get('city') || '');
  const category = String(url.searchParams.get('category') || '').toLowerCase().trim();
  const limit = Math.min(50, Math.max(1, parseInt(url.searchParams.get('limit') || '20', 10)));

  const conditions = ['unlisted = 0'];
  const params = [];
  if (q) {
    conditions.push('(name_ar LIKE ? OR name_en LIKE ? OR phone LIKE ? OR address LIKE ?)');
    const like = `%${q}%`;
    params.push(like, like, like, like);
  }
  if (city) {
    conditions.push('city LIKE ?');
    params.push(`%${city}%`);
  }
  if (category && category !== 'all') {
    conditions.push('category = ?');
    params.push(category);
  }

  const sql = `SELECT phone, country, name_ar, name_en, category, carrier, city, address, website, verified, trust_score, spam_score
               FROM phone_records
               WHERE ${conditions.join(' AND ')}
               ORDER BY verified DESC, trust_score DESC, spam_score ASC
               LIMIT ?`;
  params.push(limit);

  const res = await env.DB.prepare(sql).bind(...params).all();
  return jsonResponse({ count: (res.results || []).length, results: res.results || [] });
}

async function handleSubmitBusiness(request, env) {
  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  const nameAr = cleanDisplayName(body.name_ar || body.name || '');
  if (!norm || isJunkOrProfane(nameAr)) {
    return jsonResponse({ error: 'مطلوب رقم هاتف صالح واسم نشاط تجاري واضح' }, 400);
  }
  const id = randomId('biz');
  await env.DB.prepare(
    `INSERT INTO moderation_submissions
     (id, submission_type, phone, name_ar, name_en, category, city, address, website, notes, submitted_by, source_channel, status, created_at)
     VALUES (?, 'business', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?)`
  )
    .bind(
      id,
      norm.phone,
      nameAr,
      cleanDisplayName(body.name_en || nameAr),
      String(body.category || 'business').toLowerCase(),
      cleanDisplayName(body.city || 'مصر'),
      cleanDisplayName(body.address || ''),
      String(body.website || '').slice(0, 160),
      cleanDisplayName(body.notes || ''),
      String(body.submitted_by || 'app_user'),
      String(body.source_channel || 'android'),
      nowSec()
    )
    .run();

  return jsonResponse({ ok: true, submission_id: id, status: 'pending' });
}

async function handleAdminListSubmissions(request, env, url) {
  if (!isAdminAuthorized(request, env)) return jsonResponse({ error: 'غير مصرح' }, 401);
  const status = String(url.searchParams.get('status') || 'pending');
  const sql = status === 'all'
    ? `SELECT * FROM moderation_submissions ORDER BY created_at DESC LIMIT 100`
    : `SELECT * FROM moderation_submissions WHERE status = ? ORDER BY created_at DESC LIMIT 100`;
  const stmt = env.DB.prepare(sql);
  const res = status === 'all' ? await stmt.all() : await stmt.bind(status).all();
  return jsonResponse({ submissions: res.results || [] });
}

async function handleAdminReviewSubmission(request, env) {
  if (!isAdminAuthorized(request, env)) return jsonResponse({ error: 'غير مصرح' }, 401);
  const body = await request.json();
  const id = String(body.submission_id || '');
  const decision = String(body.decision || '').toLowerCase(); // 'approved' | 'rejected'
  if (!id || !['approved', 'rejected'].includes(decision)) {
    return jsonResponse({ error: 'مطلوب submission_id وقرار approved أو rejected' }, 400);
  }

  const sub = await env.DB.prepare(`SELECT * FROM moderation_submissions WHERE id = ?`).bind(id).first();
  if (!sub) return jsonResponse({ error: 'الطلب غير موجود' }, 404);

  const now = nowSec();
  await env.DB.prepare(`UPDATE moderation_submissions SET status = ?, reviewed_at = ? WHERE id = ?`)
    .bind(decision, now, id)
    .run();

  if (decision === 'approved') {
    const { carrier, city } = inferCarrierAndCity(sub.phone, sub.city || '');
    const { country } = inferCountry(sub.phone);
    if (sub.submission_type === 'business') {
      await env.DB.prepare(
        `INSERT INTO phone_records
         (phone, country, name_ar, name_en, category, carrier, city, address, website, verified, trust_score, spam_score, unlisted, dataset_id, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 0.99, 0, 0, 'verified_business', ?)
         ON CONFLICT(phone) DO UPDATE SET
           name_ar = excluded.name_ar, name_en = excluded.name_en, category = excluded.category,
           city = excluded.city, address = excluded.address, website = excluded.website,
           verified = 1, trust_score = 0.99, spam_score = 0, unlisted = 0, updated_at = excluded.updated_at`
      )
        .bind(sub.phone, country, sub.name_ar, sub.name_en || sub.name_ar, sub.category || 'business',
          carrier, city, sub.address || '', sub.website || '', now)
        .run();
    } else if (sub.submission_type === 'removal') {
      await env.DB.prepare(
        `INSERT INTO phone_records (phone, country, unlisted, dataset_id, updated_at)
         VALUES (?, ?, 1, 'admin_removal', ?)
         ON CONFLICT(phone) DO UPDATE SET unlisted = 1, updated_at = excluded.updated_at`
      ).bind(sub.phone, country, now).run();
    } else if (sub.submission_type === 'scam_review') {
      await env.DB.prepare(
        `UPDATE phone_records SET category = 'scam', spam_score = 95, updated_at = ? WHERE phone = ?`
      ).bind(now, sub.phone).run();
    } else if (sub.submission_type === 'appeal') {
      await env.DB.prepare(
        `UPDATE phone_records SET category = 'personal', spam_score = 0, report_count = 0, name_ar = CASE WHEN ? != '' THEN ? ELSE name_ar END, updated_at = ? WHERE phone = ?`
      ).bind(sub.name_ar || '', sub.name_ar || '', now, sub.phone).run();
    }
    await bumpDirectoryCacheVersion(env);
  }

  return jsonResponse({ ok: true, submission_id: id, decision });
}

async function handleAdminAudit(request, env, url) {
  const adminErr = requireAdminError(request, env);
  if (adminErr) return adminErr;
  const limit = Math.min(100, Math.max(1, parseInt(url.searchParams.get('limit') || '50', 10)));
  const rows = await env.DB.prepare(
    'SELECT id, action, entity_type, entity_id, details_json, created_at FROM admin_audit_logs ORDER BY id DESC LIMIT ?'
  ).bind(limit).all();
  return jsonResponse({ logs: rows.results || [] });
}

async function handleAdminAnalytics(request, env) {
  if (!isAdminAuthorized(request, env)) return jsonResponse({ error: 'غير مصرح' }, 401);

  const totals = await env.DB.prepare(
    `SELECT
       (SELECT COUNT(*) FROM phone_records WHERE unlisted = 0) AS total_callers,
       (SELECT COUNT(*) FROM phone_records WHERE verified = 1) AS verified_callers,
       (SELECT COUNT(*) FROM phone_records WHERE spam_score >= 70) AS flagged_scams,
       (SELECT COUNT(*) FROM contact_tags) AS total_tags,
       (SELECT COUNT(*) FROM family_links WHERE status = 'active') AS active_family_links,
       (SELECT COUNT(*) FROM family_alerts) AS total_family_alerts,
       (SELECT COUNT(*) FROM moderation_submissions WHERE status = 'pending') AS pending_submissions,
       (SELECT COUNT(*) FROM lookup_events) AS total_lookups`
  ).first();

  const topLookups = await env.DB.prepare(
    `SELECT target_phone AS phone, COUNT(*) AS searches
     FROM lookup_events
     GROUP BY target_phone
     ORDER BY searches DESC LIMIT 10`
  ).all();

  const topReported = await env.DB.prepare(
    `SELECT phone, name_ar, spam_score, report_count, city
     FROM phone_records
     WHERE spam_score >= 50 OR report_count > 0
     ORDER BY report_count DESC, spam_score DESC LIMIT 10`
  ).all();

  return jsonResponse({
    summary: totals || {},
    top_searched_numbers: topLookups.results || [],
    top_reported_scams: topReported.results || [],
  });
}

async function handleFamilyRegisterToken(request, env) {
  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  const fcmToken = String(body.fcm_token || '').trim();
  const deviceId = String(body.device_id || 'android_primary').trim();
  if (!norm || fcmToken.length < 8) {
    return jsonResponse({ error: 'مطلوب رقم هاتف صالح وتوكن إشعارات (fcm_token)' }, 400);
  }
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const now = nowSec();
  await env.DB.prepare(
    `INSERT INTO device_push_tokens (phone, device_id, fcm_token, platform, updated_at)
     VALUES (?, ?, ?, 'android', ?)
     ON CONFLICT(phone, device_id) DO UPDATE SET fcm_token = excluded.fcm_token, updated_at = excluded.updated_at`
  ).bind(norm.phone, deviceId, fcmToken, now).run();

  await env.DB.prepare(`UPDATE family_links SET fcm_token_guardian = ? WHERE guardian_phone = ?`)
    .bind(fcmToken, norm.phone).run();
  await env.DB.prepare(`UPDATE family_links SET fcm_token_protected = ? WHERE protected_phone = ?`)
    .bind(fcmToken, norm.phone).run();

  return jsonResponse({ ok: true, phone: norm.phone, registered: true });
}

/**
 * Innocent User Dispute & Appeal Endpoint — allows anyone falsely flagged as spam/scam
 * to request immediate review & reputation restoration.
 */
async function handleDisputeAppeal(request, env) {
  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  const reason = cleanDisplayName(body.reason || 'طلب تصحيح تصنيف خاطئ للرقم');
  if (!norm) return jsonResponse({ error: 'رقم هاتف غير صالح' }, 400);
  const authErr = await requireOwnerError(request, env, norm.phone);
  if (authErr) return authErr;

  const id = randomId('apl');
  await env.DB.prepare(
    `INSERT INTO moderation_submissions
     (id, submission_type, phone, name_ar, notes, submitted_by, source_channel, status, created_at)
     VALUES (?, 'appeal', ?, ?, ?, ?, 'android', 'pending', ?)`
  ).bind(id, norm.phone, cleanDisplayName(body.correct_name || ''), reason, norm.phone, nowSec()).run();

  return jsonResponse({ ok: true, appeal_id: id, status: 'pending' });
}

/**
 * Anonymized Arab Scam Map (zero PII) — aggregated scam hotspots by country & city.
 */
async function handleScamMap(env) {
  const res = await env.DB.prepare(
    `SELECT country, city, category, COUNT(*) AS incidents, ROUND(AVG(spam_score), 1) AS avg_risk
     FROM phone_records
     WHERE unlisted = 0 AND spam_score >= 60
     GROUP BY country, city, category
     ORDER BY incidents DESC
     LIMIT 30`
  ).all();
  return jsonResponse({ generated_at: nowSec(), hotspots: res.results || [] });
}

async function dispatchOtpDelivery(env, phone, otpCode, channel) {
  const account = await env.DB.prepare(
    `SELECT telegram_chat_id FROM phone_accounts WHERE phone = ?`
  )
    .bind(phone)
    .first();

  if (channel === 'telegram' && account?.telegram_chat_id && env.TELEGRAM_BOT_TOKEN) {
    try {
      const res = await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          chat_id: account.telegram_chat_id,
          text: `🔐 كود التحقق الخاص بك في كاشف شيلد: \`${otpCode}\`\nصالح لمدة 5 دقائق فقط — لا تشاركه مع أي شخص أبداً!`,
          parse_mode: 'Markdown',
        }),
      });
      if (res.ok) return 'telegram';
    } catch {}
  }

  if (env.SMS_WEBHOOK_URL && String(env.SMS_WEBHOOK_URL).startsWith('https://')) {
    try {
      const res = await fetch(env.SMS_WEBHOOK_URL, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          ...(env.SMS_WEBHOOK_TOKEN ? { Authorization: `Bearer ${env.SMS_WEBHOOK_TOKEN}` } : {}),
        },
        body: JSON.stringify({ phone, otp_code: otpCode, app: 'Kashif Shield' }),
      });
      if (res.ok) return 'sms_webhook';
    } catch {}
  }

  return account?.telegram_chat_id ? 'telegram_pending_bot_token' : 'awaiting_telegram_contact_share';
}

/**
 * Step 1: Request a 6-digit OTP challenge to prove real ownership of a phone number.
 * Never returns the OTP code in production (only when ALLOW_DEV_OTP_ECHO === '1' in local tests).
 */
async function handleAuthOtpRequest(request, env) {
  try {
    getRequiredJwtSecret(env);
  } catch {
    return jsonResponse({ error: 'الخادم غير مهيأ — يجب ضبط JWT_SECRET عبر wrangler secret put JWT_SECRET' }, 503);
  }

  const body = await request.json();
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  const deviceId = String(body.device_id || '').trim();
  const channel = String(body.channel || 'telegram').toLowerCase() === 'sms' ? 'sms' : 'telegram';
  if (!norm || deviceId.length < 4) {
    return jsonResponse({ error: 'مطلوب رقم هاتف صالح ومعرّف جهاز (device_id)' }, 400);
  }

  const rl = await checkRateLimit(request, env, `otp:${norm.phone}`, 5, 600);
  if (!rl.allowed) {
    return jsonResponse({ error: 'تم تجاوز حد طلبات كود التحقق مؤقتاً — حاول بعد 10 دقائق' }, 429);
  }

  const existingAccount = await env.DB.prepare(
    `SELECT phone, primary_device_id FROM phone_accounts WHERE phone = ?`
  )
    .bind(norm.phone)
    .first();
  const recoveryRequired = Boolean(existingAccount && existingAccount.primary_device_id !== deviceId);

  const now = nowSec();
  const expiresAt = now + 300; // 5 minutes TTL
  const otpId = randomId('otp');
  const otpCode = generateNumericOtp(6);
  const salt = randomHex(12);
  const codeHash = await sha256Hex(`${salt}:${otpCode}`);

  await env.DB.prepare(
    `INSERT INTO auth_otps (id, phone, device_id, code_hash, salt, channel, attempts, max_attempts, consumed, expires_at, created_at)
     VALUES (?, ?, ?, ?, ?, ?, 0, 5, 0, ?, ?)`
  )
    .bind(otpId, norm.phone, deviceId, codeHash, salt, channel, expiresAt, now)
    .run();

  const deliveryStatus = await dispatchOtpDelivery(env, norm.phone, otpCode, channel);

  const responsePayload = {
    ok: true,
    otp_id: otpId,
    phone: norm.phone,
    channel,
    delivery_status: deliveryStatus,
    recovery_required: recoveryRequired,
    expires_at: expiresAt,
    message_ar: deliveryStatus === 'awaiting_telegram_contact_share'
      ? 'للتوثيق المجاني 100%: افتح بوت كاشف شيلد على تيليجرام واضغط «مشاركة رقمي للتحقق» لاستلام الكود فوراً.'
      : 'تم إرسال كود التحقق (6 أرقام) — صالح لمدة 5 دقائق.',
  };

  // Strict test-only echo (NEVER enabled in production wrangler.toml!)
  if (env.ALLOW_DEV_OTP_ECHO === '1') {
    responsePayload.dev_otp_code = otpCode;
  }

  return jsonResponse(responsePayload);
}

/**
 * Step 2: Verify the 6-digit OTP challenge -> register verified phone ownership -> mint
 * revocable 24h Access Token + 30d rotating Refresh Token.
 */
async function handleAuthOtpVerify(request, env, preParsedBody = null) {
  try {
    getRequiredJwtSecret(env);
  } catch {
    return jsonResponse({ error: 'الخادم غير مهيأ — يجب ضبط JWT_SECRET عبر wrangler secret put JWT_SECRET' }, 503);
  }

  const body = preParsedBody || (await request.json());
  const norm = normalizePhone(body.phone, body.country || env.DEFAULT_COUNTRY || 'EG');
  const deviceId = String(body.device_id || '').trim();
  const otpId = String(body.otp_id || '').trim();
  const otpCode = String(body.otp_code || '').trim();

  if (!norm || deviceId.length < 4 || !otpId || !/^\d{6}$/.test(otpCode)) {
    return jsonResponse({ error: 'مطلوب رقم هاتف، معرّف جهاز، otp_id، وكود تحقق من 6 أرقام' }, 400);
  }

  const challenge = await env.DB.prepare(`SELECT * FROM auth_otps WHERE id = ?`).bind(otpId).first();
  if (!challenge) {
    return jsonResponse({ error: 'كود التحقق غير موجود أو منتهي الصلاحية' }, 401);
  }

  const now = nowSec();
  if (challenge.consumed === 1) {
    return jsonResponse({ error: 'تم استخدام كود التحقق مسبقاً — اطلب كوداً جديداً' }, 401);
  }
  if (challenge.expires_at < now) {
    return jsonResponse({ error: 'انتهت صلاحية كود التحقق — اطلب كوداً جديداً' }, 401);
  }
  if (challenge.phone !== norm.phone || challenge.device_id !== deviceId) {
    return jsonResponse({ error: 'ممنوع (403) — كود التحقق غير مرتبط بهذا الرقم أو هذا الجهاز' }, 403);
  }
  if (challenge.attempts >= challenge.max_attempts) {
    return jsonResponse({ error: 'تم استنفاد عدد المحاولات المسموحة — اطلب كوداً جديداً' }, 429);
  }

  const expectedHash = await sha256Hex(`${challenge.salt}:${otpCode}`);
  if (!timingSafeEqualStr(expectedHash, challenge.code_hash)) {
    await env.DB.prepare(`UPDATE auth_otps SET attempts = attempts + 1 WHERE id = ?`).bind(otpId).run();
    return jsonResponse({ error: 'كود التحقق غير صحيح' }, 401);
  }

  // Atomically consume the challenge. A conditional UPDATE prevents two concurrent
  // verification requests from both passing the earlier SELECT and minting sessions.
  const consumed = await env.DB.prepare(
    `UPDATE auth_otps
     SET consumed = 1
     WHERE id = ? AND consumed = 0 AND attempts < max_attempts AND expires_at >= ?`
  ).bind(otpId, now).run();
  const consumedRows = Number(consumed?.meta?.changes ?? consumed?.meta?.rows_written ?? 0);
  if (consumedRows !== 1) {
    return jsonResponse({ error: 'كود التحقق استُخدم بالفعل أو انتهت صلاحيته — اطلب كوداً جديداً' }, 409);
  }

  // Upsert verified phone ownership account
  await env.DB.prepare(
    `INSERT INTO phone_accounts (phone, primary_device_id, verified_at, updated_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(phone) DO UPDATE SET
       primary_device_id = excluded.primary_device_id,
       updated_at = excluded.updated_at`
  )
    .bind(norm.phone, deviceId, now, now)
    .run();

  // Create revocable device session with rotating refresh token
  const sessionId = randomId('ses');
  const refreshToken = `krt_${randomHex(24)}`;
  const refreshHash = await sha256Hex(refreshToken);
  const accessExp = now + 86400; // 24h access token
  const sessionExp = now + 86400 * 30; // 30d refresh lifetime

  await env.DB.prepare(
    `INSERT INTO auth_sessions (session_id, phone, device_id, refresh_token_hash, revoked_at, expires_at, created_at, last_used_at)
     VALUES (?, ?, ?, ?, 0, ?, ?, ?)`
  )
    .bind(sessionId, norm.phone, deviceId, refreshHash, sessionExp, now, now)
    .run();

  const token = await signDeviceToken(
    { jti: sessionId, phone: norm.phone, device_id: deviceId, iat: now, exp: accessExp },
    env
  );

  return jsonResponse({
    ok: true,
    verified: true,
    phone: norm.phone,
    device_id: deviceId,
    session_id: sessionId,
    token,
    refresh_token: refreshToken,
    expires_at: accessExp,
    session_expires_at: sessionExp,
  });
}

/**
 * Legacy /api/v1/auth/register — HARDENED:
 * Unverified token minting is permanently BLOCKED (403 Forbidden).
 * Only proceeds if valid OTP proof (otp_id + otp_code) is supplied.
 */
async function handleDeviceAuthRegister(request, env) {
  try {
    getRequiredJwtSecret(env);
  } catch {
    return jsonResponse({ error: 'الخادم غير مهيأ — يجب ضبط JWT_SECRET عبر wrangler secret put JWT_SECRET' }, 503);
  }

  const body = await request.json();
  if (!body.otp_id || !body.otp_code) {
    return jsonResponse(
      {
        error: 'مرفوض (403) — لا يمكن إصدار توكن بدون إثبات ملكية رقم الهاتف عبر كود التحقق OTP أولاً',
        required_flow: ['POST /api/v1/auth/otp/request', 'POST /api/v1/auth/otp/verify'],
      },
      403
    );
  }
  return handleAuthOtpVerify(request, env, body);
}

/**
 * Rotate Refresh Token & mint a fresh 24h Access Token.
 * Old refresh token is immediately invalidated (replay protection).
 */
async function handleAuthRefresh(request, env) {
  const body = await request.json();
  const refreshToken = String(body.refresh_token || '').trim();
  const deviceId = String(body.device_id || '').trim();
  if (!refreshToken || deviceId.length < 4) {
    return jsonResponse({ error: 'مطلوب refresh_token ومعرّف الجهاز' }, 400);
  }

  const hash = await sha256Hex(refreshToken);
  const now = nowSec();
  const session = await env.DB.prepare(
    `SELECT * FROM auth_sessions WHERE refresh_token_hash = ?`
  )
    .bind(hash)
    .first();

  if (!session || session.revoked_at > 0 || session.expires_at < now || session.device_id !== deviceId) {
    return jsonResponse({ error: 'جلسة التحديث غير صالحة أو ملغاة — يلزم إعادة التوثيق بـ OTP' }, 401);
  }

  const nextRefresh = `krt_${randomHex(24)}`;
  const nextRefreshHash = await sha256Hex(nextRefresh);
  const accessExp = now + 86400;

  await env.DB.prepare(
    `UPDATE auth_sessions SET refresh_token_hash = ?, last_used_at = ? WHERE session_id = ?`
  )
    .bind(nextRefreshHash, now, session.session_id)
    .run();

  const token = await signDeviceToken(
    { jti: session.session_id, phone: session.phone, device_id: session.device_id, iat: now, exp: accessExp },
    env
  );

  return jsonResponse({
    ok: true,
    session_id: session.session_id,
    token,
    refresh_token: nextRefresh,
    expires_at: accessExp,
  });
}

async function handleAuthSessionsList(request, env) {
  const user = await getAuthenticatedUser(request, env);
  if (!user) return jsonResponse({ error: 'مطلوب توثيق الحساب (401)' }, 401);

  const res = await env.DB.prepare(
    `SELECT session_id, device_id, created_at, last_used_at, expires_at, revoked_at
     FROM auth_sessions
     WHERE phone = ?
     ORDER BY created_at DESC LIMIT 20`
  )
    .bind(user.phone)
    .all();

  return jsonResponse({ phone: user.phone, current_session_id: user.jti, sessions: res.results || [] });
}

async function handleAuthSessionRevoke(request, env) {
  const user = await getAuthenticatedUser(request, env);
  if (!user) return jsonResponse({ error: 'مطلوب توثيق الحساب (401)' }, 401);

  const body = await request.json().catch(() => ({}));
  const now = nowSec();
  if (body.revoke_all === true) {
    await env.DB.prepare(`UPDATE auth_sessions SET revoked_at = ? WHERE phone = ? AND revoked_at = 0`)
      .bind(now, user.phone)
      .run();
    return jsonResponse({ ok: true, revoked: 'all', phone: user.phone });
  }

  const targetSessionId = String(body.session_id || user.jti).trim();
  const target = await env.DB.prepare(`SELECT session_id, phone FROM auth_sessions WHERE session_id = ?`)
    .bind(targetSessionId)
    .first();
  if (!target) return jsonResponse({ error: 'الجلسة غير موجودة' }, 404);
  if (target.phone !== user.phone) {
    return jsonResponse({ error: 'ممنوع (403) — لا يمكنك إلغاء جلسة مستخدم آخر' }, 403);
  }

  await env.DB.prepare(`UPDATE auth_sessions SET revoked_at = ? WHERE session_id = ?`)
    .bind(now, targetSessionId)
    .run();

  return jsonResponse({ ok: true, revoked_session_id: targetSessionId });
}

function safeJsonParse(str, fallback) {
  try {
    return str ? JSON.parse(str) : fallback;
  } catch {
    return fallback;
  }
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    try {
      const maxPerMin = parseInt(env.RATE_LIMIT_PER_MIN || '120', 10);
      const rl = await checkRateLimit(request, env, path.startsWith('/api/v1/lookup') ? 'lookup' : 'api', maxPerMin, 60);
      if (!rl.allowed) {
        return jsonResponse({ error: 'تم تجاوز الحد المسموح من الطلبات مؤقتاً — حاول بعد دقيقة' }, 429);
      }

      if (path === '/api/v1/health' && method === 'GET') {
        return jsonResponse({ status: 'ok', service: 'kashif-shield-api', version: '2.9.0', region: 'edge-mena', time: nowSec() });
      }
      if (path === '/api/v1/auth/otp/request' && method === 'POST') return await handleAuthOtpRequest(request, env);
      if (path === '/api/v1/auth/otp/verify' && method === 'POST') return await handleAuthOtpVerify(request, env);
      if (path === '/api/v1/auth/refresh' && method === 'POST') return await handleAuthRefresh(request, env);
      if (path === '/api/v1/auth/sessions' && method === 'GET') return await handleAuthSessionsList(request, env);
      if (path === '/api/v1/auth/sessions/revoke' && method === 'POST') return await handleAuthSessionRevoke(request, env);
      if (path === '/api/v1/auth/register' && method === 'POST') return await handleDeviceAuthRegister(request, env);
      if (path === '/api/v1/telegram/webhook' && method === 'POST') {
        return jsonResponse(await handleTelegramWebhook(request, env));
      }

      if (path === '/api/v1/lookup' && method === 'GET') return await handleLookup(request, env, url);
      if (path === '/api/v1/search' && method === 'GET') return await handleDirectorySearch(env, url);
      if (path === '/api/v1/scam-map' && method === 'GET') return await handleScamMap(env);
      if (path === '/api/v1/my-tags' && method === 'GET') return await handleMyTags(request, env, url);
      if (path === '/api/v1/tags/report' && method === 'POST') return await handleReportOrTag(request, env);
      if (path === '/api/v1/community/sync' && method === 'POST') return await handleCommunitySync(request, env);
      if (path === '/api/v1/profile/update' && method === 'POST') return await handleProfileUpdate(request, env);
      if (path === '/api/v1/privacy/unlist' && method === 'POST') return await handleUnlist(request, env);
      if (path === '/api/v1/submissions/business' && method === 'POST') return await handleSubmitBusiness(request, env);
      if (path === '/api/v1/disputes/appeal' && method === 'POST') return await handleDisputeAppeal(request, env);

      // Admin External Dataset Ingestion, Moderation Queue & Live Usage Analytics
      if (path === '/api/v1/admin/datasets/preview' && method === 'POST') return await handleAdminDatasetPreview(request, env);
      if (path === '/api/v1/admin/datasets/rebuild-snapshot' && method === 'POST') return await handleAdminRebuildSnapshot(request, env);
      if (path === '/api/v1/admin/datasets/snapshot/next' && method === 'POST') return await handleAdminSnapshotNext(request, env);
      if (path === '/api/v1/admin/datasets/upload' && method === 'POST') return await handleAdminDatasetUpload(request, env);
      if (path === '/api/v1/admin/datasets' && method === 'GET') return await handleAdminListDatasets(request, env);
      if (path.startsWith('/api/v1/admin/datasets/') && method === 'DELETE') {
        return await handleAdminDeleteDataset(request, env, path.split('/').pop());
      }
      if (path === '/api/v1/admin/submissions' && method === 'GET') return await handleAdminListSubmissions(request, env, url);
      if (path === '/api/v1/admin/submissions/review' && method === 'POST') return await handleAdminReviewSubmission(request, env);
      if (path === '/api/v1/admin/analytics' && method === 'GET') return await handleAdminAnalytics(request, env);
      if (path === '/api/v1/admin/audit' && method === 'GET') return await handleAdminAudit(request, env, url);
      if (path === '/api/v1/sync/delta' && method === 'GET') return await handleSyncDelta(env, url);

      // Family AI Shield + Push Token Registration + Remote Hangup (all BOLA-protected!)
      if (path === '/api/v1/family/register-token' && method === 'POST') return await handleFamilyRegisterToken(request, env);
      if (path === '/api/v1/family/pair/init' && method === 'POST') return await handleFamilyPairInit(request, env);
      if (path === '/api/v1/family/pair/confirm' && method === 'POST') return await handleFamilyPairConfirm(request, env);
      if (path === '/api/v1/family/members' && method === 'GET') return await handleFamilyMembers(request, env, url);
      if (path === '/api/v1/family/alert' && method === 'POST') return await handleFamilyAlert(request, env);
      if (path === '/api/v1/family/alerts' && method === 'GET') return await handleFamilyAlertsList(request, env, url);
      if (path === '/api/v1/family/command' && method === 'POST') return await handleFamilyCommand(request, env);
      if (path === '/api/v1/family/commands/poll' && method === 'GET') return await handleFamilyCommandsPoll(request, env, url);

      // Cloudflare Storefront & OTA Updater
      if (path === '/api/v1/store/apps' && method === 'GET') return await handleStoreApps(env);
      if (path === '/api/v1/store/latest' && method === 'GET') return await handleStoreLatest(env, url);
      if (path === '/api/v1/admin/store/apps/upload' && method === 'POST') return await handleAdminUploadAppFile(request, env);
      if (path === '/api/v1/admin/store/apps' && method === 'POST') return await handleAdminPublishApp(request, env);
      if (path.startsWith('/api/v1/store/download/') && method === 'GET') {
        return await handleStoreDownload(env, path.split('/').pop());
      }

      return jsonResponse({ error: 'المسار غير موجود', path }, 404);
    } catch (err) {
      return jsonResponse({ error: 'خطأ داخلي في الخادم', detail: String(err?.message || err) }, 500);
    }
  },
};
