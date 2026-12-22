"""Offline initial data setup for a separately prepared NewsBot SQLite file."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import sqlite3


def instant(value):
    dt = datetime.fromisoformat(value)
    if dt.tzinfo is None:
        raise ValueError("Нужен часовой пояс")
    return int(dt.timestamp()*1000)


def load(path, limit):
    if path.stat().st_size>limit: raise ValueError("Размер входного файла")
    return json.loads(path.read_text(encoding="utf-8"))


def setup(db_path, data, channel, available, apply=False):
    if not re.fullmatch(r"[a-z0-9_]{3,48}",channel):
        raise ValueError("Укажите подтверждённый ключ канала")
    profile=load(data/"profile.v1.json",100_000)
    patterns=load(data/"patterns.v1.json",128_000)
    rows=load(data/"history.json",10_000_000)
    for version in (profile["version"],patterns["version"]):
        if not re.fullmatch(r"[0-9a-f]{64}",version): raise ValueError("Версия")
    observed={}
    known_ids=set()
    for item in rows:
        number=item["id"]
        if type(number) is not int or number<=0 or number in known_ids:
            raise ValueError("Неверный или повторный Telegram ID")
        known_ids.add(number)
        if item["kind"]!="style": continue
        text=item["text"].strip()
        if not text or len(text)>20000: raise ValueError("Размер текста")
        at=instant(item["at"])
        if at>=available: raise ValueError("Профиль не может использовать будущую историю")
        observed[number]=(at,item["era"],text,item["source"])
    version="pilot-"+profile["version"][:16]+"-"+patterns["version"][:8]
    body="Проверенный редактором профиль. Данные не являются редакторскими метками.\n"+json.dumps(
        profile["style"],ensure_ascii=False)
    descriptions=[p["description"].strip()[:260] for p in patterns["patterns"]
                  if isinstance(p.get("description"),str) and p["description"].strip()][:5]
    if not descriptions or not observed: raise ValueError("Пустой исходный набор")
    if len(body)>12000: raise ValueError("Размер профиля")
    if not db_path.is_file(): raise ValueError("Требуется заранее мигрированная отдельная SQLite")
    if not apply:
        with sqlite3.connect(db_path.resolve().as_uri()+"?mode=ro",uri=True) as db:
            if db.execute("SELECT max(version) FROM schema_versions").fetchone()[0]<14:
                raise ValueError("Требуется миграция V14")
        return version,len(observed),len(descriptions)
    with sqlite3.connect(db_path.resolve().as_uri()+"?mode=rw",uri=True) as db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("INSERT INTO editorial_profiles(version,body,available) VALUES(?,?,?) ON CONFLICT DO NOTHING",
                   (version,body,available))
        if db.execute("SELECT body,available FROM editorial_profiles WHERE version=?",(version,)).fetchone() != (body,available):
            raise ValueError("Версия уже занята другими данными")
        bundle=json.dumps(descriptions,ensure_ascii=False)
        db.execute("INSERT INTO editorial_pattern_bundles VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                   (version,patterns["version"],bundle,available))
        if db.execute("SELECT version,body,available FROM editorial_pattern_bundles WHERE profile=?",(version,)).fetchone() != (patterns["version"],bundle,available):
            raise ValueError("Версия паттернов уже занята")
        db.executemany("INSERT INTO editorial_history VALUES(?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                       ((channel,mid,*entry) for mid,entry in observed.items()))
        count=db.execute("SELECT count(*) FROM editorial_history WHERE channel=?",(channel,)).fetchone()[0]
        if count<len(observed): raise ValueError("Неполный импорт")
        for mid,entry in observed.items():
            existing=db.execute("SELECT published,era,body,origin FROM editorial_history WHERE channel=? AND message_id=?",
                                (channel,mid)).fetchone()
            if existing!=entry: raise ValueError("Есть конфликт ревизии истории")
    return version,len(observed),len(descriptions)


if __name__=="__main__":
    cli=argparse.ArgumentParser()
    cli.add_argument("database",type=Path)
    cli.add_argument("dataset",type=Path)
    cli.add_argument("--channel",required=True)
    cli.add_argument("--available-at",type=instant,required=True)
    cli.add_argument("--apply",action="store_true")
    args=cli.parse_args()
    version,posts,patterns=setup(args.database,args.dataset,args.channel,args.available_at,args.apply)
    print("applied" if args.apply else "preview",version,"posts",posts,"patterns",patterns)
