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
  const m3 = path.resolve(import.meta.dirname, '../migrations/0003_auth_otp_and_sessions.sql');
  const m4 = path.resolve(import.meta.dirname, '../migrations/0004_admin_dataset_governance.sql');
  db.exec(fs.readFileSync(m1, 'utf8'));
  db.exec(fs.readFileSync(m2, 'utf8'));
  db.exec(fs.readFileSync(m3, 'utf8'));
  db.exec(fs.readFileSync(m4, 'utf8'));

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
    async batch(statements) {
      const results = [];
      for (const statement of statements) results.push(await statement.run());
      return results;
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

/**
 * PRODUCTION-MODE Test Environment:
 * REQUIRE_DEVICE_AUTH is ALWAYS '1' (matching wrangler.toml production config!).
 */
function createEnv(overrides = {}) {
  return {
    DB: createMockD1(),
    LOOKUP_CACHE: createMockKV(),
    ASSETS_BUCKET: createMockR2(),
    ADMIN_TOKEN: 'secret-admin-key-2026-prod',
    JWT_SECRET: 'super-strong-jwt-secret-key-2026-prod',
    REQUIRE_DEVICE_AUTH: '1',
    ALLOW_DEV_OTP_ECHO: '1',
    DEFAULT_COUNTRY: 'EG',
    ...overrides,
  };
}

async function req(env, urlPath, options = {}) {
  const request = new Request(`https://api.kashifshield.workers.dev${urlPath}`, options);
  const res = await worker.fetch(request, env);
  const data = await res.json();
  return { status: res.status, data };
}

async function finishSnapshot(env, started) {
  let current = started;
  while (current && current.building && !current.published) {
    const step = await req(env, '/api/v1/admin/datasets/snapshot/next', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({ snapshot_id: current.snapshot_id }),
    });
    assert.equal(step.status, 200);
    current = step.data.snapshot;
  }
  return current;
}

/**
 * Helper: authenticates a phone + device via the REAL 2-step OTP flow.
 */
async function authenticateViaOtp(env, phone, deviceId) {
  const otpReq = await req(env, '/api/v1/auth/otp/request', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ phone, device_id: deviceId, channel: 'telegram' }),
  });
  assert.equal(otpReq.status, 200);
  assert.ok(otpReq.data.otp_id);
  assert.match(otpReq.data.dev_otp_code, /^\d{6}$/);

  const otpVerify = await req(env, '/api/v1/auth/otp/verify', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      phone,
      device_id: deviceId,
      otp_id: otpReq.data.otp_id,
      otp_code: otpReq.data.dev_otp_code,
    }),
  });
  assert.equal(otpVerify.status, 200);
  assert.equal(otpVerify.data.verified, true);
  assert.ok(otpVerify.data.token && otpVerify.data.token.includes('.'));
  assert.ok(otpVerify.data.refresh_token && otpVerify.data.refresh_token.startsWith('krt_'));
  return otpVerify.data;
}

test('Production-Mode (REQUIRE_DEVICE_AUTH=1) Kashif Shield v2.9.0 Security & API Suite', async (t) => {
  const env = createEnv();

  await t.test('1. Health endpoint reports v2.9.0 cleanly', async () => {
    const { status, data } = await req(env, '/api/v1/health');
    assert.equal(status, 200);
    assert.equal(data.status, 'ok');
    assert.equal(data.version, '2.9.0');
  });

  await t.test('2. SECURITY: Registration without OTP is strictly REJECTED (403) & prod never leaks OTP', async () => {
    // 1) Legacy unverified /api/v1/auth/register MUST be rejected with 403!
    const bypass = await req(env, '/api/v1/auth/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01099887766', device_id: 'attacker-device-01' }),
    });
    assert.equal(bypass.status, 403);

    // 2) Production env (without ALLOW_DEV_OTP_ECHO) MUST NEVER echo OTP in JSON response!
    const prodEnv = { ...env, ALLOW_DEV_OTP_ECHO: undefined };
    const prodOtp = await req(prodEnv, '/api/v1/auth/otp/request', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01099887766', device_id: 'pixel-prod-01' }),
    });
    assert.equal(prodOtp.status, 200);
    assert.equal(prodOtp.data.dev_otp_code, undefined);

    // 3) Wrong OTP code -> 401; OTP bound to another phone -> 403
    const otpReq = await req(env, '/api/v1/auth/otp/request', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01099887766', device_id: 'real-owner-dev' }),
    });
    const wrongCode = await req(env, '/api/v1/auth/otp/verify', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01099887766',
        device_id: 'real-owner-dev',
        otp_id: otpReq.data.otp_id,
        otp_code: otpReq.data.dev_otp_code === '000000' ? '111111' : '000000',
      }),
    });
    assert.equal(wrongCode.status, 401);

    const wrongDevice = await req(env, '/api/v1/auth/otp/verify', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01099887766',
        device_id: 'hijacker-device',
        otp_id: otpReq.data.otp_id,
        otp_code: otpReq.data.dev_otp_code,
      }),
    });
    assert.equal(wrongDevice.status, 403);

    // 4) Correct OTP succeeds once, and replay of same OTP is rejected (401)!
    const good = await req(env, '/api/v1/auth/otp/verify', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01099887766',
        device_id: 'real-owner-dev',
        otp_id: otpReq.data.otp_id,
        otp_code: otpReq.data.dev_otp_code,
      }),
    });
    assert.equal(good.status, 200);

    const replay = await req(env, '/api/v1/auth/otp/verify', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phone: '01099887766',
        device_id: 'real-owner-dev',
        otp_id: otpReq.data.otp_id,
        otp_code: otpReq.data.dev_otp_code,
      }),
    });
    assert.equal(replay.status, 401);
  });

  await t.test('3. Admin external CSV upload runs Autonomous AI Filter & generates R2 Delta Pack', async () => {
    const csv = [
      'phone,name_ar,name_en,city,verified',
      '01099887766,شركة النور للصيانة,Al Nour Maintenance,القاهرة,true',
      '01012345678,بنك مصر خدمة عملاء,Fake Bank Support,مصر,false',
      '01233445566,test,unknown,مصر,false',
      '19623,البنك الأهلي المصري,NBE Official,مصر,true',
    ].join('\n');

    const preview = await req(env, '/api/v1/admin/datasets/preview', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Admin-Token': 'secret-admin-key-2026-prod',
      },
      body: JSON.stringify({
        name: 'Egypt Verified & Test Dataset',
        source: 'https://example.org/verified-directory',
        license: 'CC0 test fixture',
        format: 'csv',
        content: csv,
      }),
    });
    assert.equal(preview.status, 200);
    assert.equal(preview.data.publishable, true);
    assert.equal(preview.data.stats.cleanCount, 3);
    const beforePublish = await req(env, '/api/v1/admin/datasets', {
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(beforePublish.data.datasets.length, 0);

    const missingLicense = await req(env, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({ name: 'No provenance', format: 'csv', content: csv }),
    });
    assert.equal(missingLicense.status, 400);

    const { status, data } = await req(env, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Admin-Token': 'secret-admin-key-2026-prod',
      },
      body: JSON.stringify({
        name: 'Egypt Verified & Test Dataset',
        source: 'https://example.org/verified-directory',
        license: 'CC0 test fixture',
        format: 'csv',
        content: csv,
      }),
    });

    assert.equal(status, 200);
    assert.equal(data.ai_filter_stats.rawCount, 4);
    assert.equal(data.ai_filter_stats.rejectedJunkOrProfane, 1);
    assert.equal(data.ai_filter_stats.cleanCount, 3);
    assert.equal(data.ai_filter_stats.flaggedScamCount, 1);

    const scamLookup = await req(env, '/api/v1/lookup?phone=01012345678');
    assert.equal(scamLookup.status, 200);
    assert.equal(scamLookup.data.category, 'scam');
    assert.ok(scamLookup.data.spam_score >= 85);

    const completedUploadSnapshot = await finishSnapshot(env, data.global_snapshot);
    assert.equal(completedUploadSnapshot.published, true);

    const delta = await req(env, '/api/v1/sync/delta');
    assert.equal(delta.status, 200);
    assert.equal(delta.data.count, 3);

    const manifest = await req(env, '/api/v1/sync/delta?manifest=1');
    assert.equal(manifest.status, 200);
    assert.equal(manifest.data.manifest, true);
    assert.equal(manifest.data.count, 3);
    assert.equal(manifest.data.page_size, 2000);
    assert.equal(manifest.data.page_count, 1);

    const page = await req(env, '/api/v1/sync/delta?snapshot_id=' + manifest.data.snapshot_id + '&page=0');
    assert.equal(page.status, 200);
    assert.equal(page.data.snapshot_id, manifest.data.snapshot_id);
    assert.equal(page.data.page_index, 0);
    assert.equal(page.data.records.length, 3);

    const stalePage = await req(env, '/api/v1/sync/delta?snapshot_id=stale-snapshot&page=0');
    assert.equal(stalePage.status, 404);

    const invalidPage = await req(env, '/api/v1/sync/delta?snapshot_id=' + manifest.data.snapshot_id + '&page=9');
    assert.equal(invalidPage.status, 400);

    const listed = await req(env, '/api/v1/admin/datasets', {
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(listed.status, 200);
    assert.equal(listed.data.datasets[0].source, 'https://example.org/verified-directory');
    assert.equal(listed.data.datasets[0].license, 'CC0 test fixture');
    assert.equal(listed.data.datasets[0].checksum.length, 64);
    assert.equal(delta.data.snapshot, true);
  });

  await t.test('4. Community Opt-In Sync + Authenticated My Tags + Ghost Mode (REQUIRE_DEVICE_AUTH=1)', async () => {
    const ownerAuth = await authenticateViaOtp(env, '01099887766', 'owner-pixel-9');

    const syncRes = await req(env, '/api/v1/community/sync', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        explicit_consent: true,
        user_phone: '01155554444',
        contacts: [
          { phone: '01099887766', name: 'مهندس أحمد - تكييفات' },
          { phone: '01099887766', name: 'كلب' },
        ],
      }),
    });
    assert.equal(syncRes.status, 200);
    assert.equal(syncRes.data.accepted, 1);
    assert.equal(syncRes.data.filtered_out, 1);

    await req(env, '/api/v1/lookup?phone=01099887766&viewer=01222223333&viewer_name=كريم&ghost=0');
    await req(env, '/api/v1/lookup?phone=01099887766&viewer=01555556666&ghost=1');

    // Unauthenticated call MUST return 401
    const unauth = await req(env, '/api/v1/my-tags?phone=01099887766');
    assert.equal(unauth.status, 401);

    // Owner with OTP-verified token succeeds!
    const myTags = await req(env, '/api/v1/my-tags?phone=01099887766', {
      headers: { Authorization: `Bearer ${ownerAuth.token}` },
    });
    assert.equal(myTags.status, 200);
    assert.equal(myTags.data.total_tags, 1);
    assert.equal(myTags.data.who_searched_me.length, 1);
    assert.equal(myTags.data.anonymous_searches_count, 1);
  });

  await t.test('5. Family AI Shield (Authenticated End-to-End) + Unauth 401 + Unlinked 403 + Idempotent Hangup', async () => {
    const guardianAuth = await authenticateViaOtp(env, '01011112222', 'guardian-s24');
    const protectedAuth = await authenticateViaOtp(env, '01299998888', 'parent-a54');
    const strangerAuth = await authenticateViaOtp(env, '01577776666', 'stranger-phone');

    // Pair init (authenticated as Guardian)
    const init = await req(env, '/api/v1/family/pair/init', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${guardianAuth.token}` },
      body: JSON.stringify({
        guardian_phone: '01011112222',
        guardian_name: 'أحمد',
        protected_label: 'والدي الحبيب',
      }),
    });
    assert.equal(init.status, 200);

    // Pair confirm (authenticated as Protected device)
    const confirm = await req(env, '/api/v1/family/pair/confirm', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${protectedAuth.token}` },
      body: JSON.stringify({
        pairing_code: init.data.pairing_code,
        protected_phone: '01299998888',
      }),
    });
    assert.equal(confirm.status, 200);

    // Protected device dispatches scam alert (authenticated!)
    const alert = await req(env, '/api/v1/family/alert', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${protectedAuth.token}` },
      body: JSON.stringify({
        protected_phone: '01299998888',
        caller_phone: '+201012345678',
        risk_score: 96,
        reason: 'وصول كود OTP بنكي أثناء مكالمة مع رقم مجهول',
      }),
    });
    assert.equal(alert.status, 200);
    const alertId = alert.data.alert_ids[0];

    // SECURITY CHECK: Family command WITHOUT token -> MUST be 401!
    const cmdUnauth = await req(env, '/api/v1/family/command', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ alert_id: alertId, command: 'HANGUP_AND_BLOCK' }),
    });
    assert.equal(cmdUnauth.status, 401);

    // SECURITY CHECK: Family command from UNLINKED stranger device -> MUST be 403!
    const cmdStranger = await req(env, '/api/v1/family/command', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${strangerAuth.token}` },
      body: JSON.stringify({ alert_id: alertId, command: 'HANGUP_AND_BLOCK' }),
    });
    assert.equal(cmdStranger.status, 403);

    // Guardian sends HANGUP_AND_BLOCK with command_id -> executes once!
    const cmd1 = await req(env, '/api/v1/family/command', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${guardianAuth.token}` },
      body: JSON.stringify({
        alert_id: alertId,
        command: 'HANGUP_AND_BLOCK',
        command_id: `${alertId}:HANGUP_AND_BLOCK`,
      }),
    });
    assert.equal(cmd1.status, 200);
    assert.equal(cmd1.data.idempotent_replay, false);

    // Protected phone polls and receives command ONCE
    const poll1 = await req(env, '/api/v1/family/commands/poll?protected_phone=01299998888', {
      headers: { Authorization: `Bearer ${protectedAuth.token}` },
    });
    assert.equal(poll1.status, 200);
    assert.equal(poll1.data.commands.length, 1);

    // IDEMPOTENCY CHECK: Repeating HANGUP_AND_BLOCK returns idempotent_replay=true & does NOT re-queue!
    const cmd2 = await req(env, '/api/v1/family/command', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${guardianAuth.token}` },
      body: JSON.stringify({
        alert_id: alertId,
        command: 'HANGUP_AND_BLOCK',
        command_id: `${alertId}:HANGUP_AND_BLOCK`,
      }),
    });
    assert.equal(cmd2.status, 200);
    assert.equal(cmd2.data.idempotent_replay, true);

    const poll2 = await req(env, '/api/v1/family/commands/poll?protected_phone=01299998888', {
      headers: { Authorization: `Bearer ${protectedAuth.token}` },
    });
    assert.equal(poll2.status, 200);
    assert.equal(poll2.data.commands.length, 0);
  });

  await t.test('6. SECURITY: Session Revocation immediately rejects all tokens + Refresh Token Rotation', async () => {
    const session = await authenticateViaOtp(env, '01055551111', 'pixel-session-test');

    // 1) Refresh token rotates cleanly & invalidates old refresh token!
    const refreshed = await req(env, '/api/v1/auth/refresh', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refresh_token: session.refresh_token, device_id: 'pixel-session-test' }),
    });
    assert.equal(refreshed.status, 200);
    assert.notEqual(refreshed.data.refresh_token, session.refresh_token);

    // Reusing old refresh token MUST fail with 401!
    const oldRefreshReplay = await req(env, '/api/v1/auth/refresh', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refresh_token: session.refresh_token, device_id: 'pixel-session-test' }),
    });
    assert.equal(oldRefreshReplay.status, 401);

    // 2) Active token works before revocation
    const beforeRevoke = await req(env, '/api/v1/auth/sessions', {
      headers: { Authorization: `Bearer ${refreshed.data.token}` },
    });
    assert.equal(beforeRevoke.status, 200);
    assert.ok(beforeRevoke.data.sessions.length >= 1);

    // 3) Revoke device session -> ALL tokens for that session MUST immediately return 401!
    const rev = await req(env, '/api/v1/auth/sessions/revoke', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${refreshed.data.token}` },
      body: JSON.stringify({ session_id: session.session_id }),
    });
    assert.equal(rev.status, 200);

    const afterRevokeAccess = await req(env, '/api/v1/my-tags?phone=01055551111', {
      headers: { Authorization: `Bearer ${refreshed.data.token}` },
    });
    assert.equal(afterRevokeAccess.status, 401);

    const afterRevokeRefresh = await req(env, '/api/v1/auth/refresh', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refresh_token: refreshed.data.refresh_token, device_id: 'pixel-session-test' }),
    });
    assert.equal(afterRevokeRefresh.status, 401);
  });

  await t.test('7. SECURITY: Fail-Closed 503 on missing secrets + Cross-Account BOLA 403 Matrix', async () => {
    const unconfiguredEnv = { ...env, ADMIN_TOKEN: '', JWT_SECRET: '' };
    const admin503 = await req(unconfiguredEnv, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'kashif-dev-admin-token' },
      body: JSON.stringify({ name: 'hack', records: [] }),
    });
    assert.equal(admin503.status, 503);

    const otp503 = await req(unconfiguredEnv, '/api/v1/auth/otp/request', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ phone: '01011112222', device_id: 'dev1234' }),
    });
    assert.equal(otp503.status, 503);

    // Attacker verifies their OWN phone via OTP, then attempts BOLA against victim phone!
    const attacker = await authenticateViaOtp(env, '01599990000', 'attacker-phone');

    const bolaTags = await req(env, '/api/v1/my-tags?phone=01099887766', {
      headers: { Authorization: `Bearer ${attacker.token}` },
    });
    assert.equal(bolaTags.status, 403);

    const bolaAlerts = await req(env, '/api/v1/family/alerts?guardian=01011112222', {
      headers: { Authorization: `Bearer ${attacker.token}` },
    });
    assert.equal(bolaAlerts.status, 403);

    const bolaUnlist = await req(env, '/api/v1/privacy/unlist', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${attacker.token}` },
      body: JSON.stringify({ phone: '01099887766' }),
    });
    assert.equal(bolaUnlist.status, 403);
  });

  await t.test('8. Storefront, Business Moderation, Directory Search, Push Token & Live Analytics', async () => {
    const pub = await req(env, '/api/v1/admin/store/apps', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({
        slug: 'kashif-shield',
        name_ar: 'كاشف شيلد — Kashif Shield',
        latest_version: '2.8.0',
        version_code: 7,
        apk_sha256: 'a'.repeat(64),
      }),
    });
    assert.equal(pub.status, 200);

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

    const approve = await req(env, '/api/v1/admin/submissions/review', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({ submission_id: sub.data.submission_id, decision: 'approved' }),
    });
    assert.equal(approve.status, 200);

    const search = await req(env, '/api/v1/search?q=الشفاء&city=الإسكندرية&category=medical');
    assert.equal(search.status, 200);
    assert.equal(search.data.count, 1);

    const guardianAuth = await authenticateViaOtp(env, '01011112222', 'guardian-push-dev');
    const tok = await req(env, '/api/v1/family/register-token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${guardianAuth.token}` },
      body: JSON.stringify({
        phone: '01011112222',
        device_id: 'guardian-push-dev',
        fcm_token: 'fcm_live_token_abcdef123456',
      }),
    });
    assert.equal(tok.status, 200);

    const analytics = await req(env, '/api/v1/admin/analytics', {
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(analytics.status, 200);
    assert.ok(analytics.data.summary.total_callers >= 3);
  });

  await t.test('9. Telegram Bot Verified Contact Linking + Ownership Protection on /myname & /unlist', async () => {
    // 1) Unverified user CANNOT directly overwrite or unlist another phone!
    const unverifiedMyName = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: { chat: { id: 555 }, from: { id: 555 }, text: '/myname 01188776655 | مزيف' } }),
    });
    assert.equal(unverifiedMyName.status, 200);
    assert.ok(unverifiedMyName.data.preview_reply.includes('يجب توثيق ملكية الرقم'));

    // 2) User shares their OWN verified Telegram contact -> links ownership!
    const shareContact = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        message: {
          chat: { id: 777 },
          from: { id: 777 },
          contact: { phone_number: '+201188776655', user_id: 777 },
        },
      }),
    });
    assert.equal(shareContact.status, 200);
    assert.ok(shareContact.data.preview_reply.includes('تم ربط وتوثيق رقمك'));

    // 3) Now verified owner CAN unlist their own number immediately!
    const verifiedUnlist = await req(env, '/api/v1/telegram/webhook', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: { chat: { id: 777 }, from: { id: 777 }, text: '/unlist 01188776655' } }),
    });
    assert.equal(verifiedUnlist.status, 200);
    assert.ok(verifiedUnlist.data.preview_reply.includes('تم إخفاء الرقم'));
  });

  await t.test('10. Authenticated Innocent-User Appeal Restoration & Anonymized Arab Scam Map', async () => {
    const victimAuth = await authenticateViaOtp(env, '01012345678', 'victim-phone-dev');
    const appeal = await req(env, '/api/v1/disputes/appeal', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${victimAuth.token}` },
      body: JSON.stringify({
        phone: '01012345678',
        correct_name: 'محمود علي - رقم شخصي',
        reason: 'تم الإبلاغ بالخطأ',
      }),
    });
    assert.equal(appeal.status, 200);

    const mapRes = await req(env, '/api/v1/scam-map');
    assert.equal(mapRes.status, 200);
    assert.ok(Array.isArray(mapRes.data.hotspots));

    const approveAppeal = await req(env, '/api/v1/admin/submissions/review', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({ submission_id: appeal.data.appeal_id, decision: 'approved' }),
    });
    assert.equal(approveAppeal.status, 200);

    const restored = await req(env, '/api/v1/lookup?phone=01012345678');
    assert.equal(restored.data.spam_score, 0);
    assert.equal(restored.data.category, 'personal');
  });

  await t.test('11. Admin dataset rollback restores the directory and writes audit records', async () => {
    const upload = await req(env, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({
        name: 'Rollback fixture',
        source: 'https://example.org/rollback-fixture',
        license: 'CC0 test fixture',
        format: 'json',
        records: [{ phone: '01077778888', name_ar: 'اختبار التراجع', category: 'business', city: 'القاهرة' }],
      }),
    });
    assert.equal(upload.status, 200);
    const before = await req(env, '/api/v1/lookup?phone=01077778888');
    assert.equal(before.data.found, true);

    const rollback = await req(env, '/api/v1/admin/datasets/' + upload.data.dataset_id, {
      method: 'DELETE',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(rollback.status, 200);
    assert.equal(rollback.data.removed, 1);

    const after = await req(env, '/api/v1/lookup?phone=01077778888');
    assert.equal(after.data.found, false);

    const audit = await req(env, '/api/v1/admin/audit?limit=20', {
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(audit.status, 200);
    assert.ok(audit.data.logs.some(x => x.action === 'dataset.rollback'));

    const rebuild = await req(env, '/api/v1/admin/datasets/rebuild-snapshot', {
      method: 'POST',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: '{}',
    });
    assert.equal(rebuild.status, 200);
    const completedRollbackSnapshot = await finishSnapshot(env, rebuild.data.snapshot);
    assert.equal(completedRollbackSnapshot.published, true);
  });

  await t.test('12. Overlapping dataset rollback must happen newest-first', async () => {
    async function importOne(name, displayName) {
      return req(env, '/api/v1/admin/datasets/upload', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
        body: JSON.stringify({
          name,
          source: 'https://example.org/' + name.toLowerCase().replace(/[^a-z0-9]+/g, '-'),
          license: 'CC0 test fixture',
          format: 'json',
          records: [{ phone: '01055550001', name_ar: displayName, category: 'business', city: 'القاهرة' }],
        }),
      });
    }
    const first = await importOne('Overlap A', 'النسخة الأولى');
    const second = await importOne('Overlap B', 'النسخة الثانية');
    assert.equal(first.status, 200);
    assert.equal(second.status, 200);

    const blocked = await req(env, '/api/v1/admin/datasets/' + first.data.dataset_id, {
      method: 'DELETE',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(blocked.status, 409);

    const rollbackSecond = await req(env, '/api/v1/admin/datasets/' + second.data.dataset_id, {
      method: 'DELETE',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(rollbackSecond.status, 200);

    const restoredFirst = await req(env, '/api/v1/lookup?phone=01055550001');
    assert.equal(restoredFirst.data.name_ar, 'النسخة الأولى');

    const rollbackFirst = await req(env, '/api/v1/admin/datasets/' + first.data.dataset_id, {
      method: 'DELETE',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
    });
    assert.equal(rollbackFirst.status, 200);
    const removed = await req(env, '/api/v1/lookup?phone=01055550001');
    assert.equal(removed.data.found, false);
  });

  await t.test('13. Admin APK upload validates ZIP signature, SHA-256 and CORS headers', async () => {
    const preflight = await worker.fetch(new Request('https://api.kashifshield.workers.dev/api/v1/admin/store/apps/upload', {
      method: 'OPTIONS',
      headers: { 'Access-Control-Request-Headers': 'content-type,x-admin-token,x-app-slug,x-app-version' },
    }), env);
    assert.equal(preflight.status, 204);
    assert.match(preflight.headers.get('Access-Control-Allow-Headers') || '', /X-App-Slug/i);
    assert.match(preflight.headers.get('Access-Control-Allow-Headers') || '', /X-App-Version/i);

    const invalid = await req(env, '/api/v1/admin/store/apps/upload', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/vnd.android.package-archive',
        'X-Admin-Token': 'secret-admin-key-2026-prod',
        'X-App-Slug': 'kashif-shield',
        'X-App-Version': '2.9.0',
      },
      body: new Uint8Array([0, 1, 2, 3]),
    });
    assert.equal(invalid.status, 415);

    const valid = await req(env, '/api/v1/admin/store/apps/upload', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/vnd.android.package-archive',
        'X-Admin-Token': 'secret-admin-key-2026-prod',
        'X-App-Slug': 'kashif-shield',
        'X-App-Version': '2.9.0',
      },
      body: new Uint8Array([0x50, 0x4b, 0x03, 0x04, 0x00, 0x00]),
    });
    assert.equal(valid.status, 200);
    assert.equal(valid.data.apk_r2_key, 'apks/kashif-shield-2.9.0.apk');
    assert.equal(valid.data.apk_size_bytes, 6);
    assert.match(valid.data.apk_sha256, /^[a-f0-9]{64}$/);
  });

  await t.test('14. Directory snapshot spans multiple immutable pages without truncation', async () => {
    for (let i = 1; i <= 2001; i++) {
      await env.DB.prepare(
        "INSERT OR REPLACE INTO phone_records (phone, country, name_ar, category, dataset_id, updated_at) VALUES (?, 'EG', ?, 'business', 'pagination_fixture', ?)"
      ).bind('ZZ' + String(i).padStart(8, '0'), 'سجل اختبار ' + i, Math.floor(Date.now() / 1000)).run();
    }

    const rebuilt = await req(env, '/api/v1/admin/datasets/rebuild-snapshot', {
      method: 'POST',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: '{}',
    });
    assert.equal(rebuilt.status, 200);
    assert.equal(rebuilt.data.snapshot.building, true);
    const unauthorizedStep = await req(env, '/api/v1/admin/datasets/snapshot/next', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ snapshot_id: rebuilt.data.snapshot.snapshot_id }),
    });
    assert.equal(unauthorizedStep.status, 401);
    const completedBuild = await finishSnapshot(env, rebuilt.data.snapshot);
    assert.equal(completedBuild.published, true);
    assert.ok(completedBuild.count >= 2001);
    assert.equal(completedBuild.page_size, 2000);
    assert.equal(completedBuild.page_count, Math.ceil(completedBuild.count / 2000));

    const manifest = await req(env, '/api/v1/sync/delta?manifest=1');
    assert.equal(manifest.status, 200);
    assert.equal(manifest.data.count, completedBuild.count);
    assert.equal(manifest.data.page_count, completedBuild.page_count);

    const first = await req(env, '/api/v1/sync/delta?snapshot_id=' + manifest.data.snapshot_id + '&page=0');
    assert.equal(first.status, 200);
    assert.equal(first.data.records.length, 2000);

    const second = await req(env, '/api/v1/sync/delta?snapshot_id=' + manifest.data.snapshot_id + '&page=1');
    assert.equal(second.status, 200);
    assert.equal(first.data.records.length + second.data.records.length, manifest.data.count);
    assert.equal(second.data.page_index, 1);

    const rebuiltAgain = await req(env, '/api/v1/admin/datasets/rebuild-snapshot', {
      method: 'POST',
      headers: { 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: '{}',
    });
    assert.equal(rebuiltAgain.status, 200);
    assert.notEqual(rebuiltAgain.data.snapshot.snapshot_id, manifest.data.snapshot_id);
    const completedAgain = await finishSnapshot(env, rebuiltAgain.data.snapshot);
    assert.equal(completedAgain.published, true);
    const oldSnapshotPage = await req(env, '/api/v1/sync/delta?snapshot_id=' + manifest.data.snapshot_id + '&page=1');
    assert.equal(oldSnapshotPage.status, 200, 'in-flight clients can finish reading their immutable snapshot');

  });

  await t.test('15. Dataset import uses atomic multi-row D1 batches across statement groups', async () => {
    const records = Array.from({ length: 13 }, (_, i) => ({
      phone: '0107000' + String(i + 1).padStart(4, '0'),
      name_ar: 'شركة اختبار ' + (i + 1),
      category: 'business',
      city: 'القاهرة',
    }));
    const uploaded = await req(env, '/api/v1/admin/datasets/upload', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Admin-Token': 'secret-admin-key-2026-prod' },
      body: JSON.stringify({
        name: 'Atomic D1 batch fixture',
        source: 'https://example.org/atomic-batch',
        license: 'CC0 test fixture',
        format: 'json',
        records,
      }),
    });
    assert.equal(uploaded.status, 200);
    const stored = await env.DB.prepare(
      'SELECT COUNT(*) AS total FROM phone_records WHERE dataset_id = ?'
    ).bind(uploaded.data.dataset_id).first();
    assert.equal(Number(stored.total), 13);
    const completed = await finishSnapshot(env, uploaded.data.global_snapshot);
    assert.equal(completed.published, true);
    const lookup = await req(env, '/api/v1/lookup?phone=01070000013');
    assert.equal(lookup.data.found, true);
  });
});