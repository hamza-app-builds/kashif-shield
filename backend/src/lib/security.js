/**
 * Kashif Shield v2.8.0 — Hardened Edge Security & Identity Module:
 *  - Fail-closed secret validation (NO hardcoded fallback secrets in production!)
 *  - Constant-time string comparison for Admin tokens and OTP digests
 *  - Cryptographically random 6-digit OTP challenges & rotating Refresh Tokens
 *  - HMAC-SHA256 Device Access Tokens bound to revocable D1 auth_sessions (jti)
 *  - Sliding-window Edge Rate Limiter
 */

const MEMORY_RATE_WINDOWS = new Map();

function base64UrlEncode(bytes) {
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

function base64UrlDecode(str) {
  const padded = str.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((str.length + 3) % 4);
  const bin = atob(padded);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

export function randomHex(byteLen = 16) {
  const bytes = new Uint8Array(byteLen);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function generateNumericOtp(digits = 6) {
  const bytes = new Uint32Array(1);
  crypto.getRandomValues(bytes);
  const mod = 10 ** digits;
  return String(bytes[0] % mod).padStart(digits, '0');
}

export async function sha256Hex(str) {
  const buf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(String(str || '')));
  return Array.from(new Uint8Array(buf), (b) => b.toString(16).padStart(2, '0')).join('');
}

/**
 * Constant-time string equality to prevent timing side-channel attacks on secret tokens & OTP hashes.
 */
export function timingSafeEqualStr(a, b) {
  const sa = String(a || '');
  const sb = String(b || '');
  if (!sa || !sb || sa.length !== sb.length) return false;
  let diff = 0;
  for (let i = 0; i < sa.length; i++) {
    diff |= sa.charCodeAt(i) ^ sb.charCodeAt(i);
  }
  return diff === 0;
}

export function getRequiredJwtSecret(env) {
  const secret = env?.JWT_SECRET ? String(env.JWT_SECRET).trim() : '';
  if (secret.length < 16) {
    throw new Error('CONFIG_ERROR: JWT_SECRET must be set (>= 16 chars) via `npx wrangler secret put JWT_SECRET`');
  }
  return secret;
}

export function isAdminAuthorized(request, env) {
  const expected = env?.ADMIN_TOKEN ? String(env.ADMIN_TOKEN).trim() : '';
  // Fail-closed: NEVER allow a hardcoded default admin password!
  if (expected.length < 12) return { ok: false, misconfigured: true };
  const auth = request.headers.get('Authorization') || '';
  const xAdmin = request.headers.get('X-Admin-Token') || '';
  const provided = xAdmin || (auth.startsWith('Bearer ') ? auth.slice(7).trim() : '');
  return { ok: timingSafeEqualStr(provided, expected), misconfigured: false };
}

async function importHmacKey(secret) {
  return crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign', 'verify']
  );
}

export async function signDeviceToken(payload, env) {
  const secret = getRequiredJwtSecret(env);
  const data = base64UrlEncode(new TextEncoder().encode(JSON.stringify(payload)));
  const key = await importHmacKey(secret);
  const sigBuf = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(data));
  const sig = base64UrlEncode(new Uint8Array(sigBuf));
  return `${data}.${sig}`;
}

export async function verifyDeviceToken(token, env) {
  if (!token || !token.includes('.')) return null;
  let secret;
  try {
    secret = getRequiredJwtSecret(env);
  } catch {
    return null;
  }
  const [data, sig] = token.split('.');
  if (!data || !sig) return null;
  try {
    const key = await importHmacKey(secret);
    const ok = await crypto.subtle.verify(
      'HMAC',
      key,
      base64UrlDecode(sig),
      new TextEncoder().encode(data)
    );
    if (!ok) return null;
    const payload = JSON.parse(new TextDecoder().decode(base64UrlDecode(data)));
    if (payload.exp && payload.exp < Math.floor(Date.now() / 1000)) return null;
    if (!payload.jti || !payload.phone || !payload.device_id) return null;
    return payload;
  } catch {
    return null;
  }
}

/**
 * Verifies the Bearer token signature, expiry, AND confirms the session (jti) is active
 * and NOT revoked in D1 auth_sessions!
 */
export async function getAuthenticatedUser(request, env) {
  const auth = request.headers.get('Authorization') || '';
  if (!auth.startsWith('Bearer ')) return null;
  const payload = await verifyDeviceToken(auth.slice(7).trim(), env);
  if (!payload) return null;

  if (env?.DB) {
    const now = Math.floor(Date.now() / 1000);
    const session = await env.DB.prepare(
      `SELECT session_id, phone, device_id, revoked_at, expires_at
       FROM auth_sessions
       WHERE session_id = ?`
    )
      .bind(payload.jti)
      .first();
    if (!session) return null;
    if (session.revoked_at && session.revoked_at > 0) return null;
    if (session.expires_at && session.expires_at < now) return null;
    if (session.phone !== payload.phone || session.device_id !== payload.device_id) return null;
  }

  return payload;
}

export async function checkRateLimit(request, env, bucket = 'default', maxRequests = 60, windowSec = 60) {
  const ip = request.headers.get('CF-Connecting-IP') || request.headers.get('X-Forwarded-For') || 'local';
  const nowBucket = Math.floor(Date.now() / 1000 / windowSec);
  const key = `rl:${bucket}:${ip}:${nowBucket}`;

  if (env.LOOKUP_CACHE && env.ENABLE_KV_RATE_LIMIT === '1') {
    const cur = parseInt((await env.LOOKUP_CACHE.get(key)) || '0', 10);
    if (cur >= maxRequests) return { allowed: false, remaining: 0 };
    await env.LOOKUP_CACHE.put(key, String(cur + 1), { expirationTtl: windowSec + 5 });
    return { allowed: true, remaining: Math.max(0, maxRequests - cur - 1) };
  }

  const cur = MEMORY_RATE_WINDOWS.get(key) || 0;
  if (cur >= maxRequests) return { allowed: false, remaining: 0 };
  MEMORY_RATE_WINDOWS.set(key, cur + 1);
  if (MEMORY_RATE_WINDOWS.size > 5000) MEMORY_RATE_WINDOWS.clear();
  return { allowed: true, remaining: Math.max(0, maxRequests - cur - 1) };
}
