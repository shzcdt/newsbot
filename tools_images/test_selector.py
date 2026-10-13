#!/usr/bin/env python3
"""Замер токенов: один запрос к DeepSeek «выбери картинку из кандидатов».
Два формата списка кандидатов: full (теги+описание) и compact (только теги)."""

import json
import os
import sqlite3
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))

# ключ из .env (без вывода в консоль)
key = ""
with open(os.path.join(HERE, "..", ".env")) as f:
    for line in f:
        if line.startswith("DEEPSEEK_API_KEY="):
            key = line.split("=", 1)[1].strip()

con = sqlite3.connect(os.path.join(HERE, "..", "data", "newsbot.db"))
post = con.execute(
    "select text from drafts where text is not null order by id desc limit 1").fetchone()[0]
rows = con.execute("""
    select i.id, i.description, group_concat(t.tag) tags
    from images i left join image_tags t on t.image_id = i.id
    where i.status in ('tagged','approved') and i.nsfw = 0
    group by i.id order by i.id limit 25""").fetchall()

SYSTEM = ("Ты выбираешь картинку для поста Telegram-канала про экономику, политику и юмор. "
          "Верни СТРОГО один JSON: {\"image_id\": <число>} — если подходит какая-то, "
          "или {\"image_id\": null} — если ни одна не подходит.")


def build(fmt):
    lines = []
    for img_id, desc, tags in rows:
        d = (desc or "—").strip()
        t = (tags or "—").strip()
        if fmt == "full":
            lines.append(f"{img_id} | {t} | {d}")
        else:
            short = t.replace("тип:", "").replace("настроение:", "") or "—"
            lines.append(f"{img_id} | {short}")
    head = "ПОСТ ДЛЯ ПУБЛИКАЦИИ:\n" + post.strip() + "\n\nКАНДИДАТЫ (id | теги | описание):\n"
    if fmt == "compact":
        head = "ПОСТ ДЛЯ ПУБЛИКАЦИИ:\n" + post.strip() + "\n\nКАНДИДАТЫ (id | теги):\n"
    return head + "\n".join(lines) + ("\n\nПравила: выбери ОДНУ наиболее подходящую к посту. "
                                      "Если ничего не подходит — image_id: null.")


def call(prompt):
    req = urllib.request.Request(
        "https://api.deepseek.com/chat/completions",
        data=json.dumps({
            "model": "deepseek-chat",
            "messages": [{"role": "system", "content": SYSTEM},
                         {"role": "user", "content": prompt}],
            "temperature": 0.1, "max_tokens": 100,
        }).encode(),
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + key})
    return json.loads(urllib.request.urlopen(req, timeout=60).read())


for fmt in ("full", "compact"):
    prompt = build(fmt)
    r = call(prompt)
    u = r["usage"]
    choice = r["choices"][0]["message"]["content"]
    print(f"[{fmt}] кандидатов: {len(rows)}, длина промпта: {len(prompt)} знаков")
    print(f"  prompt_tokens={u['prompt_tokens']}, completion_tokens={u['completion_tokens']}, "
          f"итого={u['total_tokens']}")
    print(f"  ответ: {choice[:120]}")
    print()
