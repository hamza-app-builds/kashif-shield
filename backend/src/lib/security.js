/**
 * Kashif Shield — Edge Security Module:
 *  - HMAC-SHA256 signed stateless Device/User Bearer Tokens (zero DB roundtrip!)
 *  - Sliding-window Edge Rate Limiter (protects against database scraping & abuse)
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

async function importHmacKey(secret) {
  return crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(secret || 'kashif-dev-jwt-secret'),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign', 'verify']
  );
}

/**
 * Issues a signed token bound to (phone, deviceId, expiresAt).
 */
export async function signDeviceToken(payload, secret) {
  const data = base64UrlEncode(new TextEncoder().encode(JSON.stringify(payload)));
  const key = await importHmacKey(secret);
  const sigBuf = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(data));
  const sig = base64UrlEncode(new Uint8Array(sigBuf));
  return `${data}.${sig}`;
}

/**
 * Verifies signed token and returns decoded payload or null.
 */
export async function verifyDeviceToken(token, secret) {
  if (!token || !token.includes('.')) return null;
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
    return payload;
  } catch {
    return null;
  }
}

/**
 * Extracts and validates Bearer token from request headers.
 */
export async function getAuthenticatedUser(request, env) {
  const auth = request.headers.get('Authorization') || '';
  if (!auth.startsWith('Bearer ')) return null;
  return verifyDeviceToken(auth.slice(7).trim(), env.JWT_SECRET);
}

/**
 * Sliding-window Rate Limiter (prevents bulk DB scraping).
 * Returns { allowed: boolean, remaining: number }.
 */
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

  // Fast isolate-local rate window (works in Free Tier without burning KV write quotas!)
  const cur = MEMORY_RATE_WINDOWS.get(key) || 0;
  if (cur >= maxRequests) return { allowed: false, remaining: 0 };
  MEMORY_RATE_WINDOWS.set(key, cur + 1);
  if (MEMORY_RATE_WINDOWS.size > 5000) MEMORY_RATE_WINDOWS.clear();
  return { allowed: true, remaining: Math.max(0, maxRequests - cur - 1) };
}
