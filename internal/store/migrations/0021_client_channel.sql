CREATE TABLE client_devices (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    platform TEXT NOT NULL,
    os_version TEXT NOT NULL DEFAULT '',
    app_version TEXT NOT NULL DEFAULT '',
    token_hash BLOB NOT NULL UNIQUE,
    paired_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL DEFAULT '',
    last_link TEXT NOT NULL DEFAULT '',
    revoked_at TEXT NOT NULL DEFAULT ''
);

CREATE INDEX idx_client_devices_active ON client_devices(revoked_at, last_seen_at DESC);

CREATE TABLE client_pairings (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    code TEXT NOT NULL DEFAULT '',
    token_hash BLOB,
    device_name TEXT NOT NULL DEFAULT '',
    platform TEXT NOT NULL DEFAULT '',
    os_version TEXT NOT NULL DEFAULT '',
    app_version TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL,
    device_id TEXT NOT NULL DEFAULT '',
    issued_token TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL
);

CREATE INDEX idx_client_pairings_code ON client_pairings(code, status);
CREATE INDEX idx_client_pairings_expires ON client_pairings(expires_at);

CREATE TABLE library_changes (
    version INTEGER PRIMARY KEY AUTOINCREMENT,
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    action TEXT NOT NULL,
    changed_at TEXT NOT NULL
);

CREATE INDEX idx_library_changes_entity ON library_changes(entity_type, entity_id);
