CREATE TABLE IF NOT EXISTS diagnostic_reports (
    report_id TEXT PRIMARY KEY,
    event_id TEXT,
    installation_id TEXT NOT NULL,
    feature TEXT NOT NULL,
    stage TEXT NOT NULL,
    error_type TEXT NOT NULL,
    error_code TEXT NOT NULL,
    error_message TEXT NOT NULL,
    suggested_fix TEXT NOT NULL,
    app_version TEXT NOT NULL,
    android_api INTEGER,
    device_model TEXT,
    received_at TEXT NOT NULL,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_diagnostic_reports_install_time
    ON diagnostic_reports (installation_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_diagnostic_reports_time
    ON diagnostic_reports (created_at DESC);
