#!/usr/bin/env python3
"""Генерирует style_study/gallery.html — сетка картинок с тегами из tags.json."""

import json
import os
import html

here = os.path.dirname(os.path.abspath(__file__))
study = os.path.join(here, "..", "style_study")
raw = os.path.join(study, "raw")
tags_path = os.path.join(study, "tags.json")
out = os.path.join(study, "gallery.html")

tags = {}
if os.path.exists(tags_path):
    with open(tags_path) as f:
        tags = json.load(f)

MOOD_COLOR = {
    "юмор": "#e8f5e9", "ирония": "#fff8e1", "нейтрально": "#f5f5f5",
    "торжественно": "#e3f2fd", "кризис": "#ffebee",
}

cards = []
for fname in sorted(os.listdir(raw)):
    if not fname.endswith(".jpg"):
        continue
    pid = os.path.splitext(fname)[0]
    t = tags.get(pid)
    if t is None:
        info = '<div class="tag pending">⏳ размечается…</div>'
    elif "error" in t or "raw" in t:
        info = f'<div class="tag err">⚠️ ошибка: {html.escape(str(t)[:80])}</div>'
    else:
        mood = html.escape(str(t.get("mood", "")))
        color = MOOD_COLOR.get(t.get("mood", ""), "#f5f5f5")
        info = (
            f'<div class="tag" style="background:{color}">'
            f'<b>{html.escape(str(t.get("type", "")))}</b> · {mood}<br>'
            f'{html.escape(str(t.get("theme", "")))}<br>'
            f'<span class="desc">{html.escape(str(t.get("description", "")))}</span></div>'
        )
    cards.append(
        f'<div class="card"><img src="raw/{fname}" loading="lazy">'
        f'<div class="pid">#{pid}</div>{info}</div>'
    )

page = f"""<!DOCTYPE html><html><head><meta charset="utf-8">
<title>Стиль канала — {len(cards)} картинок</title><style>
body {{ font-family: -apple-system, sans-serif; background: #fafafa; margin: 20px; }}
h1 {{ font-size: 20px; }}
.grid {{ display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 14px; }}
.card {{ background: white; border-radius: 10px; padding: 8px; box-shadow: 0 1px 4px rgba(0,0,0,.12); }}
.card img {{ width: 100%; border-radius: 6px; display: block; }}
.pid {{ color: #999; font-size: 11px; margin: 4px 0; }}
.tag {{ font-size: 12px; border-radius: 6px; padding: 6px; margin-top: 4px; line-height: 1.35; }}
.desc {{ color: #555; }}
.pending {{ background: #fffde7; color: #888; }}
.err {{ background: #ffebee; color: #b71c1c; }}
</style></head><body>
<h1>🖼 Стиль канала @WhatTrumpTalking — {len(cards)} фото (размечено {len(tags)})</h1>
<p>Жёлтая плашка «размечается» — полный прогон ещё идёт. Обновите страницу позже.</p>
<div class="grid">
{chr(10).join(cards)}
</div></body></html>"""

with open(out, "w") as f:
    f.write(page)
print(f"Галерея: {out} ({len(cards)} картинок, размечено {len(tags)})")
