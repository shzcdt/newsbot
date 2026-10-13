#!/usr/bin/env python3
"""
Пре-теггинг картинок из БД (images.status='untagged') локальной vision-моделью.
Результат: images.status='tagged', description заполнен, теги в image_tags.
Финальное решение — за ИИ-помощником (review → approved/rejected).

Запуск:
    python3 tag_db.py --limit 30
"""

import argparse
import base64
import json
import os
import sqlite3
import sys
import time
import urllib.request

OLLAMA = "http://localhost:11434/api/chat"
MODEL = os.environ.get("VISION_MODEL", "qwen2.5vl:3b")

TAGS = [
    # тема
    "политика", "экономика", "деньги", "банки", "биржа-графики", "крипта",
    "технологии", "наука", "спорт", "курьёз", "Трамп", "США", "Россия", "ЕС",
    "Китай", "Ближний Восток", "транспорт", "город", "толпа-люди", "офис-работа",
    "торговля", "природа", "еда", "животные",
    # тип (один)
    "тип:фото", "тип:инфографика", "тип:скриншот", "тип:логотип", "тип:мем",
    "тип:коллаж",
    # настроение
    "настроение:нейтрально", "настроение:ирония", "настроение:торжество",
    "настроение:кризис", "настроение:юмор",
]

PROMPT = """Посмотри на картинку для архива Telegram-канала новостей и юмора.
Верни СТРОГО один JSON без пояснений:
{"tags": ["3-6 тегов СТРОГО из списка"], "description": "одно предложение по-русски, до 15 слов", "nsfw": false}
Список тегов: """ + ", ".join(TAGS) + """
Не придумывай своих тегов. Один из тегов обязательно типа:… """


def ollama_tag(path):
    with open(path, "rb") as f:
        b64 = base64.b64encode(f.read()).decode()
    req = urllib.request.Request(OLLAMA, data=json.dumps({
        "model": MODEL,
        "messages": [{"role": "user", "content": PROMPT, "images": [b64]}],
        "format": "json",
        "stream": False,
        "options": {"temperature": 0.1},
    }).encode(), headers={"Content-Type": "application/json"})
    resp = json.loads(urllib.request.urlopen(req, timeout=240).read())
    content = resp.get("message", {}).get("content", "")
    return json.loads(content)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=30)
    args = ap.parse_args()

    con = sqlite3.connect(os.path.abspath(os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "..", "data", "newsbot.db")))
    rows = con.execute(
        "select id, file_path from images where status='untagged' order by id limit ?",
        (args.limit,)).fetchall()
    print(f"к разметке: {len(rows)}")

    ok = fail = 0
    for img_id, path in rows:
        if not os.path.exists(path):
            con.execute("update images set status='rejected', description='файл потерян' where id=?", (img_id,))
            con.commit()
            continue
        try:
            res = ollama_tag(path)
            tags = [t.strip() for t in res.get("tags", []) if t.strip() in TAGS]
            desc = (res.get("description") or "")[:200]
            nsfw = 1 if res.get("nsfw") else 0
            con.execute("update images set status='tagged', description=?, nsfw=? where id=?",
                        (desc, nsfw, img_id))
            con.execute("delete from image_tags where image_id=?", (img_id,))
            for t in tags:
                con.execute("insert or ignore into image_tags (image_id, tag) values (?,?)", (img_id, t))
            con.commit()
            ok += 1
        except Exception as e:
            print(f"#{img_id}: {str(e)[:100]}")
            fail += 1
            time.sleep(2)
        if (ok + fail) % 10 == 0:
            print(f"{ok + fail}/{len(rows)}")

    left = con.execute("select count(*) from images where status='untagged'").fetchone()[0]
    print(f"Готово: ok={ok}, err={fail}; осталось untagged: {left}")


if __name__ == "__main__":
    main()
