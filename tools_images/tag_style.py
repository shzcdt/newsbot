#!/usr/bin/env python3
"""
Размечает картинки из style_study/raw через локальную Ollama vision-модель.
Результат: style_study/tags.json — {post_id: {type, theme, mood, nsfw, description}}

Запуск:
    python3 tag_style.py --limit 30          # пилот
    python3 tag_style.py                     # все
"""

import argparse
import base64
import json
import os
import sys
import time
import urllib.request

OLLAMA = "http://localhost:11434/api/chat"
MODEL = os.environ.get("VISION_MODEL", "qwen2.5vl:3b")

PROMPT = """Ты описываешь картинку для архива Telegram-канала новостей и юмора.
Верни СТРОГО один JSON без пояснений, по схеме:
{"type": "кадр-видео|скриншот-новости|скриншот-переписки|скриншот-заявления|текстовая-карточка|мем|фото|инфографика",
 "theme": "о чём картинка, до 6 слов",
 "mood": "нейтрально|ирония|торжество|кризис|юмор",
 "nsfw": false,
 "description": "одно предложение по-русски, до 15 слов"}
Поле type — ровно один вариант из списка."""


def ollama_tag(image_path):
    with open(image_path, "rb") as f:
        b64 = base64.b64encode(f.read()).decode()
    req = urllib.request.Request(OLLAMA, data=json.dumps({
        "model": MODEL,
        "messages": [{"role": "user", "content": PROMPT, "images": [b64]}],
        "format": "json",
        "stream": False,
        "options": {"temperature": 0.1},
    }).encode(), headers={"Content-Type": "application/json"})
    resp = json.loads(urllib.request.urlopen(req, timeout=180).read())
    content = resp.get("message", {}).get("content", "")
    try:
        return json.loads(content)
    except json.JSONDecodeError:
        return {"raw": content[:200]}


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    study = os.path.join(here, "..", "style_study")
    raw = os.path.join(study, "raw")
    tags_path = os.path.join(study, "tags.json")

    tags = {}
    if os.path.exists(tags_path):
        with open(tags_path) as f:
            tags = json.load(f)

    files = sorted(os.listdir(raw))
    todo = [f for f in files if f.endswith(".jpg") and os.path.splitext(f)[0] not in tags]

    if "--limit" in sys.argv:
        limit = int(sys.argv[sys.argv.index("--limit") + 1])
        todo = todo[:limit]

    print(f"Модель: {MODEL}, к разметке: {len(todo)}")
    ok = fail = 0
    for i, fname in enumerate(todo, 1):
        pid = os.path.splitext(fname)[0]
        try:
            res = ollama_tag(os.path.join(raw, fname))
            tags[pid] = res
            ok += 1
        except Exception as e:
            tags[pid] = {"error": str(e)[:150]}
            fail += 1
            time.sleep(2)
        if i % 10 == 0:
            print(f"{i}/{len(todo)} (ok={ok}, err={fail})")
            with open(tags_path, "w") as f:
                json.dump(tags, f, ensure_ascii=False, indent=1)
        time.sleep(0.2)

    with open(tags_path, "w") as f:
        json.dump(tags, f, ensure_ascii=False, indent=1)
    print(f"Готово: ok={ok}, err={fail}, всего размечено {len(tags)}")


if __name__ == "__main__":
    main()
