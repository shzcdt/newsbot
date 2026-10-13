#!/usr/bin/env python3
"""Генерирует db_overview.html — визуальный обзор БД картинок: статистика + сетка."""

import html
import os
import sqlite3

HERE = os.path.dirname(os.path.abspath(__file__))
DB = os.path.abspath(os.path.join(HERE, "..", "data", "newsbot.db"))
OUT = os.path.join(HERE, "..", "style_study", "db_overview.html")

con = sqlite3.connect(DB)
con.row_factory = sqlite3.Row

stats = {r["status"]: r["n"] for r in con.execute(
    "select status, count(*) n from images group by status")}
total = sum(stats.values())

rows = con.execute("""
    select i.id, i.status, i.file_path, i.description, i.license, i.source_name,
           i.times_used, group_concat(t.tag, ', ') tags
    from images i left join image_tags t on t.image_id = i.id
    group by i.id order by i.status, i.id""").fetchall()

STATUS_COLOR = {"approved": "#e8f5e9", "tagged": "#e3f2fd",
                "untagged": "#f5f5f5", "review": "#fff8e1", "rejected": "#ffebee"}

cards = []
for r in rows:
    color = STATUS_COLOR.get(r["status"], "#eee")
    exists = os.path.exists(r["file_path"])
    img = (f'<img src="file://{r["file_path"]}" loading="lazy">'
           if exists else '<div style="height:100px;color:#999">файл отсутствует</div>')
    desc = html.escape(r["description"] or "—")
    lic = html.escape(r["license"] or "")
    tags = html.escape(r["tags"] or "тегов пока нет")
    cards.append(f"""
    <div class="card" style="border-top:4px solid {'#4caf50' if r['status']=='approved' else '#bbb'}">
      {img}
      <div class="pid">#{r['id']} · {html.escape(r['status'])} · использована: {r['times_used']}</div>
      <div class="tag" style="background:{color}">{tags}</div>
      <div class="desc">{desc}</div>
      <div class="src">{lic} · {html.escape(r['source_name'] or '')}</div>
    </div>""")

stat_line = " · ".join(f"{k}: {v}" for k, v in sorted(stats.items()))

page = f"""<!DOCTYPE html><html><head><meta charset="utf-8">
<title>БД картинок — обзор</title><style>
body {{ font-family: -apple-system, sans-serif; background: #fafafa; margin: 20px; }}
h1 {{ font-size: 20px; }} h2 {{ font-size: 15px; color: #555; }}
table {{ border-collapse: collapse; margin: 8px 0; }}
td, th {{ border: 1px solid #ddd; padding: 4px 10px; font-size: 13px; }}
.grid {{ display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); gap: 12px; }}
.card {{ background: white; border-radius: 10px; padding: 8px; box-shadow: 0 1px 4px rgba(0,0,0,.12); }}
.card img {{ width: 100%; height: 160px; object-fit: cover; border-radius: 6px; }}
.pid {{ color: #999; font-size: 11px; margin: 4px 0; }}
.tag {{ font-size: 12px; border-radius: 6px; padding: 5px; margin-top: 4px; }}
.desc {{ font-size: 12px; color: #444; margin-top: 4px; }}
.src {{ font-size: 10px; color: #aaa; margin-top: 3px; }}
</style></head><body>
<h1>🗄 БД картинок — всего {total}</h1>
<h2>Статусы: {html.escape(stat_line)}</h2>
<div class="grid">{chr(10).join(cards)}</div>
</body></html>"""

with open(OUT, "w") as f:
    f.write(page)
print(f"Обзор БД: {OUT} ({total} картинок; {stat_line})")
