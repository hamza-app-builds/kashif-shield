-- Kashif Shield v2.6.0 Migration — Moderation Queue (Business Verification, Scam Reviews, Removal Requests) & Device Notification Tokens

CREATE TABLE IF NOT EXISTS moderation_submissions (
    id TEXT PRIMARY KEY,
    submission_type TEXT NOT NULL, -- 'business' | 'removal' | 'scam_review'
    phone TEXT NOT NULL,
    name_ar TEXT NOT NULL DEFAULT '',
    name_en TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL DEFAULT 'business',
    city TEXT NOT NULL DEFAULT '',
    address TEXT NOT NULL DEFAULT '',
    website TEXT NOT NULL DEFAULT '',
    notes TEXT NOT NULL DEFAULT '',
    submitted_by TEXT NOT NULL DEFAULT '',
    source_channel TEXT NOT NULL DEFAULT 'android', -- 'android' | 'telegram' | 'web'
    status TEXT NOT NULL DEFAULT 'pending', -- 'pending' | 'approved' | 'rejected'
    reviewed_at INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_mod_status ON moderation_submissions(status, created_at DESC);

CREATE TABLE IF NOT EXISTS device_push_tokens (
    phone TEXT NOT NULL,
    device_id TEXT NOT NULL,
    fcm_token TEXT NOT NULL,
    platform TEXT NOT NULL DEFAULT 'android',
    updated_at INTEGER NOT NULL,
    PRIMARY KEY (phone, device_id)
);
