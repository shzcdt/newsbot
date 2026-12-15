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
    video_path          TEXT,                      -- мем-видео к посту (локальный файл)
    status              TEXT DEFAULT 'new',   -- new | sent | published | rejected
    tg_message_id       INTEGER,
    channel_message_id   INTEGER,
    created_at          TEXT DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS seen_hashes (
    hash           TEXT PRIMARY KEY,
    first_seen_at  TEXT DEFAULT CURRENT_TIMESTAMP
);

-- Рантайм-настройки (пауза, оверраиды панели): name → value
CREATE TABLE IF NOT EXISTS settings (
    name         TEXT PRIMARY KEY,
    value        TEXT,
    updated_at   TEXT DEFAULT CURRENT_TIMESTAMP
);

-- ── Фаза 2: БД картинок ──────────────────────────────────────
CREATE TABLE IF NOT EXISTS images (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    file_path     TEXT UNIQUE,
    source_url    TEXT,
    source_name   TEXT,
    license       TEXT,
    width         INTEGER,
    height        INTEGER,
    bytes         INTEGER,
    phash         TEXT,
    description   TEXT,
    nsfw          INTEGER DEFAULT 0,
    status        TEXT DEFAULT 'untagged',  -- untagged | tagged | review | approved | rejected
    reviewed_by   TEXT,                     -- '' = только модель, 'ai-agent' = проверено ИИ-помощником
    times_used    INTEGER DEFAULT 0,
    last_used_at  TEXT,
    added_at      TEXT DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS image_tags (
    image_id INTEGER REFERENCES images(id),
    tag      TEXT,
    PRIMARY KEY (image_id, tag)
);

CREATE INDEX IF NOT EXISTS idx_news_status     ON news(status);
CREATE INDEX IF NOT EXISTS idx_news_published  ON news(published_at);
CREATE INDEX IF NOT EXISTS idx_own_published   ON own_posts(published_at);
CREATE INDEX IF NOT EXISTS idx_images_status   ON images(status);
CREATE INDEX IF NOT EXISTS idx_images_phash    ON images(phash);
CREATE INDEX IF NOT EXISTS idx_image_tags_tag  ON image_tags(tag);

CREATE TABLE IF NOT EXISTS settings (
    name        TEXT PRIMARY KEY,
    value       TEXT,
    updated_at  TEXT
);
