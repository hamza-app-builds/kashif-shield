-- Kashif Shield — Cloudflare D1 Schema (SQLite-compatible, horizontally shardable)

CREATE TABLE IF NOT EXISTS phone_records (
    phone TEXT PRIMARY KEY,
    country TEXT NOT NULL DEFAULT 'EG',
    name_ar TEXT NOT NULL DEFAULT '',
    name_en TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL DEFAULT 'personal',
    carrier TEXT NOT NULL DEFAULT '',
    city TEXT NOT NULL DEFAULT '',
    address TEXT NOT NULL DEFAULT '',
    website TEXT NOT NULL DEFAULT '',
    email TEXT NOT NULL DEFAULT '',
    avatar_url TEXT NOT NULL DEFAULT '',
    social_json TEXT NOT NULL DEFAULT '{}',
    verified INTEGER NOT NULL DEFAULT 0,
    trust_score REAL NOT NULL DEFAULT 0.7,
    spam_score INTEGER NOT NULL DEFAULT 0,
    report_count INTEGER NOT NULL DEFAULT 0,
    unlisted INTEGER NOT NULL DEFAULT 0,
    dataset_id TEXT NOT NULL DEFAULT 'seed',
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_phone_category ON phone_records(category);
CREATE INDEX IF NOT EXISTS idx_phone_spam ON phone_records(spam_score DESC);
CREATE INDEX IF NOT EXISTS idx_phone_dataset ON phone_records(dataset_id);
CREATE INDEX IF NOT EXISTS idx_phone_country ON phone_records(country);

CREATE TABLE IF NOT EXISTS contact_tags (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    phone TEXT NOT NULL,
    tag_text TEXT NOT NULL,
    normalized_tag TEXT NOT NULL,
    contributor_hash TEXT NOT NULL,
    trust_weight REAL NOT NULL DEFAULT 1.0,
    is_offensive INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_tags_phone ON contact_tags(phone);
CREATE UNIQUE INDEX IF NOT EXISTS idx_tags_unique ON contact_tags(phone, normalized_tag, contributor_hash);

CREATE TABLE IF NOT EXISTS lookup_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    target_phone TEXT NOT NULL,
    viewer_phone TEXT NOT NULL DEFAULT '',
    viewer_name TEXT NOT NULL DEFAULT '',
    ghost_mode INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_lookup_target ON lookup_events(target_phone, created_at DESC);

CREATE TABLE IF NOT EXISTS datasets (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    source_type TEXT NOT NULL,
    raw_count INTEGER NOT NULL DEFAULT 0,
    clean_count INTEGER NOT NULL DEFAULT 0,
    rejected_count INTEGER NOT NULL DEFAULT 0,
    flagged_scam_count INTEGER NOT NULL DEFAULT 0,
    r2_delta_key TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'active',
    uploaded_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS family_links (
    id TEXT PRIMARY KEY,
    guardian_phone TEXT NOT NULL,
    guardian_name TEXT NOT NULL DEFAULT '',
    protected_phone TEXT NOT NULL DEFAULT '',
    protected_label TEXT NOT NULL DEFAULT 'أحد أفراد العائلة',
    pairing_code TEXT NOT NULL UNIQUE,
    status TEXT NOT NULL DEFAULT 'pending',
    auto_hangup_otp INTEGER NOT NULL DEFAULT 1,
    fcm_token_guardian TEXT NOT NULL DEFAULT '',
    fcm_token_protected TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_family_guardian ON family_links(guardian_phone);
CREATE INDEX IF NOT EXISTS idx_family_protected ON family_links(protected_phone);

CREATE TABLE IF NOT EXISTS family_alerts (
    id TEXT PRIMARY KEY,
    link_id TEXT NOT NULL,
    guardian_phone TEXT NOT NULL,
    protected_phone TEXT NOT NULL,
    protected_label TEXT NOT NULL DEFAULT '',
    caller_phone TEXT NOT NULL,
    risk_score INTEGER NOT NULL,
    reason TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'active',
    remote_command TEXT NOT NULL DEFAULT '',
    command_acked INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_alerts_guardian ON family_alerts(guardian_phone, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_alerts_protected_cmd ON family_alerts(protected_phone, command_acked);

CREATE TABLE IF NOT EXISTS store_apps (
    slug TEXT PRIMARY KEY,
    name_ar TEXT NOT NULL,
    name_en TEXT NOT NULL,
    tagline_ar TEXT NOT NULL,
    description_ar TEXT NOT NULL,
    category TEXT NOT NULL DEFAULT 'tools',
    latest_version TEXT NOT NULL,
    version_code INTEGER NOT NULL DEFAULT 1,
    apk_r2_key TEXT NOT NULL DEFAULT '',
    apk_download_url TEXT NOT NULL DEFAULT '',
    apk_sha256 TEXT NOT NULL DEFAULT '',
    apk_size_bytes INTEGER NOT NULL DEFAULT 0,
    virustotal_url TEXT NOT NULL DEFAULT '',
    changelog_ar TEXT NOT NULL DEFAULT '',
    downloads_count INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);
