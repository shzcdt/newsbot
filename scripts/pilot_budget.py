"""Reconcile one confirmed DeepSeek charge on a stopped, isolated NewsBot database."""
import argparse
from pathlib import Path
import sqlite3


def reconcile(db, provider, operation, actual, reference):
    if actual < 0 or not reference.strip() or len(reference)>200:
        raise ValueError("Нужны точная сумма в микро-USD и ссылка на сверку")
    with db:
        db.execute("BEGIN IMMEDIATE")
        row=db.execute("SELECT reserved,actual FROM api_usage WHERE provider=? AND operation=?",
                       (provider,operation)).fetchone()
        if row is None or (row[1] is not None and row[1]!=actual):
            raise ValueError("Операция отсутствует или фактическая сумма конфликтует")
        audit=db.execute("SELECT actual,reference FROM usage_reconciliation WHERE provider=? AND operation=?",
                         (provider,operation)).fetchone()
        if audit is not None:
            if audit!=(actual,reference): raise ValueError("Ранее записана другая сверка")
            return
        if row[1] is not None and row[1]<=row[0]:
            raise ValueError("Списание уже подтверждено и не превышает резерв")
        db.execute("UPDATE api_usage SET actual=? WHERE provider=? AND operation=?",(actual,provider,operation))
        db.execute("INSERT INTO usage_reconciliation(provider,operation,actual,reference) VALUES (?,?,?,?)",
                   (provider,operation,actual,reference))


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("database",type=Path)
    parser.add_argument("--provider")
    parser.add_argument("--operation")
    parser.add_argument("--actual",type=int)
    parser.add_argument("--reference")
    parser.add_argument("--apply",action="store_true")
    args=parser.parse_args()
    mode="rw" if args.apply else "ro"
    with sqlite3.connect(args.database.resolve().as_uri()+"?mode="+mode,uri=True) as db:
        if args.apply:
            if not (args.provider=="deepseek" or (args.provider or "").startswith("deepseek-")):
                parser.error("Нужен провайдер DeepSeek")
            if args.actual is None or not args.operation or not args.reference:
                parser.error("Нужны все реквизиты сверки")
            reconcile(db,args.provider,args.operation,args.actual,args.reference)
        for row in db.execute("""
                SELECT u.provider,u.operation,u.day,u.reserved,u.actual
                FROM api_usage u WHERE (u.provider='deepseek' OR u.provider LIKE 'deepseek-%')
                  AND (u.actual IS NULL OR (u.actual>u.reserved AND NOT EXISTS
                         (SELECT 1 FROM usage_reconciliation r WHERE r.provider=u.provider AND r.operation=u.operation
                            AND r.actual=u.actual))) ORDER BY u.day,u.provider,u.operation
                """):
            print(*row,sep="\t")


if __name__=="__main__":
    main()
