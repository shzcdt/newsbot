"""Ручная оценка ровно одной открытой операции на остановленной копии V15."""
import argparse
import sqlite3
from pathlib import Path


def estimate(db, operation, reserved, approval):
    if reserved <= 0 or not approval.strip() or len(approval)>160:
        raise ValueError("Нужны положительный резерв и основание")
    with db:
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("""SELECT reserved,actual FROM api_usage
            WHERE provider='deepseek-video' AND operation=?""", (operation,)).fetchone()
        if row != (reserved, None):
            raise ValueError("Операция закрыта или сумма не совпадает")
        db.execute("""INSERT INTO usage_estimates(provider,operation,reserved,approval)
            VALUES('deepseek-video',?,?,?)""", (operation,reserved,"ESTIMATE:"+approval))


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    parser.add_argument("operation")
    parser.add_argument("reserved", type=int)
    parser.add_argument("--approval", required=True)
    parser.add_argument("--apply", action="store_true", required=True)
    args=parser.parse_args()
    with sqlite3.connect(args.database.resolve().as_uri()+"?mode=rw",uri=True) as db:
        estimate(db,args.operation,args.reserved,args.approval)
    print("ESTIMATE",args.reserved,"микро-USD, списание не подтверждено")
