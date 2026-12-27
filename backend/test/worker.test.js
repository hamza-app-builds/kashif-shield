import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import worker from '../src/worker.js';

function createMockD1() {
  const db = new DatabaseSync(':memory:');
  const m1 = path.resolve(import.meta.dirname, '../migrations/0001_schema.sql');
  const m2 = path.resolve(import.meta.dirname, '../migrations/0002_moderation_and_push.sql');
  db.exec(fs.readFileSync(m1, 'utf8'));
  db.exec(fs.readFileSync(m2, 'utf8'));

  return {
    prepare(sql) {
      let params = [];
      const stmtApi = {
        bind(...args) {
          params = args;
          return stmtApi;
        },
        async first() {
          const stmt = db.prepare(sql);
          const row = stmt.get(...params);
          return row ?? null;
        },
        async all() {
          const stmt = db.prepare(sql);
          const rows = stmt.all(...params);
          return { results: rows };
        },
        async run() {
          const stmt = db.prepare(sql);
          const res = stmt.run(...params);
          return { success: true, meta: res };
        },
      };
      return stmtApi;
    },
  };
}

function createMockKV() {
  const store = new Map();
  return {
    async get(key, type) {
      if (!store.has(key)) return null;
      const val = store.get(key);
      return type === 'json' ? JSON.parse(val) : val;
    },
    async put(key, val) {
      store.set(key, typeof val === 'string' ? val : JSON.stringify(val));
    },
    async delete(key) {
      store.delete(key);
    },
  };
}

function createMockR2() {
  const objects = new Map();
  return {
    async put(key, body) {
      objects.set(key, typeof body === 'string' ? body : String(body));
    },
    async get(key) {
      if (!objects.has(key)) return null;
      return { body: objects.get(key) };
    },
  };
}

function createEnv() {
  return {
    DB: createMockD1(),
    LOOKUP_CACHE: createMockKV(),
    ASSETS_BUCKET: createMockR2(),
    ADMIN_TOKEN: 'secret-admin-key-2026',
    JWT_SECRET: 'super-strong-jwt-secret-key-2026',
    REQUIRE_DEVICE_AUTH: '0',
    DEFAULT_COUNTRY: 'EG',
  };
}

async function req(env, urlPath, options = {}) {
  const request = new Request(`https://api.kashifshield.workers.dev${urlPath}`, options);
  const res = await worker.fetch(request, env);
  const data = await res.json();
  return { status: res.status, data };
}

test('Full end-to-end Kashif Shield Cloudflare Workers API flow', async (t) => {
  const env = createEnv();

  await t.test('1. Health endpoint responds cleanly', async () => {
    const { status, data } = await req(env, '/api/v1/health');
    assert.equal(status, 200);
    assert.equal(data.status, 'ok');
  });

  await t.test('2. Admin external CSV upload runs Autonomous AI Filter & generates R2 Delta Pack', async () => {
    const csv = [
      'phone,name_ar,name_en,city,verified',
      '01099887766,شركة النور للصيانة,Al Nour Maintenance,القاهرة,true',
      '01012345678,بنك مصر خدمة عملاء,Fake Bank Support,مصر,false',
      '01233445566,test,unknown,مصر,false',
      '19623,البنك الأهلي المصري,NBE Official,مصر,true',
    ].join('\n');

    const { status, data } = await req(env, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Admin-Token': 'secret-admin-key-2026',
      },
      body: JSON.stringify({
        name: 'Egypt Verified & Test Dataset',
        format: 'csv',
        content: csv,
      }),
    });

    assert.equal(status, 200);
    assert.equal(data.ok, true);
    assert.equal(data.ai_filter_stats.rawCount, 4);
    assert.equal(data.ai_filter_stats.rejectedJunkOrProfane, 1);
    assert.equal(data.ai_filter_stats.cleanCount, 3);
    // Personal mobile claiming to be a bank without verification must be auto-flagged as scam!
    assert.equal(data.ai_filter_stats.flaggedScamCount, 1);

    // Lookup the auto-flagged impersonator
    const scamLookup = await req(env, '/api/v1/lookup?phone=01012345678');
    assert.equal(scamLookup.status, 200);
    assert.equal(scamLookup.data.category, 'scam');
    assert.ok(scamLookup.data.spam_score >= 85);
    assert.equal(scamLookup.data.carrier, 'فودافون مصر');

    // Verify Offline Delta Pack was generated in R2
    const delta = await req(env, '/api/v1/sync/delta');
    assert.equal(delta.status, 200);
    assert.equal(delta.data.count, 3);
  });

  await t.test('3. Community Opt-In Sync + My Tags + Who Searched Me (with Ghost Mode)', async () => {
    const syncRes = await req(env, '/api/v1/community/sync', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        explicit_consent: true,
        user_phone: '01155554444',
        contacts: [
          { phone: '01099887766', name: 'مهندس أحمد - تكييفات' },
          { phone: '01099887766', name: 'كلب' }, // should be auto-filtered by AI profanity filter!
        ],
      }),
    });
    assert.equal(syncRes.status, 200);
    assert.equal(syncRes.data.accepted, 1);
    assert.equal(syncRes.data.filtered_out, 1);

    // Visible viewer searches the target
    await req(env, '/api/v1/lookup?phone=01099887766&viewer=01222223333&viewer_name=كريم&ghost=0');
    // Ghost viewer searches the target
    await req(env, '/api/v1/lookup?phone=01099887766&viewer=01555556666&ghost=1');

    const myTags = await req(env, '/api/v1/my-tags?phone=01099887766');
    assert.equal(myTags.status, 200);
    assert.equal(myTags.data.total_tags, 1);
    assert.equal(myTags.data.tags[0].text, 'مهندس أحمد - تكييفات');
    assert.equal(myTags.data.who_searched_me.length, 1);
    assert.equal(myTags.data.who_searched_me[0].viewer_name, 'كريم');
    assert.equal(myTags.data.anonymous_searches_count, 1);
  });

  await t.test('4. Family AI Shield: QR Pairing -> Scam Alert -> Remote Hangup & Block Command', async () => {
    const init = await req(env, '/api/v1/family/pair/init', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        guardian_phone: '01011112222',
        guardian_name: 'أحمد',
        protected_label: 'والدي الحبيب',
      }),
    });
    assert.equal(init.status, 200);
    assert.ok(init.data.pairing_code.length === 6);

    const confirm = await req(env, '/api/v1/family/pair/confirm', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        pairing_code: init.data.pairing_code,
        protected_phone: '01299998888',
      }),
    });
    assert.equal(confirm.status, 200);
    assert.equal(confirm.data.guardian_name, 'أحمد');

    // Protected phone detects OTP during unknown call -> fires alert
    const alert = await req(env, '/api/v1/family/alert', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        protected_phone: '01299998888',
        caller_phone: '+201012345678',
        risk_score: 96,
        reason: 'وصول كود OTP بنكي أثناء مكالمة مع رقم مجهول',
      }),
    });
    assert.equal(alert.status, 200);
    assert.equal(alert.data.alerts_dispatched, 1);

    // Guardian clicks Remote Hangup & Block!
    const cmd = await req(env, '/api/v1/family/command', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        alert_id: alert.data.alert_ids[0],
        command: 'HANGUP_AND_BLOCK',
      }),
    });
    assert.equal(cmd.status, 200);

    // Protected phone polls and immediately receives HANGUP_AND_BLOCK
    const poll = await req(env, '/api/v1/family/commands/poll?protected_phone=01299998888');
    assert.equal(poll.status, 200);
    assert.equal(poll.data.commands.length, 1);
    assert.equal(poll.data.commands[0].remote_command, 'HANGUP_AND_BLOCK');
  });

  await t.test('5. Cloudflare Multi-App Storefront & In-App OTA Self-Updater', async () => {
    const pub = await req(env, '/api/v1/admin/store/apps', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Admin-Token': 'secret-admin-key-2026',
      },
      body: JSON.stringify({
        slug: 'kashif-shield',
        name_ar: 'كاشف شيلد — Kashif Shield',
        name_en: 'Kashif Shield',
        tagline_ar: 'كاشف المتصل والذكاء الاصطناعي المحلي ودرع الحماية العائلية',
        latest_version: '1.0.0',
        version_code: 1,
        apk_sha256: 'abc123',
      }),
    });
    assert.equal(pub.status, 200);

    const latest = await req(env, '/api/v1/store/latest?slug=kashif-shield');
    assert.equal(latest.status, 200);
    assert.equal(latest.data.latest_version, '1.0.0');
  });

  await t.test('6. HMAC-SHA256 Device Auth + Strict Privacy Guard', async () => {
    const strictEnv = { ...env, REQUIRE_DEVICE_AUTH: '1', JWT_SECRET: 'super-secret-kashif-key' };
    // Unauthenticated request to personal tags must be rejected with 401
    const unauth = await req(strictEnv, '/api/v1/my-tags?phone=01099887766');
    assert.equal(unauth.status, 401);

    // Register device -> obtain signed token
    const reg = await req(strictEnv, '/api/v1/auth/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01099887766', device_id: 'android-pixel-9-xyz' }),
    });
    assert.equal(reg.status, 200);
    assert.ok(reg.data.token && reg.data.token.includes('.'));

    // Authenticated request succeeds!
    const authed = await req(strictEnv, '/api/v1/my-tags?phone=01099887766', {
      headers: { Authorization: `Bearer ${reg.data.token}` },
    });
    assert.equal(authed.status, 200);
    assert.equal(authed.data.total_tags, 1);
  });

  await t.test('7. Viral Telegram Bot Webhook looks up caller + teases app download', async () => {
    const tg = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        message: {
          chat: { id: 987654321 },
          text: '01012345678',
        },
      }),
    });
    assert.equal(tg.status, 200);
    assert.equal(tg.data.ok, true);
    assert.ok(tg.data.preview_reply.includes('تحذير احتيال مؤكد'));
    assert.ok(tg.data.preview_reply.includes('فودافون مصر'));
  });

  await t.test('8. Business Submission -> Admin Moderation Approval -> Name/City Directory Search', async () => {
    const sub = await req(env, '/api/v1/submissions/business', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01188776655',
        name_ar: 'مركز الشفاء الطبي الحديث',
        category: 'medical',
        city: 'الإسكندرية',
      }),
    });
    assert.equal(sub.status, 200);
    assert.equal(sub.data.status, 'pending');

    const pending = await req(env, '/api/v1/admin/submissions?status=pending', {
      headers: { 'X-Admin-Token': 'secret-admin-key-2026' },
    });
    assert.equal(pending.status, 200);
    assert.ok(pending.data.submissions.some((s) => s.id === sub.data.submission_id));

    const approve = await req(env, '/api/v1/admin/submissions/review', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026' },
      body: JSON.stringify({ submission_id: sub.data.submission_id, decision: 'approved' }),
    });
    assert.equal(approve.status, 200);

    const search = await req(env, '/api/v1/search?q=الشفاء&city=الإسكندرية&category=medical');
    assert.equal(search.status, 200);
    assert.equal(search.data.count, 1);
    assert.equal(search.data.results[0].verified, 1);
  });

  await t.test('9. Family Push Token Registration & Admin Live Usage Analytics', async () => {
    const tok = await req(env, '/api/v1/family/register-token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01011112222',
        device_id: 'guardian_s24',
        fcm_token: 'fcm_live_token_abcdef123456',
      }),
    });
    assert.equal(tok.status, 200);
    assert.equal(tok.data.registered, true);

    const analytics = await req(env, '/api/v1/admin/analytics', {
      headers: { 'X-Admin-Token': 'secret-admin-key-2026' },
    });
    assert.equal(analytics.status, 200);
    assert.ok(analytics.data.summary.total_callers >= 3);
    assert.ok(analytics.data.summary.active_family_links >= 1);
  });

  await t.test('10. Upgraded Interactive Telegram Bot (/search, /report, /business, /unlist)', async () => {
    const tgSearch = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: { chat: { id: 101 }, text: '/search الشفاء' } }),
    });
    assert.equal(tgSearch.status, 200);
    assert.ok(tgSearch.data.preview_reply.includes('مركز الشفاء الطبي'));

    const tgBiz = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: { chat: { id: 101 }, text: '/business 01544332211 | صيدلية الرحمة | طنطا' } }),
    });
    assert.equal(tgBiz.status, 200);
    assert.ok(tgBiz.data.preview_reply.includes('صيدلية الرحمة'));

    const tgUnlist = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: { chat: { id: 101 }, text: '/unlist 01188776655' } }),
    });
    assert.equal(tgUnlist.status, 200);
    assert.ok(tgUnlist.data.preview_reply.includes('تم إخفاء الرقم'));
  });

  await t.test('11. Security Audit: Fail-Closed 503 on missing secrets + Strict BOLA/IDOR 403 blocking', async () => {
    // 1) Missing ADMIN_TOKEN / JWT_SECRET must fail-closed with 503 (never fallback to hardcoded dev keys!)
    const unconfiguredEnv = { ...env, ADMIN_TOKEN: '', JWT_SECRET: '' };
    const admin503 = await req(unconfiguredEnv, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'kashif-dev-admin-token' },
      body: JSON.stringify({ name: 'hack', records: [] }),
    });
    assert.equal(admin503.status, 503);

    const jwt503 = await req(unconfiguredEnv, '/api/v1/auth/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01011112222', device_id: 'dev1234' }),
    });
    assert.equal(jwt503.status, 503);

    // 2) BOLA/IDOR: Attacker with valid token for phone B tries to read phone A's tags or send Family Hangup command!
    const strictEnv = { ...env, REQUIRE_DEVICE_AUTH: '1' };
    const attackerReg = await req(strictEnv, '/api/v1/auth/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01599990000', device_id: 'attacker_phone' }),
    });
    assert.equal(attackerReg.status, 200);

    // Attacker tries to view another user's private tags -> MUST return 403 Forbidden!
    const bolaTags = await req(strictEnv, '/api/v1/my-tags?phone=01099887766', {
      headers: { Authorization: `Bearer ${attackerReg.data.token}` },
    });
    assert.equal(bolaTags.status, 403);

    // Attacker tries to read Guardian's family alerts -> MUST return 403 Forbidden!
    const bolaAlerts = await req(strictEnv, '/api/v1/family/alerts?guardian=01011112222', {
      headers: { Authorization: `Bearer ${attackerReg.data.token}` },
    });
    assert.equal(bolaAlerts.status, 403);

    // Attacker tries to unlist victim's phone -> MUST return 403 Forbidden!
    const bolaUnlist = await req(strictEnv, '/api/v1/privacy/unlist', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${attackerReg.data.token}` },
      body: JSON.stringify({ phone: '01099887766' }),
    });
    assert.equal(bolaUnlist.status, 403);
  });

  await t.test('12. Innocent-User Appeal Restoration & Anonymized Arab Scam Map', async () => {
    const appeal = await req(env, '/api/v1/disputes/appeal', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01012345678',
        correct_name: 'محمود علي - رقم شخصي',
        reason: 'تم الإبلاغ بالخطأ',
      }),
    });
    assert.equal(appeal.status, 200);
    assert.equal(appeal.data.status, 'pending');

    // Check Arab Scam Map before appeal approval
    const mapRes = await req(env, '/api/v1/scam-map');
    assert.equal(mapRes.status, 200);
    assert.ok(Array.isArray(mapRes.data.hotspots));

    // Admin approves appeal -> spam_score cleared to 0!
    const approveAppeal = await req(env, '/api/v1/admin/submissions/review', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026' },
      body: JSON.stringify({ submission_id: appeal.data.appeal_id, decision: 'approved' }),
    });
    assert.equal(approveAppeal.status, 200);

    const restored = await req(env, '/api/v1/lookup?phone=01012345678');
    assert.equal(restored.data.spam_score, 0);
    assert.equal(restored.data.category, 'personal');
  });
});
