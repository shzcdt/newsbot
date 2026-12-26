"""Инвентаризация только для чтения. Текст, адресата и токены не выводит."""
from pathlib import Path
import sqlite3
import sys

with sqlite3.connect(Path(sys.argv[1]).resolve().as_uri()+'?mode=ro', uri=True) as db:
    for row in db.execute("""
        SELECT d.id,d.news_id,CASE WHEN d.channel_message_id IS NOT NULL OR EXISTS(
          SELECT 1 FROM publication_intents p WHERE p.draft_id=d.id
        ) OR EXISTS(SELECT 1 FROM drafts x WHERE x.news_id=d.news_id
          AND (x.channel_message_id IS NOT NULL OR x.status='published'))
          THEN 'check_publication' ELSE 'review' END
        FROM drafts d WHERE d.status='sent'
        AND NOT EXISTS(SELECT 1 FROM moderation_cards c WHERE c.draft_id=d.id)
        ORDER BY d.id"""):
        print(*row,sep='\t')
