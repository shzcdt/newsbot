#!/usr/bin/env python3
"""
Фаза 2: собирает картинки из интернета в БД (news.db → таблица images).
Источники: Wikimedia Commons (Openverse закрыт Cloudflare'ом).
Без Ollama: теги назначаются из поискового запроса, описание — из названия файла-источника.
Статус после сбора: review (ждёт личной проверки ИИ-помощником).

Запуск:
    python3 collect_web.py --per-query 15
"""

import argparse
import json
import os
import re
import sqlite3
import sys
import time
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from imghash import ahash_file, hamming  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
DB = os.path.abspath(os.path.join(HERE, "..", "data", "newsbot.db"))
IMG_DIR = os.path.abspath(os.path.join(HERE, "..", "images_store"))
UA = {"User-Agent": "Mozilla/5.0 (newsbot collector; contact: editor)"}

# (запрос, [теги из словаря]) — теги присваиваются всем картинкам запроса
WIKI_QUERIES = [
    ("stock exchange trading floor", ["экономика", "биржа-графики", "ЕС"]),
    ("central bank building", ["банки", "экономика"]),
    ("bitcoin coin", ["крипта", "деньги"]),
    ("golden toilet", ["курьёз", "настроение:ирония"]),
    ("superyacht", ["деньги", "настроение:ирония"]),
    ("capybara", ["животные", "настроение:юмор"]),
    ("banknotes pile", ["деньги"]),
    ("automated teller machine", ["банки", "технологии"]),
    ("stock market index chart", ["биржа-графики", "экономика"]),
    ("shibuya crossing", ["город", "толпа-люди"]),
    ("food market stall", ["еда", "торговля"]),
    ("red sports car", ["транспорт", "настроение:ирония"]),
]


def fetch(url, timeout=45):
    req = urllib.request.Request(url, headers=UA)
    return urllib.request.urlopen(req, timeout=timeout).read()


def get_json(url):
    return json.loads(fetch(url).decode("utf-8", "replace"))


def db_connect():
    con = sqlite3.connect(DB)
    con.execute("PRAGMA journal_mode=WAL")
    return con


def load_phashes(con):
    return {r[0] for r in con.execute("select phash from images where phash is not null")}


def is_duplicate(ph, known):
    if ph in known:
        return True
    return any(hamming(ph, other) <= 6 for other in known)


def save_image(con, data, source_url, source_name, license_, known, tags, desc):
    tmp = os.path.join(IMG_DIR, "_tmp.bin")
    with open(tmp, "wb") as f:
        f.write(data)
    ph = ahash_file(tmp)
    if ph is None or is_duplicate(ph, known):
        os.remove(tmp)
        return False
    try:
        from PIL import Image
        with Image.open(tmp) as im:
            w, h = im.size
    except Exception:
        os.remove(tmp)
        return False
    path = os.path.join(IMG_DIR, ph[:12] + ".jpg")
    os.replace(tmp, path)
    con.execute(
        "insert into images (file_path, source_url, source_name, license, width, height,"
        " bytes, phash, description, status) values (?,?,?,?,?,?,?,?,?, 'review')",
        (path, source_url, source_name, license_, w, h, len(data), ph, desc))
    img_id = con.execute("select last_insert_rowid()").fetchone()[0]
    for t in tags:
        con.execute("insert or ignore into image_tags (image_id, tag) values (?,?)", (img_id, t))
    con.commit()
    known.add(ph)
    return True


def size_ok(w, h):
    return bool(w and h and 400 <= min(w, h) and max(w, h) <= 8000)


def clean_title(title):
    """File:Cat November 2010-1a.jpg → «Cat November 2010-1a»"""
    t = re.sub(r"^(File|Image):", "", title or "", flags=re.I)
    t = os.path.splitext(t)[0].replace("_", " ").strip()
    return t[:150]


def collect_wikimedia(con, query, tags, limit, known):
    api = ("https://commons.wikimedia.org/w/api.php?" + urllib.parse.urlencode({
        "action": "query", "format": "json", "generator": "search",
        "gsrsearch": f"filetype:bitmap {query}", "gsrnamespace": "6", "gsrlimit": 40,
        "prop": "imageinfo", "iiprop": "url|size|extmetadata", "iiurlwidth": 1024,
    }))
    try:
        pages = (get_json(api).get("query", {}) or {}).get("pages", {})
    except Exception as e:
        print(f"wikimedia «{query}»: {e}")
        return 0
    added = 0
    for p in pages.values():
        if added >= limit:
            break
        ii = (p.get("imageinfo") or [{}])[0]
        w, h = ii.get("width"), ii.get("height")
        if not size_ok(w, h):
            continue
        url = ii.get("thumburl") or ii.get("url")
        if not url:
            continue
        try:
            data = fetch(url)
        except Exception:
            continue
        if len(data) < 15_000 or len(data) > 6_000_000:
            continue
        em = ii.get("extmetadata") or {}
        lic = str((em.get("LicenseShortName", {}) or {}).get("value", "unknown"))
        desc = clean_title(p.get("title"))
        if save_image(con, data, ii.get("descriptionurl") or url,
                      "wikimedia", lic, known, tags, desc):
            added += 1
        time.sleep(0.2)
    return added


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--per-query", type=int, default=15)
    args = ap.parse_args()

    os.makedirs(IMG_DIR, exist_ok=True)
    con = db_connect()
    known = load_phashes(con)
    print(f"в базе уже {len(known)} хэшей")

    total = 0
    for query, tags in WIKI_QUERIES:
        n = collect_wikimedia(con, query, tags, args.per_query, known)
        total += n
        print(f"wikimedia «{query}»: +{n} (теги: {', '.join(tags)})")

    cnt = con.execute("select count(*) from images").fetchone()[0]
    print(f"Итого добавлено {total}; в базе всего {cnt} картинок")


if __name__ == "__main__":
    main()
