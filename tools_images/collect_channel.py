#!/usr/bin/env python3
"""
Этап 0: собирает фото из истории Telegram-канала (веб-превью t.me/s)
для анализа стиля. Только стандартная библиотека.

Запуск:
    python3 collect_channel.py --channel WhatTrumpTalking --max-posts 600
Результат: newsbot/style_study/raw/<post_id>.jpg + manifest.json
"""

import argparse
import json
import os
import re
import socket
import sys
import time
import urllib.request

# Некоторые сети отдают сломанный IPv6 — предпочитаем IPv4
_orig_getaddrinfo = socket.getaddrinfo


def _getaddrinfo_ipv4_first(*args, **kwargs):
    res = _orig_getaddrinfo(*args, **kwargs)
    return [r for r in res if r[0] == socket.AF_INET] + [r for r in res if r[0] != socket.AF_INET]


socket.getaddrinfo = _getaddrinfo_ipv4_first

UA = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
      "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36")
BG_URL = re.compile(r"url\('([^']+)'")
POST_ID = re.compile(r'data-post="[^"]*/(\d+)"')


def fetch(url, timeout=30):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Referer": "https://t.me/"})
    return urllib.request.urlopen(req, timeout=timeout).read()


def extract_photos(html):
    """Возвращает [(post_id, photo_url)] с одной страницы превью."""
    out = []
    # Резаем страницу по границам постов, чтобы фото не «переползали» между постами
    chunks = re.split(r'data-post="', html)
    for chunk in chunks[1:]:
        m = POST_ID.search('data-post="' + chunk[:80])
        if not m:
            continue
        pid = int(m.group(1))
        # фото поста и обложка видео — оба как background-image
        for cm in BG_URL.finditer(chunk[:6000]):
            url = cm.group(1)
            if "telesco.pe" in url or "cdn" in url:
                out.append((pid, url))
                break
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--channel", default="WhatTrumpTalking")
    ap.add_argument("--max-posts", type=int, default=600)
    ap.add_argument("--out", default=None)
    args = ap.parse_args()

    here = os.path.dirname(os.path.abspath(__file__))
    out_dir = args.out or os.path.join(here, "..", "style_study", "raw")
    out_dir = os.path.abspath(out_dir)
    os.makedirs(out_dir, exist_ok=True)
    manifest_path = os.path.join(os.path.dirname(out_dir), "manifest.json")

    manifest = {}
    if os.path.exists(manifest_path):
        with open(manifest_path) as f:
            manifest = json.load(f)

    seen_ids = {int(k) for k in manifest.keys()}
    collected, downloaded = 0, 0
    before = ""

    for page in range(1, 40):
        url = f"https://t.me/s/{args.channel}{before}"
        html = None
        for attempt in (1, 2, 3):
            try:
                html = fetch(url).decode("utf-8", "replace")
                break
            except Exception as e:
                print(f"страница {page}: попытка {attempt}/3 — {e}")
                time.sleep(5 * attempt)
        if html is None:
            print(f"страница {page} недоступна после 3 попыток; останавливаюсь")
            break

        photos = extract_photos(html)
        if not photos:
            print(f"страница {page}: постов с фото нет — конец истории")
            break

        new_on_page = 0
        min_id = None
        for pid, purl in photos:
            min_id = pid if min_id is None else min(min_id, pid)
            if pid in seen_ids or purl in {v.get("url") for v in manifest.values()}:
                continue
            ext = ".jpg"
            path = os.path.join(out_dir, f"{pid}{ext}")
            try:
                data = fetch(purl, timeout=45)
                with open(path, "wb") as f:
                    f.write(data)
                manifest[str(pid)] = {"url": purl, "file": path, "bytes": len(data)}
                seen_ids.add(pid)
                collected += 1
                downloaded += 1
                new_on_page += 1
                if collected % 25 == 0:
                    print(f"скачано {collected} (всего в manifest {len(manifest)})")
                if len(manifest) >= args.max_posts:
                    break
            except Exception as e:
                print(f"пост {pid}: фото не скачалось: {e}")
            time.sleep(0.3)
        if len(manifest) >= args.max_posts:
            break
        if new_on_page == 0 and page > 1:
            print("новых фото на странице нет — конец истории")
            break
        before = f"?before={min_id}"

    with open(manifest_path, "w") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    print(f"Готово: скачано {downloaded}, всего фото в manifest: {len(manifest)}")
    print(f"Папка: {out_dir}")


if __name__ == "__main__":
    main()
