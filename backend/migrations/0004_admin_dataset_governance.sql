-- Kashif Shield v2.9+ Admin Dataset Governance & Safe Rollback
ALTER TABLE datasets ADD COLUMN source TEXT NOT NULL DEFAULT '';
ALTER TABLE datasets ADD COLUMN license TEXT NOT NULL DEFAULT '';
ALTER TABLE datasets ADD COLUMN checksum TEXT NOT NULL DEFAULT '';
ALTER TABLE datasets ADD COLUMN published_at INTEGER NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS dataset_record_history (
  dataset_id TEXT NOT NULL,
  phone TEXT NOT NULL,
  previous_json TEXT,
  PRIMARY KEY (dataset_id, phone)
);
CREATE INDEX IF NOT EXISTS idx_dataset_history_id ON dataset_record_history(dataset_id);

CREATE TABLE IF NOT EXISTS admin_audit_logs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  action TEXT NOT NULL,
  entity_type TEXT NOT NULL DEFAULT '',
  entity_id TEXT NOT NULL DEFAULT '',
  details_json TEXT NOT NULL DEFAULT '{}',
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_admin_audit_created ON admin_audit_logs(created_at DESC);
