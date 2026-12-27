-- Media whose file was not found the last time the application looked for it.
CREATE TABLE media_missing
(
    media_id    BIGINT PRIMARY KEY REFERENCES media (id) ON DELETE CASCADE,
    detected_at TIMESTAMP NOT NULL
);

-- Library folders that exist only to hold files found by "Locate files". A rescan checks those
-- files, but imports nothing else from such a folder.
CREATE TABLE tracked_root
(
    import_root_id BIGINT PRIMARY KEY REFERENCES import_root (id) ON DELETE CASCADE
);
