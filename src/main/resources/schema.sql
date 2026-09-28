-- Схема БД (SQLite). Создаётся идемпотентно при каждом старте.

CREATE TABLE IF NOT EXISTS news (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    source        TEXT,
    title         TEXT,
    text          TEXT,
    url           TEXT UNIQUE,
    image_url     TEXT,
    published_at  TEXT,
    hash          TEXT,
    embedding     BLOB,
    status        TEXT DEFAULT 'new',   -- new | duplicate | filtered | rewritten | sent | published | rejected
    created_at    TEXT DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS own_posts (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    message_id    INTEGER UNIQUE,
    title         TEXT,
    text          TEXT,
    url           TEXT,
    published_at  TEXT,
    hash          TEXT,
    embedding     BLOB,
    created_at    TEXT DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS drafts (
    id                  INTEGER PRIMARY KEY AUTOINCREMENT,
    news_id             INTEGER,
    text                TEXT,
    image_url           TEXT,
    status              TEXT DEFAULT 'new',   -- new | sent | published | rejected
    tg_message_id       INTEGER,
    channel_message_id  INTEGER,
    created_at          TEXT DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS seen_hashes (
    hash           TEXT PRIMARY KEY,
    first_seen_at  TEXT DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_news_status    ON news(status);
CREATE INDEX IF NOT EXISTS idx_news_published ON news(published_at);
CREATE INDEX IF NOT EXISTS idx_own_published  ON own_posts(published_at);
