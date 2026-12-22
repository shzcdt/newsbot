"""Импорт новых разрешений из доверенного JSON поставщика на остановленной БД."""
import argparse
import json
from pathlib import Path
import re
import sqlite3
import time


def load(db, rows, apply=False):
    if not isinstance(rows,list) or not 1<=len(rows)<=1000:
        raise ValueError("Ожидается список из 1–1000 разрешений")
    with db:
        db.execute("BEGIN IMMEDIATE")
        for r in rows:
            if (not re.fullmatch(r"[0-9]{5,24}",r["id"]) or
                not re.fullmatch(r"[a-f0-9]{64}",r["sha256"]) or
                type(r["seconds"]) is not int or not 3<=r["seconds"]<=200 or
                type(r["until_ms"]) is not int or r["until_ms"]<=time.time()*1000 or
                not all(r[k] is True for k in ("download","audio","telegram","publish")) or
                not all(isinstance(r[k],str) and 0<len(r[k].strip())<=500 for k in ("proof","caption","tags"))):
                raise ValueError("Нет полных действующих разрешений или неверны данные файла")
            db.execute("""INSERT INTO media_assets
                (provider,external_id,caption,tags,seconds,hash,proof,rights_until,approved)
                VALUES ('tiktok',?,?,?,?,?,?,?,1)""",
                (r["id"],r["caption"],r["tags"].lower(),r["seconds"],r["sha256"],r["proof"],r["until_ms"]))
        if not apply:
            db.rollback()
    return len(rows)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database",type=Path)
    parser.add_argument("manifest",type=Path)
    parser.add_argument("--apply",action="store_true")
    args=parser.parse_args()
    with sqlite3.connect(args.database.resolve().as_uri()+"?mode=rw",uri=True) as db:
        print("Добавлено" if args.apply else "Проверено",load(db,json.loads(args.manifest.read_text()),args.apply))
