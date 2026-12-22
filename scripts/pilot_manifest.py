"""Stages exactly ten owner-approved news items on a separately migrated SQLite."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import sqlite3
from urllib.parse import urlparse


def prepare(path, manifest, apply=False):
    items=json.loads(manifest.read_text())
    if not isinstance(items,list) or len(items)!=10:
        raise ValueError("Ожидается список из ровно десяти записей")
    clean=[]
    seen=set()
    for item in items:
        if set(item)!={"url","title","text","source","published_at"}:
            raise ValueError("Поля: url, title, text, source, published_at")
        date=datetime.fromisoformat(item["published_at"])
        link=urlparse(item["url"])
        if (date.tzinfo is None or date>datetime.now(timezone.utc) or link.scheme!="https"
                or not link.hostname or link.username or link.password or link.fragment):
            raise ValueError("Нужны прошедшая дата с часовым поясом и канонический HTTPS URL")
        title,text,source=(item[k].strip() for k in ("title","text","source"))
        if not (0<len(title)<=500 and 0<len(text)<=3500 and 0<len(source)<=80):
            raise ValueError("Недопустимый размер материала")
        stamp=date.astimezone(timezone.utc).replace(tzinfo=None).isoformat()
        digest=hashlib.sha256(re.sub(r"\s+"," ",(title+" "+text).lower()).strip().encode()).hexdigest()
        if item["url"] in seen or digest in seen: raise ValueError("Повтор URL или текста")
        seen.update((item["url"],digest))
        clean.append((source,title,text,item["url"],stamp,digest))
    if not apply: return []
    ids=[]
    with sqlite3.connect(path.resolve().as_uri()+"?mode=rw",uri=True) as db:
        db.execute("BEGIN IMMEDIATE")
        for source,title,text,url,stamp,digest in clean:
            row=db.execute("SELECT id,hash FROM news WHERE url=?",(url,)).fetchone()
            if row:
                if row[1]!=digest: raise ValueError("Конфликт существующей версии")
                ids.append(row[0]); continue
            if db.execute("SELECT 1 FROM seen_hashes WHERE hash=?",(digest,)).fetchone():
                raise ValueError("Текст уже был в этой базе")
            db.execute("INSERT INTO seen_hashes(hash,first_seen_at) VALUES(?,CURRENT_TIMESTAMP)",(digest,))
            cursor=db.execute("""
                INSERT INTO news(source,title,text,url,published_at,hash,status)
                VALUES (?,?,?,?,?,?,'new')
                """,(source,title,text,url,stamp,digest))
            ids.append(cursor.lastrowid)
    return ids


if __name__=="__main__":
    cli=argparse.ArgumentParser()
    cli.add_argument("database",type=Path)
    cli.add_argument("manifest",type=Path)
    cli.add_argument("--apply",action="store_true")
    args=cli.parse_args()
    ids=prepare(args.database,args.manifest,args.apply)
    print(",".join(map(str,ids)) if ids else "Проверено 10 записей. Запись не выполнялась.")
