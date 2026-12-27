-- Kashif Shield v2.8.0 Migration — Verified Phone OTP Challenges, Revocable Device Sessions & Telegram Phone Verification

CREATE TABLE IF NOT EXISTS auth_otps (
    id TEXT PRIMARY KEY,
    phone TEXT NOT NULL,
    device_id TEXT NOT NULL,
    code_hash TEXT NOT NULL,
    salt TEXT NOT NULL,
    channel TEXT NOT NULL DEFAULT 'telegram', -- 'telegram' | 'sms'
    attempts INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 5,
    consumed INTEGER NOT NULL DEFAULT 0,
    expires_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_auth_otps_phone ON auth_otps(phone, created_at DESC);

CREATE TABLE IF NOT EXISTS auth_sessions (
    session_id TEXT PRIMARY KEY,
    phone TEXT NOT NULL,
    device_id TEXT NOT NULL,
    refresh_token_hash TEXT NOT NULL,
    revoked_at INTEGER NOT NULL DEFAULT 0,
    expires_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_auth_sessions_phone ON auth_sessions(phone, revoked_at);
CREATE INDEX IF NOT EXISTS idx_auth_sessions_refresh ON auth_sessions(refresh_token_hash);

CREATE TABLE IF NOT EXISTS phone_accounts (
    phone TEXT PRIMARY KEY,
    primary_device_id TEXT NOT NULL,
    telegram_chat_id TEXT NOT NULL DEFAULT '',
    telegram_user_id TEXT NOT NULL DEFAULT '',
    verified_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS family_command_receipts (
    command_key TEXT PRIMARY KEY,
    alert_id TEXT NOT NULL,
    command TEXT NOT NULL,
    guardian_phone TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
